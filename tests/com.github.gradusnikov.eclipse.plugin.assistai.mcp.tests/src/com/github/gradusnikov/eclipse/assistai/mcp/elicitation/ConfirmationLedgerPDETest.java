package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.Test;

/**
 * The single-use, argument-bound, deadline-limited and capacity-limited state behind
 * 2026-07-28 confirmation retries. Time is a {@link TestClock}, so nothing waits.
 */
public class ConfirmationLedgerPDETest
{
    private static final Duration WINDOW    = Duration.ofSeconds( 120 );
    private static final Duration RETENTION = Duration.ofMinutes( 10 );

    private static ConfirmationLedger.Binding call( String target )
    {
        return new ConfirmationLedger.Binding( "srv", "destroy", ConfirmationLedger.digest( Map.of( "target", target ) ) );
    }

    private static final ConfirmationLedger.Binding CALL = call( "x" );

    private static ConfirmationLedger ledger( TestClock clock )
    {
        return new ConfirmationLedger( 4, 3, RETENTION, clock );
    }

    @Test
    public void aNonceIsClaimedOnceAndThenReplaysTheFirstResult() throws Exception
    {
        var ledger = ledger( new TestClock() );
        String nonce = ledger.issue( CALL, WINDOW ).orElseThrow();

        var first = assertInstanceOf( ConfirmationLedger.Claim.Claimed.class, ledger.claim( nonce, CALL ) );
        var second = assertInstanceOf( ConfirmationLedger.Claim.Duplicate.class, ledger.claim( nonce, CALL ) );
        assertFalse( second.result().isDone() );

        ledger.complete( first.ticket(), "the result" );
        assertEquals( "the result", second.result().get() );
        assertEquals( "the result", assertInstanceOf( ConfirmationLedger.Claim.Duplicate.class, ledger.claim( nonce, CALL ) ).result().get() );
        assertEquals( 2, ledger.duplicateClaims() );
    }

    @Test
    public void concurrentClaimsYieldExactlyOneOwner() throws Exception
    {
        var ledger = ledger( new TestClock() );
        String nonce = ledger.issue( CALL, WINDOW ).orElseThrow();
        CountDownLatch start = new CountDownLatch( 1 );
        List<CompletableFuture<ConfirmationLedger.Claim>> claims = new ArrayList<>();
        for ( int i = 0; i < 16; i++ )
        {
            claims.add( CompletableFuture.supplyAsync( () -> {
                try
                {
                    start.await();
                }
                catch ( InterruptedException e )
                {
                    Thread.currentThread().interrupt();
                }
                return ledger.claim( nonce, CALL );
            } ) );
        }
        start.countDown();
        long owners = 0;
        for ( var claim : claims )
        {
            if ( claim.get() instanceof ConfirmationLedger.Claim.Claimed )
            {
                owners++;
            }
        }
        assertEquals( 1, owners );
    }

    @Test
    public void stateForAnotherCallOrServerIsInvalidAndDoesNotBurnTheQuestion()
    {
        var ledger = ledger( new TestClock() );
        String nonce = ledger.issue( CALL, WINDOW ).orElseThrow();

        assertInstanceOf( ConfirmationLedger.Claim.Invalid.class, ledger.claim( nonce, call( "y" ) ) );
        assertInstanceOf( ConfirmationLedger.Claim.Invalid.class, ledger.claim( nonce, new ConfirmationLedger.Binding( "other", "destroy", CALL.argumentsDigest() ) ) );
        assertInstanceOf( ConfirmationLedger.Claim.Invalid.class, ledger.claim( nonce, new ConfirmationLedger.Binding( "srv", "other", CALL.argumentsDigest() ) ) );
        assertInstanceOf( ConfirmationLedger.Claim.Invalid.class, ledger.claim( "made-up", CALL ) );
        assertInstanceOf( ConfirmationLedger.Claim.Invalid.class, ledger.claim( null, CALL ) );
        assertInstanceOf( ConfirmationLedger.Claim.Claimed.class, ledger.claim( nonce, CALL ) );
    }

