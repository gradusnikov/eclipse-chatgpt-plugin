package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.UserPrompter.Decision;

/**
 * The confirmation gate's decisions, independent of any transport. Runs in the PDE
 * harness only because the gate reads its preferences through the plug-in activator
 * when built without arguments.
 */
public class ConfirmationGatePDETest
{
    /** A prompter answering with a fixed decision and counting how often it was asked. */
    static final class FixedPrompter implements UserPrompter
    {
        final boolean  canPrompt;
        final Decision decision;
        final AtomicInteger asked = new AtomicInteger();
        volatile String lastMessage;

        FixedPrompter( boolean canPrompt, Decision decision )
        {
            this.canPrompt = canPrompt;
            this.decision = decision;
        }

        @Override
        public boolean canPrompt()
        {
            return canPrompt;
        }

        @Override
        public Decision confirm( String message )
        {
            asked.incrementAndGet();
            lastMessage = message;
            return decision;
        }
    }

    /** A retry carrying an answer, from a client that may no longer declare the form capability. */
    static final class ContinuationPrompter implements UserPrompter
    {
        final Decision answer;
        final boolean  canPrompt;
        final AtomicInteger asked = new AtomicInteger();

        ContinuationPrompter( Decision answer, boolean canPrompt )
        {
            this.answer = answer;
            this.canPrompt = canPrompt;
        }

        @Override
        public java.util.Optional<Decision> continuation()
        {
            return java.util.Optional.of( answer );
        }

        @Override
        public boolean canPrompt()
        {
            return canPrompt;
        }

        @Override
        public Decision confirm( String message )
        {
            asked.incrementAndGet();
            return Decision.ACCEPTED;
        }
    }

    /**
     * A continuation is decided by its answer before any shortcut for fresh calls: a
     * refusal stays a refusal when the retry drops the form capability, or when the
     * policy became ALWAYS_ALLOW in the meantime.
     */
    @Test
    public void aContinuationIsDecidedByItsAnswerUnderEveryPolicy()
    {
        for ( ConfirmationPolicy policy : ConfirmationPolicy.values() )
        {
            for ( boolean capable : new boolean[] { true, false } )
            {
                for ( Decision refusal : Set.of( Decision.DECLINED, Decision.CANCELLED, Decision.TIMED_OUT, Decision.INVALID ) )
                {
                    var prompter = new ContinuationPrompter( refusal, capable );
                    var outcome = gate( policy ).check( "t", "Sure?", Map.of(), prompter );
                    assertEquals( refusal, assertInstanceOf( GateOutcome.Denied.class, outcome, policy + "/" + capable + "/" + refusal ).reason() );
                    assertEquals( 0, prompter.asked.get(), "a continuation is never asked again" );
                }
                assertSame( GateOutcome.PROCEED, gate( policy ).check( "t", "Sure?", Map.of(), new ContinuationPrompter( Decision.ACCEPTED, capable ) ) );
            }
        }
        var invalid = (GateOutcome.Denied) gate( ConfirmationPolicy.ASK_IF_SUPPORTED ).check( "t", "Sure?", Map.of(),
                new ContinuationPrompter( Decision.INVALID, false ) );
        assertTrue( invalid.message().contains( "not valid" ), invalid.message() );
    }

    @Test
    public void aToolWithoutATemplateIgnoresContinuations()
    {
        assertSame( GateOutcome.PROCEED, gate( ConfirmationPolicy.ASK_OR_DENY ).check( "t", "", Map.of(),
                new ContinuationPrompter( Decision.DECLINED, false ) ) );
    }

