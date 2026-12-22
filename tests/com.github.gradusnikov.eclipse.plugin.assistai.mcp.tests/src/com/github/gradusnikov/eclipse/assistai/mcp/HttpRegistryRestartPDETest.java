package com.github.gradusnikov.eclipse.assistai.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerPreferences;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerPreferencesProvider;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerRegistry;
import com.github.gradusnikov.eclipse.assistai.mcp.modern.ModernMcpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.modern.TaskStore;
import com.github.gradusnikov.eclipse.assistai.mcp.modern.TasksFeature;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier;

/**
 * What a preference-triggered restart of the HTTP servers does to work in flight, with
 * the real {@link HttpMcpServerRegistry}: it must not stall on a tool call that is still
 * running, and a task handed out before the restart must still be pollable after it.
 */
@Timeout( 90 )
public class HttpRegistryRestartPDETest
{
    private static final TypeRef<Map<String, Object>> MAP = new TypeRef<>()
    {
    };

    /** Tools that stay in their bodies until released. */
    @McpServer( name = "restart-test" )
    public static class LatchedTools
    {
        final CountDownLatch release        = new CountDownLatch( 1 );
        final CountDownLatch blockingEntered = new CountDownLatch( 1 );
        final AtomicInteger  slowRuns       = new AtomicInteger();

        @Tool( name = "slow", description = "Long work.", longExecution = true, inlineWait = 1, inlineWaitParam = "" )
        public String slow( @ToolParam( name = "token", description = "t" ) String token ) throws InterruptedException
        {
            slowRuns.incrementAndGet();
            if ( !release.await( 60, TimeUnit.SECONDS ) )
            {
                throw new IllegalStateException( "never released" );
            }
            return "slow " + token;
        }

        final AtomicInteger  guardedRuns    = new AtomicInteger();

        @Tool( name = "guarded", description = "Needs a yes.", confirm = "Run {token}?" )
        public String guarded( @ToolParam( name = "token", description = "t" ) String token )
        {
            guardedRuns.incrementAndGet();
            return "guarded " + token;
        }

        @Tool( name = "blocking", description = "Short work that blocks." )
        public String blocking() throws InterruptedException
        {
            blockingEntered.countDown();
            if ( !release.await( 60, TimeUnit.SECONDS ) )
            {
                throw new IllegalStateException( "never released" );
            }
            return "unblocked";
        }
    }

    private final LatchedTools   tools  = new LatchedTools();
    private final McpJsonMapper  mapper = new JacksonMcpJsonMapperSupplier().get();
    private final HttpClient     http   = HttpClient.newHttpClient();
    private final AtomicLong     ids    = new AtomicLong();
    /** 0: the system assigns a free one; the registry reports which. */
    private int                  configuredPort;
    private HttpMcpServerRegistry registry;
    private int                  port;

    @AfterEach
    public void tearDown()
    {
        tools.release.countDown();
        if ( registry != null )
        {
            registry.handleShutdown();
        }
    }