    @Test
    public void anAnswerAfterTheDeadlineIsExpiredAndFreesItsLease()
    {
        var clock = new TestClock();
        var ledger = ledger( clock );
        String nonce = ledger.issue( CALL, WINDOW ).orElseThrow();
        assertEquals( 1, ledger.pendingCount() );

        clock.advance( WINDOW.plusSeconds( 1 ) );

        assertInstanceOf( ConfirmationLedger.Claim.Expired.class, ledger.claim( nonce, CALL ) );
        assertEquals( 0, ledger.pendingCount() );
        assertInstanceOf( ConfirmationLedger.Claim.Invalid.class, ledger.claim( nonce, CALL ), "an expired question is gone" );
    }

    @Test
    public void outstandingQuestionsAreBoundedUntilAnsweredOrExpired()
    {
        var clock = new TestClock();
        var ledger = ledger( clock ); // four leases
        List<String> nonces = new ArrayList<>();
        for ( int i = 0; i < 4; i++ )
        {
            nonces.add( ledger.issue( call( "t" + i ), WINDOW ).orElseThrow() );
        }
        assertEquals( Optional.empty(), ledger.issue( call( "t4" ), WINDOW ), "a fifth outstanding question is refused" );

        // An answer frees one lease...
        assertInstanceOf( ConfirmationLedger.Claim.Claimed.class, ledger.claim( nonces.get( 0 ), call( "t0" ) ) );
        assertTrue( ledger.issue( call( "t5" ), WINDOW ).isPresent() );
        assertEquals( Optional.empty(), ledger.issue( call( "t6" ), WINDOW ) );

        // ...and so does the deadline.
        clock.advance( WINDOW.plusSeconds( 1 ) );
        assertEquals( 0, ledger.pendingCount() );
        assertTrue( ledger.issue( call( "t7" ), WINDOW ).isPresent() );
    }

    @Test
    public void aClaimedCallIsNeverForgottenWhileItRuns() throws Exception
    {
        var clock = new TestClock();
        var ledger = ledger( clock );
        String nonce = ledger.issue( CALL, WINDOW ).orElseThrow();
        var owner = assertInstanceOf( ConfirmationLedger.Claim.Claimed.class, ledger.claim( nonce, CALL ) );
        var waiting = assertInstanceOf( ConfirmationLedger.Claim.Duplicate.class, ledger.claim( nonce, CALL ) );

        // The tool runs past the answer window and past replay retention, and other
        // questions are issued - which purges - meanwhile.
        clock.advance( RETENTION.plus( WINDOW ).plusSeconds( 1 ) );
        ledger.issue( call( "other" ), WINDOW ).orElseThrow();
        assertInstanceOf( ConfirmationLedger.Claim.Duplicate.class, ledger.claim( nonce, CALL ), "still known while running" );

        ledger.complete( owner.ticket(), "late result" );
        assertEquals( "late result", waiting.result().get(), "the waiting duplicate gets the result" );

        // Retention counts from completion, not from the question.
        clock.advance( RETENTION.minusSeconds( 1 ) );
        assertInstanceOf( ConfirmationLedger.Claim.Duplicate.class, ledger.claim( nonce, CALL ) );
        clock.advance( Duration.ofSeconds( 2 ) );
        assertInstanceOf( ConfirmationLedger.Claim.Invalid.class, ledger.claim( nonce, CALL ) );
    }

