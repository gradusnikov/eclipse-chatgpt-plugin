package com.github.gradusnikov.eclipse.assistai.mcp.modern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmTestTools;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.TestClock;
import com.github.gradusnikov.eclipse.assistai.mcp.http.DualProtocolServlet;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.models.ToolResponseFormat;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;

/**
 * The ways a 2026-07-28 retry could try to make a confirmed tool run without - or more
 * than once for - a real, timely "yes", sent as raw HTTP so every header, capability and
 * piece of state is under the test's control. Subclasses run the same cases against the
 * dual-protocol {@code /mcp} endpoint and the modern-only {@code /mcp2} endpoint, both
 * mounted as production mounts them.
 * <p>
 * Deterministic: deadlines move with a {@link TestClock}, overlap is forced with
 * latches, and waiting is on observable state rather than on sleeps.
 */
@Timeout( 60 )
public abstract class ModernConfirmationSecurityPDETestBase
{
    private static final TypeRef<Map<String, Object>> MAP = new TypeRef<>()
    {
    };

    private static final String SERVER = "confirm-test";

    protected Tomcat                                  tomcat;
    protected ConfirmTestTools                        tools;
    protected ModernMcpServerFactory                  modernFactory;
    protected final AtomicReference<ConfirmationPolicy> policy  = new AtomicReference<>( ConfirmationPolicy.ASK_IF_SUPPORTED );
    protected final AtomicReference<Duration>           timeout = new AtomicReference<>( Duration.ofSeconds( 120 ) );
    protected final TestClock                           clock   = new TestClock();
    protected final McpJsonMapper                       mapper  = new JacksonMcpJsonMapperSupplier().get();
    private final AtomicLong                            ids     = new AtomicLong();
    private final HttpClient                            http    = HttpClient.newHttpClient();
    protected String                                    endpoint;
    protected int                                       port;

    /** Form-capable client. */
    protected static final Map<String, Object> FORM = Map.of( "elicitation", Map.of( "form", Map.of() ) );

    /** Form-capable client that also declared the tasks extension. */
    protected static final Map<String, Object> FORM_AND_TASKS = Map.of( "elicitation", Map.of( "form", Map.of() ), "extensions",
            Map.of( TasksFeature.EXTENSION_ID, Map.of() ) );

    /** A client that declared nothing. */
    protected static final Map<String, Object> NOTHING = Map.of();

    /**
     * @return {@code true} to talk to the dual-protocol {@code /mcp} endpoint,
     *         {@code false} for the modern-only {@code /mcp2} endpoint
     */
    protected abstract boolean dualEndpoint();

    @BeforeEach
    public void start() throws Exception
    {
        tools = new ConfirmTestTools();
        var gate = new ConfirmationGate( policy::get, timeout::get, 2 );
        var legacyFactory = new McpServerFactory( ILog.of( getClass() ), new OperationRegistry(), ToolResponseFormat.PLAIN, gate );
        modernFactory = new ModernMcpServerFactory( legacyFactory, clock );
        var modernServer = modernFactory.createServer( tools, List.of(), "" );

        String dual = "/mcp/" + SERVER;
        String modernOnly = "/mcp2/" + SERVER;
        var legacy = HttpServletStreamableServerTransportProvider.builder().jsonMapper( mapper ).mcpEndpoint( dual ).build();
        legacyFactory.createSyncServer( tools, legacy );
        var dualServlet = new DualProtocolServlet( legacy, HttpServletMcpTransport.builder( modernServer ).jsonMapper( mapper ).endpoint( dual ).build(),
                mapper, 64 * 1024 );
        var modernServlet = HttpServletMcpTransport.builder( modernServer ).jsonMapper( mapper ).endpoint( modernOnly ).build();

        org.apache.catalina.webresources.TomcatURLStreamHandlerFactory.disable();
        tomcat = new Tomcat();
        tomcat.setPort( 0 ); // the system assigns a free port, read back after start
        tomcat.setHostname( "localhost" );
        String baseDir = System.getProperty( "java.io.tmpdir" );
        tomcat.setBaseDir( baseDir );
        Context context = tomcat.addContext( "", baseDir );
        mount( context, "dual", dual, dualServlet );
        mount( context, "modern", modernOnly, modernServlet );
        tomcat.getConnector();
        tomcat.start();
        port = tomcat.getConnector().getLocalPort();
        endpoint = dualEndpoint() ? dual : modernOnly;
    }