    private HttpMcpServerRegistry registry()
    {
        var preferences = new HttpMcpServerPreferencesProvider()
        {
            @Override
            public HttpMcpServerPreferences get()
            {
                return new HttpMcpServerPreferences( configuredPort, "localhost", "", "" );
            }

            @Override
            public boolean isEnabled()
            {
                return true;
            }
        };
        var descriptor = new McpServerDescriptor( "restart-test", "restart-test", "", Collections.emptyList(), true, true, Collections.emptyList() );
        var repository = new McpServerRepository( new McpServerBuiltins(), ILog.of( getClass() ) )
        {
            @Override
            public List<McpServerDescriptor> listBuiltInServers()
            {
                return List.of( descriptor );
            }

            @Override
            public List<McpServerDescriptor> listStoredServers()
            {
                return List.of();
            }

            @Override
            public Object makeImplementation( String name )
            {
                return tools;
            }
        };
        var gate = new ConfirmationGate( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 30 ), 4 );
        var factory = new McpServerFactory( ILog.of( getClass() ), new OperationRegistry(), ToolResponseFormat.PLAIN, gate );
        return new HttpMcpServerRegistry( preferences, repository, factory, new ModernMcpServerFactory( factory ), ILog.of( getClass() ) );
    }

    @SuppressWarnings( "unchecked" )
    private Map<String, Object> post( String method, Map<String, Object> params, String name ) throws Exception
    {
        Map<String, Object> withMeta = new LinkedHashMap<>( params );
        withMeta.put( "_meta", Map.of( "io.modelcontextprotocol/protocolVersion", "2026-07-28", "io.modelcontextprotocol/clientCapabilities",
                Map.of( "elicitation", Map.of( "form", Map.of() ), "extensions", Map.of( TasksFeature.EXTENSION_ID, Map.of() ) ) ) );
        Map<String, Object> message = Map.of( "jsonrpc", "2.0", "id", ids.incrementAndGet(), "method", method, "params", withMeta );
        var request = HttpRequest.newBuilder( URI.create( "http://localhost:" + port + "/mcp/restart-test" ) )
                .header( "Content-Type", "application/json" ).header( "Accept", "application/json, text/event-stream" )
                .header( "Mcp-Method", method ).header( "MCP-Protocol-Version", "2026-07-28" ).header( "Mcp-Name", name )
                .POST( HttpRequest.BodyPublishers.ofString( mapper.writeValueAsString( message ) ) ).build();
        return mapper.readValue( http.send( request, HttpResponse.BodyHandlers.ofString() ).body(), MAP );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    public void aRestartNeitherStallsNorLosesTasks() throws Exception
    {
        registry = registry();
        registry.restart();
        assertTrue( registry.isRunning() );
        port = registry.getLocalPort();

        // A confirmation asked before the restart...
        var asked = (Map<String, Object>) post( "tools/call", Map.of( "name", "guarded", "arguments", Map.of( "token", "g" ) ), "guarded" )
                .get( "result" );
        assertEquals( "input_required", asked.get( "resultType" ), String.valueOf( asked ) );
        String state = (String) asked.get( "requestState" );

        var created = (Map<String, Object>) post( "tools/call", Map.of( "name", "slow", "arguments", Map.of( "token", "a" ) ), "slow" ).get( "result" );
        assertNotNull( created, "expected a task" );
        assertEquals( "task", created.get( "resultType" ) );
        String taskId = (String) created.get( "taskId" );

        // A plain tool call still inside its body while the servers restart.
        var inFlight = CompletableFuture.supplyAsync( () -> {
            try
            {
                return post( "tools/call", Map.of( "name", "blocking", "arguments", Map.of() ), "blocking" );
            }
            catch ( Exception e )
            {
                return Map.<String, Object> of( "transportError", String.valueOf( e ) );
            }
        } );
        assertTrue( tools.blockingEntered.await( 20, TimeUnit.SECONDS ) );

        Instant before = Instant.now();
        registry.restart();
        long restartMillis = Duration.between( before, Instant.now() ).toMillis();
        port = registry.getLocalPort();
        System.out.println( "[HttpRegistryRestartPDETest] restart with a call in flight took " + restartMillis + " ms" );
        assertTrue( registry.isRunning() );
        assertTrue( restartMillis < 15_000, "restart stalled for " + restartMillis + " ms" );

        var afterRestart = post( TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), taskId );
        System.out.println( "[HttpRegistryRestartPDETest] tasks/get after restart: " + afterRestart );
        assertNotNull( afterRestart.get( "result" ), "the task handed out before the restart is lost: " + afterRestart );

        // ...is answered after it: the sealing key and the ledger outlived the old servers.
        var answered = (Map<String, Object>) post( "tools/call", Map.of( "name", "guarded", "arguments", Map.of( "token", "g" ), "inputResponses",
                Map.of( "confirm", Map.of( "action", "accept", "content", Map.of( "confirm", true ) ) ), "requestState", state ), "guarded" )
                .get( "result" );
        assertNotNull( answered, "the pre-restart confirmation could not be answered" );
        assertEquals( "guarded g", text( answered ) );
        assertEquals( 1, tools.guardedRuns.get() );

        tools.release.countDown();
        System.out.println( "[HttpRegistryRestartPDETest] the in-flight call ended with: " + inFlight.get( 30, TimeUnit.SECONDS ) );

        Map<String, Object> task = Map.of();
        Instant deadline = Instant.now().plusSeconds( 20 );
        while ( Instant.now().isBefore( deadline ) )
        {
            task = (Map<String, Object>) post( TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), taskId ).get( "result" );
            if ( !TaskStore.WORKING.equals( task.get( "status" ) ) )
            {
                break;
            }
            Thread.sleep( 50 );
        }
        assertEquals( TaskStore.COMPLETED, task.get( "status" ), task.toString() );
        assertEquals( "slow a", text( (Map<String, Object>) task.get( "result" ) ), "the task's own result survived the restart" );
        assertEquals( 1, tools.slowRuns.get() );
    }

    @Test
    public void aServerWhosePortIsTakenIsNotRunning() throws Exception
    {
        registry = registry();
        try ( ServerSocket other = new ServerSocket( 0, 1, InetAddress.getByName( "localhost" ) ) )
        {
            configuredPort = other.getLocalPort();
            registry.restart();

            assertFalse( registry.isRunning() );
            assertFalse( registry.isServing( "restart-test" ) );
            assertEquals( List.of(), registry.listEndpoints() );
            assertEquals( -1, registry.getLocalPort() );
        }

        registry.restart();
        assertTrue( registry.isServing( "restart-test" ), "it starts once the port is free" );
        assertFalse( registry.isServing( "another" ) );
        assertEquals( 1, registry.listEndpoints().size() );
    }

    @Test
    public void nothingStartsAfterTheShutdown()
    {
        AtomicInteger changes = new AtomicInteger();
        registry = registry();
        registry.addStatusListener( changes::incrementAndGet );
        registry.restart();
        assertEquals( 1, changes.get() );

        registry.handleShutdown();
        assertFalse( registry.isRunning() );
        assertFalse( registry.isServing( "restart-test" ) );

        registry.restart();
        registry.restartLater();
        assertFalse( registry.isRunning(), "a restart that comes too late" );
        assertEquals( 1, changes.get() );
    }

    @SuppressWarnings( "unchecked" )
    private static String text( Map<String, Object> toolResult )
    {
        return (String) ( (List<Map<String, Object>>) toolResult.get( "content" ) ).get( 0 ).get( "text" );
    }

}
