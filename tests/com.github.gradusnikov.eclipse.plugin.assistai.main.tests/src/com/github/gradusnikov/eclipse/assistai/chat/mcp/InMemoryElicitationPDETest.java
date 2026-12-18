package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.core.runtime.ILog;
import org.eclipse.ui.PlatformUI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.chat.mcp.InMemoryClientServerFactory;
import com.github.gradusnikov.eclipse.assistai.chat.mcp.InMemoryTransport;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmTestTools;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationForm;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.DialogElicitationHandler;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.UserPrompter.Decision;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.testsupport.DialogExpectation;
import com.github.gradusnikov.eclipse.assistai.testsupport.TestDialogInterceptor;

import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;

/**
 * The in-Eclipse chat's client/server pair: the client declares form elicitation, the
 * built-in servers confirm through it, and a slow answer is not cut off by the SDK's
 * default client timeout.
 */
@Timeout( 60 )
public class InMemoryElicitationPDETest
{
    private InMemoryClientServerFactory.InMemorySyncClientServer pair;

    @AfterEach
    public void tearDown()
    {
        if ( pair != null )
        {
            pair.client().closeGracefully();
            pair.server().closeGracefully();
        }
    }

    private InMemoryClientServerFactory factory( ConfirmationPolicy policy, Duration timeout )
    {
        var gate = new ConfirmationGate( policy, timeout, 4 );
        var serverFactory = new McpServerFactory( ILog.of( InMemoryElicitationPDETest.class ), new OperationRegistry(),
                ToolResponseFormat.PLAIN, gate );
        return new InMemoryClientServerFactory( serverFactory, new InMemoryTransport( ILog.of( InMemoryTransport.class ) ) );
    }

    private static McpSchema.CallToolResult destroy( InMemoryClientServerFactory.InMemorySyncClientServer pair )
    {
        return pair.client().callTool( McpSchema.CallToolRequest.builder( "destroy" ).arguments( Map.of( "target", "x" ) ).build() );
    }

    private static String text( McpSchema.CallToolResult result )
    {
        return ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
    }

    @Test
    public void theChatClientDeclaresFormElicitationOnARecentProtocol()
    {
        var tools = new ConfirmTestTools();
        pair = factory( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 30 ) ).creteInMemorySyncClientServerPair( tools, List.of(),
                request -> new ElicitResult( ElicitResult.Action.DECLINE, null ) );

        var init = pair.client().initialize();