    private static void mount( Context context, String name, String path, jakarta.servlet.Servlet servlet )
    {
        var wrapper = context.createWrapper();
        wrapper.setName( name );
        wrapper.setServlet( servlet );
        wrapper.setAsyncSupported( true );
        wrapper.setLoadOnStartup( 1 );
        context.addChild( wrapper );
        context.addServletMappingDecoded( path + "/*", name );
    }

    @AfterEach
    public void stop() throws Exception
    {
        tools.slowGate.countDown();
        tools.blockingGate.countDown();
        if ( tomcat != null )
        {
            tomcat.stop();
            tomcat.destroy();
        }
    }

    // ---------------------------------------------------------------- raw protocol

    /** A JSON-RPC exchange: the HTTP status and the decoded response. */
    protected record Rpc( int status, Map<String, Object> body )
    {
        @SuppressWarnings( "unchecked" )
        Map<String, Object> result()
        {
            assertEquals( null, body.get( "error" ), () -> "expected a result, got " + body );
            return (Map<String, Object>) body.get( "result" );
        }

        @SuppressWarnings( "unchecked" )
        int errorCode()
        {
            var error = (Map<String, Object>) body.get( "error" );
            assertNotNull( error, () -> "expected an error, got " + body );
            return ( (Number) error.get( "code" ) ).intValue();
        }
    }

    protected Rpc post( String method, Map<String, Object> params, Map<String, Object> capabilities, String nameHeader ) throws Exception
    {
        Map<String, Object> withMeta = new LinkedHashMap<>( params );
        withMeta.put( "_meta", Map.of( McpSchema.MetaKeys.PROTOCOL_VERSION, McpSchema.LATEST_PROTOCOL_VERSION, McpSchema.MetaKeys.CLIENT_CAPABILITIES,
                capabilities ) );
        Map<String, Object> message = new LinkedHashMap<>();
        message.put( "jsonrpc", "2.0" );
        message.put( "id", ids.incrementAndGet() );
        message.put( "method", method );
        message.put( "params", withMeta );
        var request = HttpRequest.newBuilder( URI.create( "http://localhost:" + port + endpoint ) )
                .header( "Content-Type", "application/json" )
                .header( "Accept", "application/json, text/event-stream" )
                .header( "Mcp-Method", method )
                .header( "MCP-Protocol-Version", McpSchema.LATEST_PROTOCOL_VERSION );
        if ( nameHeader != null )
        {
            request.header( "Mcp-Name", nameHeader );
        }
        var response = http.send( request.POST( HttpRequest.BodyPublishers.ofString( mapper.writeValueAsString( message ) ) ).build(),
                HttpResponse.BodyHandlers.ofString() );
        String body = response.body();
        if ( body.startsWith( "event:" ) || body.contains( "\ndata: " ) )
        {
            // An event stream: the last data line carries the response.
            String json = null;
            for ( String line : body.split( "\n" ) )
            {
                if ( line.startsWith( "data: " ) )
                {
                    json = line.substring( 6 );
                }
            }
            body = json;
        }
        return new Rpc( response.statusCode(), body == null || body.isBlank() ? Map.of() : mapper.readValue( body, MAP ) );
    }

    protected Rpc callTool( String tool, Map<String, Object> arguments, Map<String, Object> capabilities, Map<String, Object> inputResponses,
            String requestState ) throws Exception
    {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put( "name", tool );
        params.put( "arguments", arguments );
        if ( inputResponses != null )
        {
            params.put( "inputResponses", inputResponses );
        }
        if ( requestState != null )
        {
            params.put( "requestState", requestState );
        }
        return post( "tools/call", params, capabilities, tool );
    }

    /** Asks a fresh question and returns its sealed state. */
    protected String ask( String tool, Map<String, Object> arguments, Map<String, Object> capabilities ) throws Exception
    {
        var asked = callTool( tool, arguments, capabilities, null, null ).result();
        assertEquals( "input_required", asked.get( "resultType" ), asked::toString );
        @SuppressWarnings( "unchecked" )
        var requests = (Map<String, Object>) asked.get( "inputRequests" );
        assertTrue( requests.containsKey( ModernMcpServerFactory.CONFIRM_KEY ) );
        String state = (String) asked.get( "requestState" );
        assertNotNull( state );
        return state;
    }

