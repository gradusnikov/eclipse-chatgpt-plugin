package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jface.preference.IPreferenceStore;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.UserPrompter.Decision;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Decides, before a tool body is dispatched, whether a call to a tool declaring
 * {@link com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool#confirm()} may run.
 * <p>
 * The confirmation is declarative and happens strictly before dispatch: a tool body is
 * never started and then suspended waiting for a person. That is what lets the same
 * gate serve the legacy protocol - where the server blocks on an
 * {@code elicitation/create} round trip - and the 2026-07-28 protocol, where the call
 * returns an input-required result and is retried with the answer.
 * <p>
 * A blocking prompter holds a worker thread for as long as a person takes to answer, so
 * the number of confirmations that may wait at once is bounded; a call beyond the bound
 * is refused rather than queued.
 */
@Creatable
@Singleton
public class ConfirmationGate
{
    /** Default seconds a person has to answer before the call is refused. */
    public static final int DEFAULT_TIMEOUT_SECONDS = 120;

    /**
     * The longest confirmation timeout honoured. Transports set their own request
     * deadlines to this ceiling once, and every confirmation enforces the timeout in
     * force when it is asked - so changing the timeout preference needs no rebuild.
     */
    public static final int MAX_TIMEOUT_SECONDS = 3600;

    /** Default number of confirmations that may wait for an answer at the same time. */
    public static final int DEFAULT_MAX_PENDING = 8;

    /** Longest rendering of one argument value inside a confirmation message. */
    static final int MAX_VALUE_LENGTH = 200;

    private static final Pattern PLACEHOLDER = Pattern.compile( "\\{([A-Za-z0-9_]+)\\}" );

    private final Supplier<ConfirmationPolicy> policy;
    private final Supplier<Duration>           timeout;
    private final Semaphore                    pending;
    private final int                          maxPending;

    /**
     * Creates the gate the plug-in uses, reading policy and timeout from the preference
     * store on every call so a change on the preference page applies immediately.
     */
    @Inject
    public ConfirmationGate()
    {
        this( ConfirmationGate::policyFromPreferences, ConfirmationGate::timeoutFromPreferences, DEFAULT_MAX_PENDING );
    }

    /**
     * Creates a gate with a fixed policy and timeout.
     *
     * @param policy     the confirmation policy
     * @param timeout    how long a person has to answer
     * @param maxPending how many confirmations may wait at the same time
     */
    public ConfirmationGate( ConfirmationPolicy policy, Duration timeout, int maxPending )
    {
        this( () -> policy, () -> timeout, maxPending );
    }

    /**
     * Creates a gate whose policy and timeout are looked up on every call.
     *
     * @param policy     supplies the confirmation policy
     * @param timeout    supplies how long a person has to answer
     * @param maxPending how many confirmations may wait at the same time
     */
    public ConfirmationGate( Supplier<ConfirmationPolicy> policy, Supplier<Duration> timeout, int maxPending )
    {
        this.policy = Objects.requireNonNull( policy );
        this.timeout = Objects.requireNonNull( timeout );
        if ( maxPending < 1 )
        {
            throw new IllegalArgumentException( "maxPending must be positive" );
        }
        this.pending = new Semaphore( maxPending );
        this.maxPending = maxPending;
    }

    /**
     * @return how long a person has to answer one confirmation
     */
    public Duration timeout()
    {
        Duration value = timeout.get();
        if ( value == null || value.isNegative() || value.isZero() )
        {
            return Duration.ofSeconds( DEFAULT_TIMEOUT_SECONDS );
        }
        return value.compareTo( maxTimeout() ) > 0 ? maxTimeout() : value;
    }

    /**
     * @return the longest timeout {@link #timeout()} ever returns
     */
    public static Duration maxTimeout()
    {
        return Duration.ofSeconds( MAX_TIMEOUT_SECONDS );
    }

    /**
     * @return how many confirmations may wait for an answer at the same time
     */
    public int maxPending()
    {
        return maxPending;
    }

    /**
     * @return the policy in force right now
     */
    public ConfirmationPolicy policy()
    {
        return Objects.requireNonNullElse( policy.get(), ConfirmationPolicy.defaultPolicy() );
    }

    /**
     * Decides whether a tool call may be dispatched.
     *
     * @param toolName the tool's name, used in refusal messages
     * @param template the tool's {@code confirm} template; blank means no confirmation
     * @param args     the call's arguments, used to fill the template
     * @param prompter asks the person behind this call's client
     * @return {@link GateOutcome.Proceed} only if the call may run
     */
    public GateOutcome check( String toolName, String template, Map<String, Object> args, UserPrompter prompter )
    {
        if ( template == null || template.isBlank() )
        {
            return GateOutcome.PROCEED;
        }
        UserPrompter effective = prompter == null ? UserPrompter.UNSUPPORTED : prompter;

        // A retry answering an earlier question is decided by that answer alone - before
        // any shortcut meant for fresh calls. Otherwise a declined call could be retried
        // without the form capability, with other arguments, or after the policy changed
        // to ALWAYS_ALLOW, and run anyway.
        Optional<Decision> answered = effective.continuation();
        if ( answered.isPresent() )
        {
            return answered.get() == Decision.ACCEPTED ? GateOutcome.PROCEED : refusal( toolName, answered.get() );
        }

        ConfirmationPolicy current = policy();
        if ( current == ConfirmationPolicy.ALWAYS_ALLOW )
        {
            return GateOutcome.PROCEED;
        }
        if ( !effective.canPrompt() )
        {
            return unsupported( toolName, current );
        }

        String message = render( template, args );
        if ( !pending.tryAcquire() )
        {
            return new GateOutcome.Denied( Decision.CANCELLED, "Not run: '" + toolName + "' needs the user's confirmation, but too many "
                    + "confirmations are already waiting for an answer. Try again once the user has answered them." );
        }
        Decision decision;
        try
        {
            decision = Objects.requireNonNullElse( effective.confirm( message ), Decision.CANCELLED );
        }
        catch ( RuntimeException e )
        {
            decision = Decision.CANCELLED;
        }
        finally
        {
            pending.release();
        }

        return switch ( decision )
        {
            case ACCEPTED -> GateOutcome.PROCEED;
            case INPUT_REQUIRED -> new GateOutcome.InputRequired( message );
            case UNSUPPORTED -> unsupported( toolName, current );
            default -> refusal( toolName, decision );
        };
    }

    /**
     * The refusal for an answer other than acceptance.
     */
    private GateOutcome.Denied refusal( String toolName, Decision decision )
    {
        String message = switch ( decision )
        {
            case DECLINED -> "Declined by user: '" + toolName + "' was not run.";
            case CANCELLED -> "Cancelled by user: '" + toolName + "' was not run.";
            case TIMED_OUT -> "No confirmation from the user within " + timeout().toSeconds() + " s: '" + toolName + "' was not run.";
            case INVALID -> "Not run: the confirmation sent with this call of '" + toolName + "' is not valid for it (unknown, already "
                    + "used, expired, or given for other arguments).";
            default -> "Not run: '" + toolName + "' was not confirmed.";
        };
        return new GateOutcome.Denied( decision, message );
    }

    private GateOutcome unsupported( String toolName, ConfirmationPolicy current )
    {
        if ( current == ConfirmationPolicy.ASK_OR_DENY )
        {
            return new GateOutcome.Denied( Decision.UNSUPPORTED, "Not run: '" + toolName + "' needs the user's confirmation, and this "
                    + "client cannot ask for it (it does not support form elicitation). The AssistAI confirmation policy refuses such calls." );
        }
        return GateOutcome.PROCEED;
    }

    /**
     * Fills a confirmation template. Every {@code {name}} is replaced by that argument's
     * value; an absent or blank argument reads {@code (default)}. Values are flattened to
     * one line and shortened, so an argument cannot reshape the question it is shown in.
     *
     * @param template the template
     * @param args     the call's arguments; may be {@code null}
     * @return the rendered message
     */
    public static String render( String template, Map<String, Object> args )
    {
        Matcher matcher = PLACEHOLDER.matcher( template );
        StringBuilder out = new StringBuilder();
        while ( matcher.find() )
        {
            String name = matcher.group( 1 );
            Object value = args == null ? null : args.get( name );
            String text = value == null ? "" : sanitize( String.valueOf( value ) );
            String replacement = text.isBlank() ? "(default)" : text;
            matcher.appendReplacement( out, Matcher.quoteReplacement( replacement ) );
        }
        matcher.appendTail( out );
        return out.toString();
    }

    /**
     * @param template a confirmation template
     * @return the parameter names its placeholders refer to
     */
    public static List<String> placeholders( String template )
    {
        Matcher matcher = PLACEHOLDER.matcher( template == null ? "" : template );
        List<String> names = new ArrayList<>();
        while ( matcher.find() )
        {
            names.add( matcher.group( 1 ) );
        }
        return names;
    }

    private static String sanitize( String value )
    {
        String flat = value.replaceAll( "\\p{Cntrl}+", " " ).trim();
        return flat.length() > MAX_VALUE_LENGTH ? flat.substring( 0, MAX_VALUE_LENGTH - 3 ) + "..." : flat;
    }

    private static ConfirmationPolicy policyFromPreferences()
    {
        IPreferenceStore store = preferenceStore();
        return store == null ? ConfirmationPolicy.defaultPolicy()
                : ConfirmationPolicy.parse( store.getString( McpPreferenceConstants.ASSISTAI_MCP_CONFIRMATION_POLICY ) );
    }

    private static Duration timeoutFromPreferences()
    {
        IPreferenceStore store = preferenceStore();
        int seconds = store == null ? 0 : store.getInt( McpPreferenceConstants.ASSISTAI_MCP_CONFIRMATION_TIMEOUT_SECONDS );
        return Duration.ofSeconds( seconds > 0 ? seconds : DEFAULT_TIMEOUT_SECONDS );
    }

    private static IPreferenceStore preferenceStore()
    {
        Activator activator = Activator.getDefault();
        return activator == null ? null : activator.getPreferenceStore();
    }
}