        assertFalse( "2024-11-05".equals( init.protocolVersion() ), "elicitation needs 2025-06-18 or later" );
        var capabilities = pair.client().getClientCapabilities();
        assertTrue( capabilities.elicitation() != null && capabilities.elicitation().form() != null );
        assertTrue( capabilities.elicitation().url() == null );
    }

    @Test
    public void theRealDialogConfirmsAChatToolCall()
    {
        var tools = new ConfirmTestTools();
        var factory = factory( ConfirmationPolicy.ASK_OR_DENY, Duration.ofSeconds( 30 ) );
        pair = factory.creteInMemorySyncClientServerPair( tools, List.of() );
        pair.client().initialize();

        TestDialogInterceptor.expect( DialogExpectation.withTitleContaining( DialogElicitationHandler.TITLE )
                .messageContains( "Destroy x?" ).clickButtonContains( DialogElicitationHandler.ALLOW ) );
        var allowed = destroy( pair );
        assertFalse( allowed.isError(), () -> text( allowed ) );
        assertEquals( 1, tools.destroyed.get() );

        TestDialogInterceptor.expect( DialogExpectation.withTitleContaining( DialogElicitationHandler.TITLE )
                .clickButtonContains( DialogElicitationHandler.DENY ) );
        var denied = destroy( pair );
        assertTrue( denied.isError() );
        assertEquals( 1, tools.destroyed.get() );
    }

    /**
     * An answer after 21 s: past the sync server's default 10 s request timeout and the
     * client's default 20 s.
     */
    @Test
    public void aSlowAnswerIsNotCutOffBySdkDefaults()
    {
        var tools = new ConfirmTestTools();
        Function<McpSchema.ElicitFormRequest, ElicitResult> slow = request -> {
            try
            {
                Thread.sleep( 21_000 );
            }
            catch ( InterruptedException e )
            {
                Thread.currentThread().interrupt();
            }
            return new ElicitResult( ElicitResult.Action.ACCEPT, Map.of( ConfirmationForm.FIELD, Boolean.TRUE ) );
        };
        pair = factory( ConfirmationPolicy.ASK_OR_DENY, Duration.ofSeconds( 40 ) ).creteInMemorySyncClientServerPair( tools, List.of(), slow );
        pair.client().initialize();

        var result = destroy( pair );

        assertFalse( result.isError(), () -> text( result ) );
        assertEquals( 1, tools.destroyed.get() );
        assertTrue( InMemoryClientServerFactory.clientRequestTimeout().compareTo( ConfirmationGate.maxTimeout() ) > 0 );
    }

    private InMemoryClientServerFactory factory( AtomicReference<Duration> timeout )
    {
        var gate = new ConfirmationGate( () -> ConfirmationPolicy.ASK_OR_DENY, timeout::get, 4 );
        var serverFactory = new McpServerFactory( ILog.of( InMemoryElicitationPDETest.class ), new OperationRegistry(),
                ToolResponseFormat.PLAIN, gate );
        return new InMemoryClientServerFactory( serverFactory, new InMemoryTransport( ILog.of( InMemoryTransport.class ) ) );
    }

    /**
     * The pair is built once; raising the timeout preference afterwards must give the
     * next confirmation the new, longer time - on the server side as well as in the
     * dialog - without rebuilding the pair.
     */
    @Test
    public void raisingTheTimeoutAfterTheChatWasBuiltTakesEffect()
    {
        var timeout = new AtomicReference<>( Duration.ofSeconds( 1 ) );
        var tools = new ConfirmTestTools();
        Function<McpSchema.ElicitFormRequest, ElicitResult> slowish = request -> {
            sleep( 2_500 );
            return new ElicitResult( ElicitResult.Action.ACCEPT, Map.of( ConfirmationForm.FIELD, Boolean.TRUE ) );
        };
        pair = factory( timeout ).creteInMemorySyncClientServerPair( tools, List.of(), slowish );
        pair.client().initialize();

        timeout.set( Duration.ofSeconds( 20 ) );
        var result = destroy( pair );

        assertFalse( result.isError(), () -> text( result ) );
        assertEquals( 1, tools.destroyed.get() );
    }

    /** Lowering it applies just as immediately: the call is refused at the new deadline. */
    @Test
    public void loweringTheTimeoutAfterTheChatWasBuiltTakesEffect() throws Exception
    {
        var timeout = new AtomicReference<>( Duration.ofSeconds( 30 ) );
        var tools = new ConfirmTestTools();
        CountDownLatch neverAnswered = new CountDownLatch( 1 );
        Function<McpSchema.ElicitFormRequest, ElicitResult> stalled = request -> {
            await( neverAnswered );
            return new ElicitResult( ElicitResult.Action.ACCEPT, Map.of( ConfirmationForm.FIELD, Boolean.TRUE ) );
        };
        pair = factory( timeout ).creteInMemorySyncClientServerPair( tools, List.of(), stalled );
        pair.client().initialize();

        timeout.set( Duration.ofSeconds( 1 ) );
        long started = System.nanoTime();
        var result = destroy( pair );
        long elapsed = TimeUnit.NANOSECONDS.toMillis( System.nanoTime() - started );
        neverAnswered.countDown(); // the late "yes" must not start anything

        assertTrue( result.isError() );
        assertTrue( text( result ).startsWith( "No confirmation from the user within 1 s" ), text( result ) );
        assertTrue( elapsed < 15_000, "refused after " + elapsed + " ms" );
        Thread.sleep( 500 );
        assertEquals( 0, tools.destroyed.get() );
    }

    /**
     * The server fixes the deadline when it asks. The chat's dialog must not get a fresh
     * timeout when it finally starts - here: after the preference was raised from 30 s
     * to an hour - but only what is left of the server's deadline, so it never outlives
     * the call it belongs to.
     * <p>
     * Deterministic: the order (server asks, preference raised, chat handles) is forced
     * with latches; the dialog's expiry is a manual timer the test fires, and the test
     * checks which duration the dialog was given rather than racing a wall clock. The 30 s
     * server deadline leaves ample margin for the dialog to open on a slow machine.
     */
    @Test
    public void aLateChatDialogGetsOnlyWhatIsLeftOfTheServersDeadline() throws Exception
    {
        var timeout = new AtomicReference<>( Duration.ofSeconds( 30 ) );
        var tools = new ConfirmTestTools();
        CountDownLatch opened = new CountDownLatch( 1 );
        CountDownLatch closed = new CountDownLatch( 1 );
        CountDownLatch received = new CountDownLatch( 1 );
        CountDownLatch proceed = new CountDownLatch( 1 );
        List<Duration> granted = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.concurrent.CompletableFuture<Object> expiry = new java.util.concurrent.CompletableFuture<>();
        var dialog = new DialogElicitationHandler( () -> PlatformUI.getWorkbench().getDisplay(), timeout::get, ( message, onOpen ) -> {
            // A dialog nobody answers: open until its expiry closes it.
            boolean[] isClosed = { false };
            onOpen.accept( () -> {
                isClosed[0] = true;
                closed.countDown();
            } );
            opened.countDown();
            var display = org.eclipse.swt.widgets.Display.getCurrent();
            while ( !isClosed[0] )
            {
                if ( !display.readAndDispatch() )
                {
                    display.sleep();
                }
            }
            return Decision.CANCELLED;
        }, wait -> {
            granted.add( wait );
            return expiry;
        } );
        Function<McpSchema.ElicitFormRequest, ElicitResult> late = request -> {
            received.countDown();
            await( proceed );
            return dialog.apply( request );
        };
        pair = factory( timeout ).creteInMemorySyncClientServerPair( tools, List.of(), late );
        pair.client().initialize();

        long asked = System.nanoTime();
        var call = java.util.concurrent.CompletableFuture.supplyAsync( () -> destroy( pair ) );
        try
        {
            assertTrue( received.await( 10, TimeUnit.SECONDS ), "the server asked" );
            timeout.set( Duration.ofHours( 1 ) ); // raised after the server fixed its deadline
            proceed.countDown(); // only now does the chat handle the question

            assertTrue( opened.await( 10, TimeUnit.SECONDS ), "the dialog opened" );
            assertEquals( 1, granted.size() );
            Duration elapsed = Duration.ofNanos( System.nanoTime() - asked );
            Duration limit = Duration.ofSeconds( 30 ).minus( elapsed ).plusSeconds( 1 );
            assertTrue( granted.get( 0 ).compareTo( limit ) <= 0,
                    "the dialog got " + granted.get( 0 ) + ", more than the " + limit + " left of the server's deadline" );
            assertTrue( granted.get( 0 ).compareTo( Duration.ZERO ) > 0 );

            expiry.complete( null ); // the deadline is reached
            assertTrue( closed.await( 10, TimeUnit.SECONDS ), "the dialog was closed at its deadline" );

            var result = call.get( 40, TimeUnit.SECONDS );
            assertTrue( result.isError() );
            // The chat's "cancel" may reach the server before or after its own wait ends:
            // either refusal is correct.
            String refusal = text( result );
            assertTrue( refusal.startsWith( "Cancelled by user" ) || refusal.startsWith( "No confirmation from the user" ), refusal );
            assertEquals( 0, tools.destroyed.get() );
        }
        finally
        {
            proceed.countDown();
            expiry.complete( null );
        }
    }

    private static void sleep( long millis )
    {
        try
        {
            Thread.sleep( millis );
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
        }
    }

    private static void await( CountDownLatch latch )
    {
        try
        {
            latch.await( 30, TimeUnit.SECONDS );
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
        }
    }
}