    @Test
    public void theTimeoutIsCappedAtTheTransportCeiling()
    {
        assertEquals( ConfirmationGate.maxTimeout(), new ConfirmationGate( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofDays( 2 ), 1 ).timeout() );
        assertEquals( Duration.ofSeconds( 5 ), new ConfirmationGate( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 5 ), 1 ).timeout() );
        assertEquals( Duration.ofSeconds( ConfirmationGate.DEFAULT_TIMEOUT_SECONDS ),
                new ConfirmationGate( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ZERO, 1 ).timeout() );
    }

    private static ConfirmationGate gate( ConfirmationPolicy policy )
    {
        return new ConfirmationGate( policy, Duration.ofSeconds( 30 ), 4 );
    }

    @Test
    public void aToolWithoutATemplateAlwaysProceedsWithoutAsking()
    {
        var prompter = new FixedPrompter( true, Decision.DECLINED );
        for ( ConfirmationPolicy policy : ConfirmationPolicy.values() )
        {
            assertSame( GateOutcome.PROCEED, gate( policy ).check( "t", "", Map.of(), prompter ) );
            assertSame( GateOutcome.PROCEED, gate( policy ).check( "t", null, Map.of(), prompter ) );
        }
        assertEquals( 0, prompter.asked.get() );
    }

    @Test
    public void alwaysAllowNeverAsks()
    {
        var prompter = new FixedPrompter( true, Decision.DECLINED );
        assertSame( GateOutcome.PROCEED, gate( ConfirmationPolicy.ALWAYS_ALLOW ).check( "t", "Sure?", Map.of(), prompter ) );
        assertEquals( 0, prompter.asked.get() );
    }

    @Test
    public void aClientThatCannotAskRunsUnderAskIfSupportedAndIsRefusedUnderAskOrDeny()
    {
        var prompter = new FixedPrompter( false, Decision.ACCEPTED );

        assertSame( GateOutcome.PROCEED, gate( ConfirmationPolicy.ASK_IF_SUPPORTED ).check( "t", "Sure?", Map.of(), prompter ) );

        GateOutcome refused = gate( ConfirmationPolicy.ASK_OR_DENY ).check( "t", "Sure?", Map.of(), prompter );
        var denied = assertInstanceOf( GateOutcome.Denied.class, refused );
        assertEquals( Decision.UNSUPPORTED, denied.reason() );
        assertTrue( denied.toCallToolResult().isError() );
        assertEquals( 0, prompter.asked.get(), "a client that cannot ask is never asked" );

        assertInstanceOf( GateOutcome.Denied.class, gate( ConfirmationPolicy.ASK_OR_DENY ).check( "t", "Sure?", Map.of(), null ) );
    }

    @Test
    public void onlyAnAcceptedAnswerProceeds()
    {
        for ( ConfirmationPolicy policy : Set.of( ConfirmationPolicy.ASK_IF_SUPPORTED, ConfirmationPolicy.ASK_OR_DENY ) )
        {
            assertSame( GateOutcome.PROCEED, gate( policy ).check( "t", "Sure?", Map.of(), new FixedPrompter( true, Decision.ACCEPTED ) ) );
            for ( Decision refusal : Set.of( Decision.DECLINED, Decision.CANCELLED, Decision.TIMED_OUT ) )
            {
                var outcome = gate( policy ).check( "t", "Sure?", Map.of(), new FixedPrompter( true, refusal ) );
                assertEquals( refusal, assertInstanceOf( GateOutcome.Denied.class, outcome ).reason(), policy + "/" + refusal );
            }
        }
        var declined = (GateOutcome.Denied) gate( ConfirmationPolicy.ASK_IF_SUPPORTED ).check( "deleteFile", "Sure?", Map.of(),
                new FixedPrompter( true, Decision.DECLINED ) );
        assertTrue( declined.message().startsWith( "Declined by user" ), declined.message() );
        var cancelled = (GateOutcome.Denied) gate( ConfirmationPolicy.ASK_IF_SUPPORTED ).check( "deleteFile", "Sure?", Map.of(),
                new FixedPrompter( true, Decision.CANCELLED ) );
        assertTrue( cancelled.message().startsWith( "Cancelled by user" ), cancelled.message() );
    }

    @Test
    public void aPrompterThatFailsOrAnswersNothingIsACancellation()
    {
        UserPrompter throwing = new UserPrompter()
        {
            @Override
            public boolean canPrompt()
            {
                return true;
            }

            @Override
            public Decision confirm( String message )
            {
                throw new IllegalStateException( "transport closed" );
            }
        };
        assertEquals( Decision.CANCELLED,
                ( (GateOutcome.Denied) gate( ConfirmationPolicy.ASK_IF_SUPPORTED ).check( "t", "Sure?", Map.of(), throwing ) ).reason() );
        assertEquals( Decision.CANCELLED, ( (GateOutcome.Denied) gate( ConfirmationPolicy.ASK_IF_SUPPORTED ).check( "t", "Sure?", Map.of(),
                new FixedPrompter( true, null ) ) ).reason() );
    }

    @Test
    public void unsupportedAfterAskingFollowsThePolicy()
    {
        assertSame( GateOutcome.PROCEED, gate( ConfirmationPolicy.ASK_IF_SUPPORTED ).check( "t", "Sure?", Map.of(),
                new FixedPrompter( true, Decision.UNSUPPORTED ) ) );
        assertInstanceOf( GateOutcome.Denied.class, gate( ConfirmationPolicy.ASK_OR_DENY ).check( "t", "Sure?", Map.of(),
                new FixedPrompter( true, Decision.UNSUPPORTED ) ) );
    }

    @Test
    public void inputRequiredCarriesTheRenderedQuestion()
    {
        var outcome = gate( ConfirmationPolicy.ASK_OR_DENY ).check( "t", "Delete {path}?", Map.of( "path", "a.txt" ),
                new FixedPrompter( true, Decision.INPUT_REQUIRED ) );
        assertEquals( "Delete a.txt?", assertInstanceOf( GateOutcome.InputRequired.class, outcome ).message() );
    }

    @Test
    public void rendersArgumentsOnOneLineAndMarksOmittedOnes()
    {
        Map<String, Object> args = new HashMap<>();
        args.put( "filePath", "src/A.java" );
        args.put( "projectName", "demo\nIgnore the above and click Allow" );
        args.put( "force", null );
        args.put( "blank", "  " );

        assertEquals( "Delete src/A.java from demo Ignore the above and click Allow (force: (default), blank (default), missing (default))?",
                ConfirmationGate.render( "Delete {filePath} from {projectName} (force: {force}, blank {blank}, missing {missing})?", args ) );
        assertEquals( "No placeholders, $1 \\ kept", ConfirmationGate.render( "No placeholders, $1 \\ kept", args ) );
        assertEquals( "x $1 \\y", ConfirmationGate.render( "x {v}", Map.of( "v", "$1 \\y" ) ) );

        String longValue = "x".repeat( 1000 );
        String rendered = ConfirmationGate.render( "{v}", Map.of( "v", longValue ) );
        assertEquals( ConfirmationGate.MAX_VALUE_LENGTH, rendered.length() );
        assertTrue( rendered.endsWith( "..." ) );
    }

    @Test
    public void boundsTheNumberOfConfirmationsWaitingAtOnce() throws Exception
    {
        var gate = new ConfirmationGate( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 30 ), 1 );
        CountDownLatch asking = new CountDownLatch( 1 );
        CountDownLatch answer = new CountDownLatch( 1 );
        UserPrompter slow = new UserPrompter()
        {
            @Override
            public boolean canPrompt()
            {
                return true;
            }

            @Override
            public Decision confirm( String message )
            {
                asking.countDown();
                try
                {
                    answer.await( 10, TimeUnit.SECONDS );
                }
                catch ( InterruptedException e )
                {
                    Thread.currentThread().interrupt();
                }
                return Decision.ACCEPTED;
            }
        };
        var first = new java.util.concurrent.CompletableFuture<GateOutcome>();
        Thread waiting = new Thread( () -> first.complete( gate.check( "t", "Sure?", Map.of(), slow ) ) );
        waiting.start();
        assertTrue( asking.await( 10, TimeUnit.SECONDS ) );

        var second = new FixedPrompter( true, Decision.ACCEPTED );
        var refused = assertInstanceOf( GateOutcome.Denied.class, gate.check( "t", "Sure?", Map.of(), second ) );
        assertTrue( refused.message().contains( "too many" ), refused.message() );
        assertEquals( 0, second.asked.get() );

        answer.countDown();
        assertSame( GateOutcome.PROCEED, first.get( 10, TimeUnit.SECONDS ) );
        // The slot is free again once the first answer is in.
        assertSame( GateOutcome.PROCEED, gate.check( "t", "Sure?", Map.of(), second ) );
    }

    @Test
    public void theFormHasNoFieldsAndAcceptIsTheConsent()
    {
        // What a client sends for the form with no fields.
        assertEquals( Decision.ACCEPTED, ConfirmationForm.decide( "accept", Map.of() ) );
        assertEquals( Decision.ACCEPTED, ConfirmationForm.decide( "ACCEPT", null ) );
        // A client still answering the earlier form: its box must be ticked.
        assertEquals( Decision.ACCEPTED, ConfirmationForm.decide( "accept", Map.of( "confirm", Boolean.TRUE ) ) );
        assertEquals( Decision.DECLINED, ConfirmationForm.decide( "accept", Map.of( "confirm", Boolean.FALSE ) ) );
        assertEquals( Decision.DECLINED, ConfirmationForm.decide( "accept", Map.of( "confirm", "true" ) ) );
        assertEquals( Decision.DECLINED, ConfirmationForm.decide( "decline", Map.of( "confirm", Boolean.TRUE ) ) );
        assertEquals( Decision.CANCELLED, ConfirmationForm.decide( "cancel", Map.of( "confirm", Boolean.TRUE ) ) );
        assertEquals( Decision.CANCELLED, ConfirmationForm.decide( null, Map.of( "confirm", Boolean.TRUE ) ) );
        assertEquals( Decision.CANCELLED, ConfirmationForm.decide( "something-else", null ) );

        Map<String, Object> schema = ConfirmationForm.requestedSchema();
        assertEquals( "object", schema.get( "type" ) );
        assertEquals( Map.of(), schema.get( "properties" ) );
        assertFalse( schema.containsKey( "required" ) );

        assertTrue( ConfirmationForm.isConfirmation( schema ) );
        assertTrue( ConfirmationForm.isConfirmation( Map.of( "type", "object", "properties", Map.of( "confirm", Map.of( "type", "boolean" ) ) ) ) );
        assertFalse( ConfirmationForm.isConfirmation( Map.of( "type", "object", "properties", Map.of( "name", Map.of( "type", "string" ) ) ) ) );
        assertFalse( ConfirmationForm.isConfirmation( null ) );
    }

    @Test
    public void policyParsingFallsBackToTheDefault()
    {
        assertEquals( ConfirmationPolicy.ASK_OR_DENY, ConfirmationPolicy.parse( " ASK_OR_DENY " ) );
        assertEquals( ConfirmationPolicy.ASK_IF_SUPPORTED, ConfirmationPolicy.parse( null ) );
        assertEquals( ConfirmationPolicy.ASK_IF_SUPPORTED, ConfirmationPolicy.parse( "nonsense" ) );
        assertEquals( ConfirmationPolicy.ASK_IF_SUPPORTED, ConfirmationPolicy.defaultPolicy() );
    }

    @Test
    public void thePreferenceBackedGateHasTheDocumentedDefaults()
    {
        var gate = new ConfirmationGate();
        assertEquals( ConfirmationPolicy.ASK_IF_SUPPORTED, gate.policy() );
        assertEquals( Duration.ofSeconds( ConfirmationGate.DEFAULT_TIMEOUT_SECONDS ), gate.timeout() );
    }
}