    /**
     * Results are evicted oldest-completed first, beyond {@code maxRemembered}; the
     * result of the call being completed reaches its waiting duplicates either way.
     */
    @Test
    public void theOldestCompletedResultIsEvictedFirstAndWaitersStillGetTheirs() throws Exception
    {
        var ledger = new ConfirmationLedger( 4, 1, RETENTION, new TestClock() );
        String a = ledger.issue( call( "a" ), WINDOW ).orElseThrow();
        String b = ledger.issue( call( "b" ), WINDOW ).orElseThrow();
        var ownerA = assertInstanceOf( ConfirmationLedger.Claim.Claimed.class, ledger.claim( a, call( "a" ) ) );
        var ownerB = assertInstanceOf( ConfirmationLedger.Claim.Claimed.class, ledger.claim( b, call( "b" ) ) );
        var waitingA = assertInstanceOf( ConfirmationLedger.Claim.Duplicate.class, ledger.claim( a, call( "a" ) ) );

        ledger.complete( ownerB.ticket(), "b" );
        ledger.complete( ownerA.ticket(), "a" ); // only one result is remembered: b is evicted
        assertEquals( "a", waitingA.result().get() );
        assertInstanceOf( ConfirmationLedger.Claim.Invalid.class, ledger.claim( b, call( "b" ) ), "the oldest result was evicted" );
        assertInstanceOf( ConfirmationLedger.Claim.Duplicate.class, ledger.claim( a, call( "a" ) ) );
    }

    /** Leases are taken atomically: many concurrent askers never exceed the limit. */
    @Test
    public void concurrentQuestionsNeverExceedTheLimit() throws Exception
    {
        var ledger = ledger( new TestClock() ); // four leases
        CountDownLatch start = new CountDownLatch( 1 );
        List<CompletableFuture<Optional<String>>> issued = new ArrayList<>();
        for ( int i = 0; i < 32; i++ )
        {
            String target = "t" + i;
            issued.add( CompletableFuture.supplyAsync( () -> {
                try
                {
                    start.await();
                }
                catch ( InterruptedException e )
                {
                    Thread.currentThread().interrupt();
                }
                return ledger.issue( call( target ), WINDOW );
            } ) );
        }
        start.countDown();
        long granted = 0;
        for ( var nonce : issued )
        {
            if ( nonce.get().isPresent() )
            {
                granted++;
            }
        }
        assertEquals( 4, granted );
        assertEquals( 4, ledger.pendingCount() );
    }

    /**
     * A result is not kept past the lifetime of the request state that can reach it:
     * once the transport rejects the state, keeping the result would only waste memory.
     */
    @Test
    public void aResultIsNotKeptPastTheStateLifetime() throws Exception
    {
        var clock = new TestClock();
        var ledger = new ConfirmationLedger( 4, 3, RETENTION, Duration.ofMinutes( 30 ), clock );
        String nonce = ledger.issue( CALL, WINDOW ).orElseThrow();
        var owner = assertInstanceOf( ConfirmationLedger.Claim.Claimed.class, ledger.claim( nonce, CALL ) );

        clock.advance( Duration.ofMinutes( 25 ) ); // a long-running confirmed call
        ledger.complete( owner.ticket(), "result" );
        clock.advance( Duration.ofMinutes( 6 ) ); // past the state's 30 minutes, within 10 of completion

        assertInstanceOf( ConfirmationLedger.Claim.Invalid.class, ledger.claim( nonce, CALL ) );
        assertEquals( 0, ledger.size() );
    }

    @Test
    public void theDigestIgnoresKeyOrderButNotValuesOrTypes()
    {
        Map<String, Object> ab = new LinkedHashMap<>();
        ab.put( "a", "1" );
        ab.put( "b", "2" );
        Map<String, Object> ba = new LinkedHashMap<>();
        ba.put( "b", "2" );
        ba.put( "a", "1" );

        assertEquals( ConfirmationLedger.digest( ab ), ConfirmationLedger.digest( ba ) );
        assertNotEquals( ConfirmationLedger.digest( ab ), ConfirmationLedger.digest( Map.of( "a", "1", "b", "3" ) ) );
        assertNotEquals( ConfirmationLedger.digest( Map.of( "a", "1" ) ), ConfirmationLedger.digest( Map.of( "a", 1 ) ) );
        assertNotEquals( ConfirmationLedger.digest( Map.of( "a", "b\",\"c" ) ), ConfirmationLedger.digest( Map.of( "a", "b", "c", "" ) ) );
        assertEquals( ConfirmationLedger.digest( null ), ConfirmationLedger.digest( Map.of() ) );
    }
}