    protected static Map<String, Object> answer( String action )
    {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put( "action", action );
        if ( "accept".equals( action ) )
        {
            result.put( "content", Map.of( "confirm", true ) );
        }
        return Map.of( ModernMcpServerFactory.CONFIRM_KEY, result );
    }

    @SuppressWarnings( "unchecked" )
    protected static String text( Map<String, Object> toolResult )
    {
        return (String) ( (List<Map<String, Object>>) toolResult.get( "content" ) ).get( 0 ).get( "text" );
    }

    protected static boolean isError( Map<String, Object> toolResult )
    {
        return Boolean.TRUE.equals( toolResult.get( "isError" ) );
    }

    private static final Map<String, Object> X = Map.of( "target", "x" );

    // ---------------------------------------------------------------- cases

    @Test
    public void anAcceptedRetryRunsTheToolOnce() throws Exception
    {
        String state = ask( "destroy", X, FORM );
        var result = callTool( "destroy", X, FORM, answer( "accept" ), state ).result();
        assertFalse( isError( result ), () -> text( result ) );
        assertEquals( 1, tools.destroyed.get() );
    }

    /** Finding 1: a refusal is final even when the retry no longer declares FORM. */
    @Test
    public void aDeclineOrCancelStaysFinalWhenTheRetryDropsTheFormCapability() throws Exception
    {
        for ( String refusal : List.of( "decline", "cancel" ) )
        {
            String state = ask( "destroy", X, FORM );
            var result = callTool( "destroy", X, NOTHING, answer( refusal ), state ).result();
            assertTrue( isError( result ), () -> refusal + ": " + result );
        }
        assertEquals( 0, tools.destroyed.get() );
    }

    /** Finding 1: state issued for other arguments never confirms this call, capability or not. */
    @Test
    public void aRetryWithSwappedArgumentsNeverRuns() throws Exception
    {
        for ( var capabilities : List.of( FORM, NOTHING ) )
        {
            for ( String action : List.of( "accept", "decline", "cancel" ) )
            {
                String state = ask( "destroy", Map.of( "target", "harmless.txt" ), FORM );
                var result = callTool( "destroy", Map.of( "target", "everything" ), capabilities, answer( action ), state ).result();
                assertTrue( isError( result ), () -> action + "/" + capabilities + ": " + result );
                assertTrue( text( result ).contains( "not valid" ), text( result ) );

                // The mismatch did not use the question up: its own call can still answer
                // it - here with a refusal, which also frees its lease.
                var own = callTool( "destroy", Map.of( "target", "harmless.txt" ), FORM, answer( "decline" ), state ).result();
                assertTrue( text( own ).startsWith( "Declined by user" ), text( own ) );
            }
        }
        assertEquals( 0, tools.destroyed.get() );
    }

    /** Finding 1: switching the policy to ALWAYS_ALLOW does not turn an outstanding "no" into a run. */
    @Test
    public void aRefusalStaysFinalAfterAlwaysAllowIsSwitchedOn() throws Exception
    {
        String declined = ask( "destroy", X, FORM );
        String accepted = ask( "destroy", Map.of( "target", "y" ), FORM );
        policy.set( ConfirmationPolicy.ALWAYS_ALLOW );

        assertTrue( isError( callTool( "destroy", X, NOTHING, answer( "decline" ), declined ).result() ) );
        assertEquals( 0, tools.destroyed.get() );

        assertFalse( isError( callTool( "destroy", Map.of( "target", "y" ), NOTHING, answer( "accept" ), accepted ).result() ) );
        assertEquals( 1, tools.destroyed.get() );

        // A fresh call under ALWAYS_ALLOW is not asked at all.
        var fresh = callTool( "destroy", Map.of( "target", "z" ), NOTHING, null, null ).result();
        assertEquals( "complete", fresh.get( "resultType" ) );
        assertEquals( 2, tools.destroyed.get() );
    }

