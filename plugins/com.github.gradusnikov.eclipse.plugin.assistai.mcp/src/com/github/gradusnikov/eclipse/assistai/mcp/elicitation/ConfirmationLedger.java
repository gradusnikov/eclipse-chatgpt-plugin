package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;

/**
 * Remembers the confirmations a return-and-retry (2026-07-28) server has asked for, so
 * an answer is honoured only once, only in time, and only for the call it was asked
 * about.
 * <p>
 * The protocol's {@code requestState} is sealed by the SDK (HMAC over method, tool name
 * and expiry), which proves the state came from this server but neither binds the
 * arguments nor stops it being replayed. The ledger adds both: each question gets a
 * random single-use nonce bound to the server, the tool and a digest of the canonical
 * arguments, and an answer deadline taken from the confirmation timeout in force when
 * it was asked.
 * <p>
 * An entry moves through three states:
 * <ol>
 * <li><b>pending</b> - asked, unanswered. A pending question holds one of
 * {@code maxPending} leases from the moment it is {@link #issue issued} until it is
 * claimed or its deadline passes; when all leases are held, no further question is
 * issued.</li>
 * <li><b>claimed</b> - a retry carrying the answer {@link #claim claimed} it, atomically:
 * of concurrent retries exactly one is the claimant. A claimed entry is never expired,
 * however long the tool runs, so later duplicates can always wait for its result.</li>
 * <li><b>done</b> - the claimant {@link #complete completed} it; duplicates get that
 * result instead of running a destructive tool a second time. Results are kept for
 * {@code replayRetention} after completion, and at most {@code maxRemembered} of them
 * (oldest first out).</li>
 * </ol>
 */
public final class ConfirmationLedger
{
    /** What a retry's state refers to. */
    public record Binding( String server, String tool, String argumentsDigest )
    {
    }

    /** The outcome of claiming a nonce. */
    public sealed interface Claim
    {
        /** This retry owns the confirmation and may act on the answer. */
        record Claimed( Ticket ticket ) implements Claim
        {
        }

        /**
         * The confirmation was already claimed; the result of the first claimant,
         * completed once it is known.
         */
        record Duplicate( CompletableFuture<Object> result ) implements Claim
        {
        }

        /** The question was not answered before its deadline. */
        record Expired() implements Claim
        {
        }

        /** Unknown, forgotten, or issued for a different call. */
        record Invalid() implements Claim
        {
        }
    }

    /**
     * What a claimant completes - the exact future its duplicates wait on, so the
     * result reaches them even if the entry has since been forgotten.
     */
    public static final class Ticket
    {
        private final String                    nonce;
        private final CompletableFuture<Object> result;

        Ticket( String nonce, CompletableFuture<Object> result )
        {
            this.nonce = nonce;
            this.result = result;
        }

        /**
         * @return the claimed nonce
         */
        public String nonce()
        {
            return nonce;
        }
    }

    private enum State
    {
        PENDING, CLAIMED, DONE
    }

    private static final class Entry
    {
        final Binding                   binding;
        final long                      issuedAt;
        final long                      answerDeadline;
        final CompletableFuture<Object> result = new CompletableFuture<>();
        State                           state  = State.PENDING;
        long                            retainUntil;

        Entry( Binding binding, long issuedAt, long answerDeadline )
        {
            this.binding = binding;
            this.issuedAt = issuedAt;
            this.answerDeadline = answerDeadline;
        }
    }

    /** No limit on the request state's lifetime. */
    private static final Duration UNLIMITED = Duration.ofMillis( Long.MAX_VALUE );

    /** Completed results are kept in completion order, oldest first. Guarded by this. */
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final SecureRandom       random  = new SecureRandom();
    private final int                maxPending;
    private final int                maxRemembered;
    private final Duration           replayRetention;
    private final Duration           stateLifetime;
    private final Clock              clock;
    private int                      pending;
    private int                      done;
    private long                     duplicates;

    /**
     * @param maxPending      how many questions may be outstanding at once
     * @param maxRemembered   how many completed results are kept for duplicate retries
     * @param replayRetention how long a completed result is kept for duplicate retries
     * @param clock           the time source
     */
    public ConfirmationLedger( int maxPending, int maxRemembered, Duration replayRetention, Clock clock )
    {
        this( maxPending, maxRemembered, replayRetention, UNLIMITED, clock );
    }

    /**
     * @param maxPending      how many questions may be outstanding at once
     * @param maxRemembered   how many completed results are kept for duplicate retries
     * @param replayRetention how long a completed result is kept for duplicate retries
     * @param stateLifetime   how long the request state carrying a nonce stays valid,
     *                        counted from when the question was asked. A result is never
     *                        kept past it: no duplicate could reach it any more, because
     *                        the transport rejects the expired state first.
     * @param clock           the time source
     */
    public ConfirmationLedger( int maxPending, int maxRemembered, Duration replayRetention, Duration stateLifetime, Clock clock )
    {
        if ( maxPending < 1 || maxRemembered < 1 )
        {
            throw new IllegalArgumentException( "maxPending and maxRemembered must be positive" );
        }
        this.maxPending = maxPending;
        this.maxRemembered = maxRemembered;
        this.replayRetention = Objects.requireNonNull( replayRetention );
        this.stateLifetime = Objects.requireNonNull( stateLifetime );
        this.clock = Objects.requireNonNull( clock );
    }

    /**
     * Records a new question, if a lease is free.
     *
     * @param binding      the call it is about
     * @param answerWindow how long the user has to answer
     * @return the nonce to carry in the request state, or empty when {@code maxPending}
     *         questions are already outstanding
     */
    public synchronized Optional<String> issue( Binding binding, Duration answerWindow )
    {
        Objects.requireNonNull( binding );
        purgeExpired();
        if ( pending >= maxPending )
        {
            return Optional.empty();
        }
        byte[] bytes = new byte[18];
        random.nextBytes( bytes );
        String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString( bytes );
        long now = clock.millis();
        entries.put( nonce, new Entry( binding, now, now + answerWindow.toMillis() ) );
        pending++;
        return Optional.of( nonce );
    }

