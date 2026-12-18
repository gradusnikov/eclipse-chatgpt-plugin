package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.eclipse.core.runtime.ILog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.chat.mcp.InMemoryTransport;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmTestTools;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.DialogElicitationHandler;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.UserPrompter.Decision;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.json.schema.jackson2.JacksonJsonSchemaValidatorSupplier;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpServerTransportProvider;

/**
 * The legacy SDK session behind the in-memory transport (SDK 2.2.0
 * {@code McpServerSession.sendRequest}) forgets a pending server-to-client request only
 * when the client answers it: neither the SDK timeout nor our interrupting the asking
 * worker removes it. The chat's own handler therefore always answers - at the deadline
 * the server sent - so abandoned confirmations are eventually forgotten. A client that
 * never answers leaves one entry per abandoned confirmation until it does; the second
 * test pins that SDK 2.2.0 behaviour (if an SDK upgrade starts cleaning up by itself,
 * that test is the one to update).
 */
@Timeout( 60 )
public class InMemoryPendingRequestsPDETest
{
    private static final int ABANDONED = 5;

    private record Pair( McpSyncClient client, McpSyncServer server, McpServerTransportProvider provider )
    {
    }

    private static Pair pair( ConfirmTestTools tools, Function<McpSchema.ElicitFormRequest, McpSchema.ElicitResult> handler )
    {
        var gate = new ConfirmationGate( ConfirmationPolicy.ASK_OR_DENY, Duration.ofMillis( 400 ), 4 );
        var factory = new McpServerFactory( ILog.of( InMemoryPendingRequestsPDETest.class ), new OperationRegistry(), ToolResponseFormat.PLAIN, gate );
        var transports = new InMemoryTransport( ILog.of( InMemoryTransport.class ) ).createEntangledTransportPair();
        var server = factory.createSyncServer( tools, transports.getServerTransport() );
        var client = McpClient.sync( transports.getClientTransport() )
                .capabilities( McpSchema.ClientCapabilities.builder().elicitation( true, false ).build() )
                .elicitation( handler )
                .requestTimeout( Duration.ofSeconds( 30 ) )
                .jsonSchemaValidator( new JacksonJsonSchemaValidatorSupplier().get() )
                .build();
        client.initialize();
        return new Pair( client, server, transports.getServerTransport() );
    }

    /** The number of server-to-client requests the SDK session still waits for. */
    private static int pending( McpServerTransportProvider provider ) throws Exception
    {
        Field sessionField = provider.getClass().getDeclaredField( "session" );
        sessionField.setAccessible( true );
        Object session = sessionField.get( provider );
        Field pendingField = session.getClass().getDeclaredField( "pendingResponses" );
        pendingField.setAccessible( true );
        return ( (Map<?, ?>) pendingField.get( session ) ).size();
    }

    private static void abandon( Pair pair, ConfirmTestTools tools )
    {
        for ( int i = 0; i < ABANDONED; i++ )
        {
            var result = pair.client().callTool( McpSchema.CallToolRequest.builder( "destroy" ).arguments( Map.of( "target", "t" + i ) ).build() );
            assertTrue( result.isError() );
        }
        assertEquals( 0, tools.destroyed.get() );
    }

    private static int awaitPending( McpServerTransportProvider provider, int expected ) throws Exception
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos( 10 );
        int now = pending( provider );
        while ( now != expected && System.nanoTime() < deadline )
        {
            Thread.sleep( 20 );
            now = pending( provider );
        }
        return now;
    }

    @Test
    public void abandonedChatConfirmationsAreEventuallyForgotten() throws Exception
    {
        var tools = new ConfirmTestTools();
        // The chat's handler with a dialog nobody answers: it closes at the deadline the
        // server sent, and the handler answers "cancel".
        var handler = new DialogElicitationHandler( () -> PlatformUI.getWorkbench().getDisplay(), () -> Duration.ofHours( 1 ), ( message, onOpen ) -> {
            boolean[] closed = { false };
            onOpen.accept( () -> closed[0] = true );
            Display display = Display.getCurrent();
            while ( !closed[0] )
            {
                if ( !display.readAndDispatch() )
                {
                    display.sleep();
                }
            }
            return Decision.CANCELLED;
        } );
        var pair = pair( tools, handler );
        try
        {
            abandon( pair, tools );
            // Eventual, not instant: each "cancel" arrives when its dialog closes at the
            // deadline, around when the server stops waiting.
            assertEquals( 0, awaitPending( pair.provider(), 0 ), "every abandoned confirmation was answered, and then forgotten" );
        }
        finally
        {
            pair.client().closeGracefully();
            pair.server().closeGracefully();
        }
    }

    /** What the SDK keeps when a client does not answer, until it does. */
    @Test
    public void aClientThatNeverAnswersLeavesOnePendingRequestPerConfirmation() throws Exception
    {
        var tools = new ConfirmTestTools();
        CountDownLatch never = new CountDownLatch( 1 );
        CountDownLatch arrived = new CountDownLatch( ABANDONED );
        var pair = pair( tools, request -> {
            arrived.countDown();
            try
            {
                never.await( 30, TimeUnit.SECONDS );
            }
            catch ( InterruptedException e )
            {
                Thread.currentThread().interrupt();
            }
            return new McpSchema.ElicitResult( McpSchema.ElicitResult.Action.CANCEL, null );
        } );
        try
        {
            abandon( pair, tools );
            // Every question reached the client - and so was registered as pending before
            // it was sent - and none was answered.
            assertTrue( arrived.await( 10, TimeUnit.SECONDS ), "all questions reached the client" );
            assertEquals( ABANDONED, pending( pair.provider() ), "one pending SDK request per unanswered confirmation" );
            never.countDown();
            assertEquals( 0, awaitPending( pair.provider(), 0 ), "a late answer still clears them" );
        }
        finally
        {
            never.countDown();
            pair.client().closeGracefully();
            pair.server().closeGracefully();
        }
    }
}