    @Test
    public void answersWithoutStateNeverRun() throws Exception
    {
        for ( var capabilities : List.of( FORM, NOTHING ) )
        {
            var result = callTool( "destroy", X, capabilities, answer( "accept" ), null ).result();
            assertTrue( isError( result ), result::toString );
        }
        assertEquals( 0, tools.destroyed.get() );
    }

    @Test
    public void forgedStateIsRejectedBeforeTheTool() throws Exception
    {
        ask( "destroy", X, FORM );
        assertEquals( -32602, callTool( "destroy", X, FORM, answer( "accept" ), "forged.state" ).errorCode() );
        assertEquals( 0, tools.destroyed.get() );
    }

    /** Finding 3: outstanding modern questions hold leases until answered or expired. */
    @Test
    public void outstandingQuestionsAreCapped() throws Exception
    {
        String first = ask( "destroy", Map.of( "target", "1" ), FORM );
        ask( "destroy", Map.of( "target", "2" ), FORM );

        var refused = callTool( "destroy", Map.of( "target", "3" ), FORM, null, null ).result();
        assertTrue( isError( refused ), refused::toString );
        assertTrue( text( refused ).contains( "too many" ), text( refused ) );

        // Answering frees a lease.
        assertFalse( isError( callTool( "destroy", Map.of( "target", "1" ), FORM, answer( "accept" ), first ).result() ) );
        ask( "destroy", Map.of( "target", "4" ), FORM );
        assertTrue( isError( callTool( "destroy", Map.of( "target", "5" ), FORM, null, null ).result() ) );

        // So does the deadline.
        clock.advance( timeout.get().plusSeconds( 1 ) );
        ask( "destroy", Map.of( "target", "6" ), FORM );
        assertEquals( 1, tools.destroyed.get() );
    }

    /** Finding 4: the answer window is the confirmation timeout in force when asked. */
    @Test
    public void aLateAcceptAfterTheConfiguredTimeoutNeverRuns() throws Exception
    {
        timeout.set( Duration.ofSeconds( 30 ) );
        String state = ask( "destroy", X, FORM );
        clock.advance( Duration.ofSeconds( 31 ) );

        var result = callTool( "destroy", X, FORM, answer( "accept" ), state ).result();
        assertTrue( isError( result ) );
        assertTrue( text( result ).startsWith( "No confirmation from the user" ), text( result ) );
        assertEquals( 0, tools.destroyed.get() );
    }

    /** Finding 4: a timeout longer than the replay retention is honoured too. */
    @Test
    public void aTimeoutLongerThanTenMinutesIsHonoured() throws Exception
    {
        timeout.set( Duration.ofMinutes( 20 ) );
        String state = ask( "destroy", X, FORM );
        clock.advance( Duration.ofMinutes( 15 ) );

        var result = callTool( "destroy", X, FORM, answer( "accept" ), state ).result();
        assertFalse( isError( result ), () -> text( result ) );
        assertEquals( 1, tools.destroyed.get() );
    }

    /** Duplicate retries that overlap with the first one's execution run the body once. */
    @Test
    public void overlappingDuplicateRetriesRunTheBodyOnce() throws Exception
    {
        String state = ask( "blockingDestroy", X, FORM );
        var first = CompletableFuture.supplyAsync( () -> unchecked( () -> callTool( "blockingDestroy", X, FORM, answer( "accept" ), state ) ) );
        assertTrue( tools.blockingEntered.await( 20, TimeUnit.SECONDS ), "the first retry is inside the tool" );

        var second = CompletableFuture.supplyAsync( () -> unchecked( () -> callTool( "blockingDestroy", X, FORM, answer( "accept" ), state ) ) );
        waitFor( () -> modernFactory.ledger().duplicateClaims() >= 1, "the second retry to reach the server as a duplicate" );

        assertEquals( 1, tools.blocked.get(), "both retries are active, the body was entered once" );
        assertFalse( first.isDone() );
        assertFalse( second.isDone() );

        tools.blockingGate.countDown();
        var a = first.get( 20, TimeUnit.SECONDS ).result();
        var b = second.get( 20, TimeUnit.SECONDS ).result();
        assertFalse( isError( a ), () -> text( a ) );
        assertEquals( text( a ), text( b ) );
        assertEquals( 1, tools.blocked.get() );
    }