    /**
     * Claims a question for the retry answering it. Atomic: of two concurrent retries
     * with the same nonce exactly one is {@link Claim.Claimed}.
     *
     * @param nonce   the nonce from the opened request state
     * @param binding the call the retry is making
     * @return whether this retry may act on its answer
     */
    public synchronized Claim claim( String nonce, Binding binding )
    {
        Entry entry = nonce == null || binding == null ? null : entries.get( nonce );
        if ( entry == null || !entry.binding.equals( binding ) )
        {
            // A mismatch does not touch the entry: it stays answerable by its own call.
            return new Claim.Invalid();
        }
        switch ( entry.state )
        {
            case PENDING:
                pending--;
                if ( entry.answerDeadline < clock.millis() )
                {
                    entries.remove( nonce );
                    return new Claim.Expired();
                }
                entry.state = State.CLAIMED;
                return new Claim.Claimed( new Ticket( nonce, entry.result ) );
            case DONE:
                if ( entry.retainUntil < clock.millis() )
                {
                    entries.remove( nonce );
                    done--;
                    return new Claim.Invalid();
                }
                duplicates++;
                return new Claim.Duplicate( entry.result );
            default:
                duplicates++;
                return new Claim.Duplicate( entry.result );
        }
    }

    /**
     * Records the result of the call that claimed a nonce, for later duplicates.
     *
     * @param ticket the claim
     * @param result the call's result
     */
    public synchronized void complete( Ticket ticket, Object result )
    {
        ticket.result.complete( result );
        Entry entry = entries.get( ticket.nonce );
        if ( entry != null && entry.result == ticket.result && entry.state == State.CLAIMED )
        {
            entry.state = State.DONE;
            entry.retainUntil = Math.min( clock.millis() + replayRetention.toMillis(), saturatedAdd( entry.issuedAt, stateLifetime.toMillis() ) );
            // Re-inserted, so iteration meets results in completion order and the
            // oldest result is evicted first.
            entries.remove( ticket.nonce );
            entries.put( ticket.nonce, entry );
            done++;
            evictOldestDone();
        }
    }

    /**
     * @return how many questions hold a lease right now
     */
    public synchronized int pendingCount()
    {
        purgeExpired();
        return pending;
    }

    /**
     * @return how many claims so far were duplicates of an earlier claim - for
     *         diagnostics and tests
     */
    public synchronized long duplicateClaims()
    {
        return duplicates;
    }

    /**
     * @return how many entries in any state are being kept
     */
    public synchronized int size()
    {
        purgeExpired();
        return entries.size();
    }

    private void purgeExpired()
    {
        long now = clock.millis();
        for ( Iterator<Entry> it = entries.values().iterator(); it.hasNext(); )
        {
            Entry entry = it.next();
            if ( entry.state == State.PENDING && entry.answerDeadline < now )
            {
                it.remove();
                pending--;
            }
            else if ( entry.state == State.DONE && entry.retainUntil < now )
            {
                it.remove();
                done--;
            }
            // CLAIMED entries are never purged: a duplicate may be waiting on them.
        }
    }

    private void evictOldestDone()
    {
        for ( Iterator<Entry> it = entries.values().iterator(); it.hasNext() && done > maxRemembered; )
        {
            if ( it.next().state == State.DONE )
            {
                it.remove();
                done--;
            }
        }
    }

    private static long saturatedAdd( long a, long b )
    {
        long sum = a + b;
        return ( ( a ^ sum ) & ( b ^ sum ) ) < 0 ? Long.MAX_VALUE : sum;
    }

    /**
     * A digest of a call's arguments that does not depend on key order.
     *
     * @param arguments the call's arguments
     * @return hex SHA-256 of the canonical rendering
     */
    public static String digest( Map<String, Object> arguments )
    {
        StringBuilder canonical = new StringBuilder();
        canonicalize( arguments == null ? Map.of() : arguments, canonical );
        try
        {
            byte[] hash = MessageDigest.getInstance( "SHA-256" ).digest( canonical.toString().getBytes( StandardCharsets.UTF_8 ) );
            return HexFormat.of().formatHex( hash );
        }
        catch ( NoSuchAlgorithmException e )
        {
            throw new IllegalStateException( e );
        }
    }

    private static void canonicalize( Object value, StringBuilder out )
    {
        if ( value instanceof Map<?, ?> map )
        {
            TreeMap<String, Object> sorted = new TreeMap<>();
            map.forEach( ( k, v ) -> sorted.put( String.valueOf( k ), v ) );
            out.append( '{' );
            sorted.forEach( ( k, v ) -> {
                quote( k, out );
                out.append( ':' );
                canonicalize( v, out );
                out.append( ',' );
            } );
            out.append( '}' );
        }
        else if ( value instanceof Iterable<?> items )
        {
            out.append( '[' );
            items.forEach( item -> {
                canonicalize( item, out );
                out.append( ',' );
            } );
            out.append( ']' );
        }
        else if ( value instanceof String text )
        {
            quote( text, out );
        }
        else
        {
            // Numbers, booleans and null keep their type: "1" and 1 are different calls.
            out.append( value == null ? "null" : value.getClass().getSimpleName() + ":" + value );
        }
    }

    private static void quote( String text, StringBuilder out )
    {
        out.append( '"' ).append( text.replace( "\\", "\\\\" ).replace( "\"", "\\\"" ) ).append( '"' );
    }
}