    /**
     * Findings 5 and the task handoff: a confirmed long tool becomes a real task; a
     * duplicate retry without the tasks capability gets no task handle (and runs
     * nothing), and the task completes with the tool's result.
     */
    @Test
    @SuppressWarnings( "unchecked" )
    public void aConfirmedLongToolBecomesATaskAndDuplicatesNeedTheCapability() throws Exception
    {
        tools.slowGate = new java.util.concurrent.CountDownLatch( 1 );
        String state = ask( "slowDestroy", X, FORM_AND_TASKS );

        var created = callTool( "slowDestroy", X, FORM_AND_TASKS, answer( "accept" ), state ).result();
        assertEquals( "task", created.get( "resultType" ), created::toString );
        assertEquals( TaskStore.WORKING, created.get( "status" ) );
        String taskId = (String) created.get( "taskId" );

        assertEquals( McpSchema.ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY,
                callTool( "slowDestroy", X, FORM, answer( "accept" ), state ).errorCode() );
        var again = callTool( "slowDestroy", X, FORM_AND_TASKS, answer( "accept" ), state ).result();
        assertEquals( taskId, again.get( "taskId" ), "a duplicate with the capability gets the same task" );
        assertEquals( 1, tools.slowDestroyed.get(), "nothing ran twice" );

        tools.slowGate.countDown();
        Map<String, Object> task = Map.of();
        Instant deadline = Instant.now().plusSeconds( 20 );
        while ( Instant.now().isBefore( deadline ) )
        {
            task = post( TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), FORM_AND_TASKS, taskId ).result();
            if ( !TaskStore.WORKING.equals( task.get( "status" ) ) )
            {
                break;
            }
            Thread.sleep( 50 );
        }
        assertEquals( TaskStore.COMPLETED, task.get( "status" ), task.toString() );
        assertEquals( "slowly destroyed x", text( (Map<String, Object>) task.get( "result" ) ) );
    }

    /** Finding 11: over HTTP the task methods require Mcp-Name. */
    @Test
    public void taskMethodsOverHttpRequireTheNameHeader() throws Exception
    {
        tools.slowGate = new java.util.concurrent.CountDownLatch( 1 );
        policy.set( ConfirmationPolicy.ALWAYS_ALLOW );
        var created = callTool( "slowDestroy", X, FORM_AND_TASKS, null, null ).result();
        String taskId = (String) created.get( "taskId" );
        assertNotNull( taskId, created::toString );

        Map<String, Map<String, Object>> methods = Map.of( TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), TasksFeature.METHOD_CANCEL,
                Map.of( "taskId", taskId ), TasksFeature.METHOD_UPDATE, Map.of( "taskId", taskId, "inputResponses", Map.of() ) );
        for ( var method : methods.entrySet() )
        {
            assertEquals( McpSchema.ErrorCodes.HEADER_MISMATCH, post( method.getKey(), method.getValue(), FORM_AND_TASKS, null ).errorCode(),
                    method.getKey() + " without Mcp-Name" );
            assertEquals( McpSchema.ErrorCodes.HEADER_MISMATCH, post( method.getKey(), method.getValue(), FORM_AND_TASKS, "other" ).errorCode(),
                    method.getKey() + " with another task's Mcp-Name" );
        }
        assertEquals( TaskStore.WORKING, post( TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), FORM_AND_TASKS, taskId ).result().get( "status" ),
                "the refused cancel did not cancel" );
        post( TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), FORM_AND_TASKS, taskId ).result();
    }

    // ---------------------------------------------------------------- helpers

    @FunctionalInterface
    protected interface Call<T>
    {
        T run() throws Exception;
    }

    protected static <T> T unchecked( Call<T> call )
    {
        try
        {
            return call.run();
        }
        catch ( Exception e )
        {
            throw new IllegalStateException( e );
        }
    }

    protected static void waitFor( java.util.function.BooleanSupplier condition, String what ) throws InterruptedException
    {
        Instant deadline = Instant.now().plusSeconds( 20 );
        while ( !condition.getAsBoolean() )
        {
            if ( Instant.now().isAfter( deadline ) )
            {
                throw new AssertionError( "timed out waiting for " + what );
            }
            Thread.sleep( 10 );
        }
    }

}
