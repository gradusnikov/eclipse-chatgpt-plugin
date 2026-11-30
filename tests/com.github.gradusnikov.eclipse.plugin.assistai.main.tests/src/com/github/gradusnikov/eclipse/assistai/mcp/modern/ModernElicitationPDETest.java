package com.github.gradusnikov.eclipse.assistai.mcp.modern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmTestTools;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationForm;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.http.DualProtocolServlet;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.models.ToolResponseFormat;

import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;

/**
 * The 2026-07-28 server, end to end through embedded Tomcat: discovery, tools, the
 * return-and-retry confirmation, and every way a retry can try to get a destructive
 * tool to run without (or more than once for) a real answer. The same tests run against
 * the separate {@code /mcp2} path and the dual-protocol {@code /mcp} path, where a
 * legacy client is also checked against the same URL.
 */
@Timeout( 60 )
public class ModernElicitationPDETest
{
    /** Small enough that Tomcat swallows the unread rest of a refused body. */
    private static final int SMALL_BODY_LIMIT = 64 * 1024;

    private Tomcat tomcat;
    private ConfirmTestTools tools;
    private int port;
    private String endpoint;
    private McpServerFactory legacyFactory;

    @AfterEach
    public void tearDown() throws Exception
    {
        if ( tomcat != null )
        {
            tomcat.stop();
            tomcat.destroy();
            tomcat = null;
        }
    }

    /**
     * @param dual {@code true} to mount both protocols on {@code /mcp/confirm-test} as
     *             production does; {@code false} for the modern server alone on
     *             {@code /mcp2/confirm-test}
     */
    private void start( ConfirmationPolicy policy, boolean dual ) throws Exception
    {
        tools = new ConfirmTestTools();
        var gate = new ConfirmationGate( policy, Duration.ofSeconds( 30 ), 4 );
        legacyFactory = new McpServerFactory( ILog.of( ModernElicitationPDETest.class ), new OperationRegistry(), ToolResponseFormat.PLAIN, gate );
        var modernServer = new ModernMcpServerFactory( legacyFactory ).createServer( tools, List.of(), "" );
        var mapper = new JacksonMcpJsonMapperSupplier().get();

        endpoint = ( dual ? "/mcp/" : "/mcp2/" ) + "confirm-test";
        var modern = HttpServletMcpTransport.builder( modernServer ).jsonMapper( mapper ).endpoint( endpoint ).build();
        jakarta.servlet.http.HttpServlet servlet = modern;
        if ( dual )
        {
            var legacy = HttpServletStreamableServerTransportProvider.builder().jsonMapper( mapper ).mcpEndpoint( endpoint ).build();
            legacyFactory.createSyncServer( tools, legacy );
            servlet = new DualProtocolServlet( legacy, modern, mapper, SMALL_BODY_LIMIT );
        }

        org.apache.catalina.webresources.TomcatURLStreamHandlerFactory.disable();
        tomcat = new Tomcat();
        tomcat.setPort( 0 ); // the system assigns a free port, read back after start
        tomcat.setHostname( "localhost" );
        String baseDir = System.getProperty( "java.io.tmpdir" );
        tomcat.setBaseDir( baseDir );
        Context context = tomcat.addContext( "", baseDir );
        var wrapper = context.createWrapper();
        wrapper.setName( "mcp" );
        wrapper.setServlet( servlet );
        wrapper.setAsyncSupported( true );
        wrapper.setLoadOnStartup( 1 );
        context.addChild( wrapper );
        context.addServletMappingDecoded( endpoint + "/*", "mcp" );
        tomcat.getConnector(); // creates the default HTTP connector
        tomcat.start();
        port = tomcat.getConnector().getLocalPort();
    }

    private McpSyncClient client( McpSchema.ElicitResult answer, AtomicInteger asked )
    {
        var transport = HttpClientMcpTransport.builder( "http://localhost:" + port + endpoint )
                .jsonMapper( new JacksonMcpJsonMapperSupplier().get() ).build();
        var builder = McpClient.sync( transport ).roundTimeout( Duration.ofSeconds( 30 ) );
        if ( answer != null )
        {
            builder.formElicitation( request -> {
                asked.incrementAndGet();
                return answer;
            } );
        }
        return builder.build();
    }

    private static McpSchema.ElicitResult accept()
    {
        return new McpSchema.ElicitResult( McpSchema.ElicitResult.Action.ACCEPT, Map.of( ConfirmationForm.FIELD, Boolean.TRUE ) );
    }

    private static String text( McpSchema.CallToolResult result )
    {
        return ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
    }

    @Test
    public void discoversAndListsTheSameToolsOnTheSeparatePath() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, false );
        var client = client( null, new AtomicInteger() );

        var discover = client.discover();
        assertTrue( discover.supportedVersions().contains( McpSchema.LATEST_PROTOCOL_VERSION ) );
        assertEquals( "confirm-test", serverName( discover ) );
        assertNotNull( discover.capabilities().tools() );

        var names = client.tools().list().tools().stream().map( McpSchema.Tool::name ).toList();
        assertTrue( names.containsAll( List.of( "destroy", "slowDestroy", "harmless" ) ), names.toString() );
    }

    @Test
    public void aConfirmedCallRunsOnceThroughTheRetry() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, false );
        AtomicInteger asked = new AtomicInteger();
        var client = client( accept(), asked );

        var result = client.tool( "destroy" ).arguments( Map.of( "target", "x" ) ).call();

        assertFalse( Boolean.TRUE.equals( result.isError() ), () -> text( result ) );
        assertEquals( "destroyed x", text( result ) );
        assertEquals( 1, asked.get() );
        assertEquals( 1, tools.destroyed.get() );
    }

    @Test
    public void aDeclinedCallNeverRuns() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, false );
        var client = client( new McpSchema.ElicitResult( McpSchema.ElicitResult.Action.DECLINE, null ), new AtomicInteger() );

        var result = client.tool( "destroy" ).arguments( Map.of( "target", "x" ) ).call();

        assertTrue( Boolean.TRUE.equals( result.isError() ) );
        assertTrue( text( result ).startsWith( "Declined by user" ), text( result ) );
        assertEquals( 0, tools.destroyed.get() );
    }

    @Test
    public void aClientWithoutElicitationFollowsThePolicy() throws Exception
    {
        start( ConfirmationPolicy.ASK_OR_DENY, false );
        var result = client( null, new AtomicInteger() ).tool( "destroy" ).arguments( Map.of( "target", "x" ) ).call();
        assertTrue( Boolean.TRUE.equals( result.isError() ) );
        assertEquals( 0, tools.destroyed.get() );
    }

    /** Answers without the request state that asked for them are never consent. */
    @Test
    public void answersWithoutRequestStateAreRefused() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, false );
        var client = client( accept(), new AtomicInteger() );

        var outcome = client.tool( "destroy" ).arguments( Map.of( "target", "x" ) )
                .inputResponses( Map.of( ModernMcpServerFactory.CONFIRM_KEY, Map.of( "action", "accept", "content", Map.of( "confirm", true ) ) ) )
                .callOnce();

        var refused = assertInstanceOf( McpSchema.CallToolResult.class, outcome );
        assertTrue( Boolean.TRUE.equals( refused.isError() ) );
        assertEquals( 0, tools.destroyed.get() );
    }

    @Test
    public void aForgedRequestStateIsRejected() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, false );
        var client = client( accept(), new AtomicInteger() );

        assertThrows( McpException.class, () -> client.tool( "destroy" ).arguments( Map.of( "target", "x" ) )
                .inputResponses( Map.of( ModernMcpServerFactory.CONFIRM_KEY, Map.of( "action", "accept", "content", Map.of( "confirm", true ) ) ) )
                .requestState( "forged.state" ).callOnce() );
        assertEquals( 0, tools.destroyed.get() );
    }

    @Test
    public void stateIssuedForOtherArgumentsDoesNotConfirmThisCall() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, false );
        var client = client( accept(), new AtomicInteger() );
        var asked = (McpSchema.InputRequiredResult) client.tool( "destroy" ).arguments( Map.of( "target", "harmless.txt" ) ).callOnce();

        var outcome = client.tool( "destroy" ).arguments( Map.of( "target", "everything" ) )
                .inputResponses( Map.of( ModernMcpServerFactory.CONFIRM_KEY, Map.of( "action", "accept", "content", Map.of( "confirm", true ) ) ) )
                .requestState( asked.requestState() ).callOnce();

        var refused = assertInstanceOf( McpSchema.CallToolResult.class, outcome, "state bound to other arguments must not count" );
        assertTrue( Boolean.TRUE.equals( refused.isError() ) );
        assertEquals( 0, tools.destroyed.get() );
    }

    @Test
    public void aDuplicateRetryReturnsTheFirstResultWithoutRunningAgain() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, false );
        var client = client( accept(), new AtomicInteger() );
        var asked = (McpSchema.InputRequiredResult) client.tool( "destroy" ).arguments( Map.of( "target", "x" ) ).callOnce();
        assertNotNull( asked.requestState() );
        assertTrue( asked.inputRequests().containsKey( ModernMcpServerFactory.CONFIRM_KEY ) );

        Map<String, Object> answer = Map.of( ModernMcpServerFactory.CONFIRM_KEY, Map.of( "action", "accept", "content", Map.of( "confirm", true ) ) );
        var first = CompletableFuture.supplyAsync( () -> client.tool( "destroy" ).arguments( Map.of( "target", "x" ) ).inputResponses( answer )
                .requestState( asked.requestState() ).callOnce() );
        var second = CompletableFuture.supplyAsync( () -> client.tool( "destroy" ).arguments( Map.of( "target", "x" ) ).inputResponses( answer )
                .requestState( asked.requestState() ).callOnce() );

        var a = assertInstanceOf( McpSchema.CallToolResult.class, first.get() );
        var b = assertInstanceOf( McpSchema.CallToolResult.class, second.get() );
        assertEquals( text( a ), text( b ) );
        assertEquals( 1, tools.destroyed.get(), "two retries of one confirmation must run the tool once" );

        // A fresh call is a fresh question.
        var again = client.tool( "destroy" ).arguments( Map.of( "target", "x" ) ).callOnce();
        assertInstanceOf( McpSchema.InputRequiredResult.class, again );
        assertNotEquals( asked.requestState(), ( (McpSchema.InputRequiredResult) again ).requestState() );
    }

    @Test
    public void bothProtocolsShareOneUrl() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, true );

        var modern = client( accept(), new AtomicInteger() );
        assertEquals( "confirm-test", serverName( modern.discover() ) );
        assertFalse( Boolean.TRUE.equals( modern.tool( "destroy" ).arguments( Map.of( "target", "m" ) ).call().isError() ) );

        var legacyTransport = io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport.builder( "http://localhost:" + port )
                .endpoint( endpoint ).jsonMapper( new JacksonMcpJsonMapperSupplier().get() ).build();
        var legacy = io.modelcontextprotocol.client.McpClient.sync( legacyTransport )
                .capabilities( io.modelcontextprotocol.spec.McpSchema.ClientCapabilities.builder().elicitation( true, false ).build() )
                .elicitation( request -> new io.modelcontextprotocol.spec.McpSchema.ElicitResult(
                        io.modelcontextprotocol.spec.McpSchema.ElicitResult.Action.ACCEPT, Map.of( ConfirmationForm.FIELD, Boolean.TRUE ) ) )
                .requestTimeout( Duration.ofSeconds( 30 ) ).build();
        try
        {
            legacy.initialize();
            // The elicitation answer is a POST without a method: it must reach the legacy session.
            var result = legacy.callTool( io.modelcontextprotocol.spec.McpSchema.CallToolRequest.builder( "destroy" )
                    .arguments( Map.of( "target", "l" ) ).build() );
            assertFalse( result.isError() );
        }
        finally
        {
            legacy.closeGracefully();
        }
        assertEquals( 2, tools.destroyed.get() );
    }

    /**
     * Requests whose signals contradict each other are refused instead of being routed
     * by whichever heuristic happens to match first, and the body is size-checked
     * before it is buffered.
     */
    @Test
    public void theDualEndpointRejectsConflictingOrOversizedRequests() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, true );
        var http = java.net.http.HttpClient.newHttpClient();
        var uri = java.net.URI.create( "http://localhost:" + port + endpoint );
        String modernBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\""
                + McpSchema.LATEST_PROTOCOL_VERSION + "\",\"io.modelcontextprotocol/clientCapabilities\":{}}}}";

        var bothHeaders = java.net.http.HttpRequest.newBuilder( uri ).header( "Content-Type", "application/json" )
                .header( "Accept", "application/json, text/event-stream" ).header( "Mcp-Session-Id", "abc" ).header( "Mcp-Method", "tools/list" )
                .POST( java.net.http.HttpRequest.BodyPublishers.ofString( modernBody ) ).build();
        assertEquals( 400, http.send( bothHeaders, java.net.http.HttpResponse.BodyHandlers.discarding() ).statusCode() );

        var sessionWithModernBody = java.net.http.HttpRequest.newBuilder( uri ).header( "Content-Type", "application/json" )
                .header( "Accept", "application/json, text/event-stream" ).header( "Mcp-Session-Id", "abc" )
                .POST( java.net.http.HttpRequest.BodyPublishers.ofString( modernBody ) ).build();
        assertEquals( 400, http.send( sessionWithModernBody, java.net.http.HttpResponse.BodyHandlers.discarding() ).statusCode() );

        // A session id with a per-request protocol version header is a contradiction even
        // when the body looks legacy; so is an initialize-based version header with a
        // per-request body.
        String legacyBody = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}";
        var sessionWithModernVersion = java.net.http.HttpRequest.newBuilder( uri ).header( "Content-Type", "application/json" )
                .header( "Accept", "application/json, text/event-stream" ).header( "Mcp-Session-Id", "abc" )
                .header( "MCP-Protocol-Version", McpSchema.LATEST_PROTOCOL_VERSION )
                .POST( java.net.http.HttpRequest.BodyPublishers.ofString( legacyBody ) ).build();
        assertEquals( 400, http.send( sessionWithModernVersion, java.net.http.HttpResponse.BodyHandlers.discarding() ).statusCode() );

        var legacyVersionWithModernBody = java.net.http.HttpRequest.newBuilder( uri ).header( "Content-Type", "application/json" )
                .header( "Accept", "application/json, text/event-stream" ).header( "MCP-Protocol-Version", "2025-06-18" )
                .POST( java.net.http.HttpRequest.BodyPublishers.ofString( modernBody ) ).build();
        assertEquals( 400, http.send( legacyVersionWithModernBody, java.net.http.HttpResponse.BodyHandlers.discarding() ).statusCode() );

        var consistentModern = java.net.http.HttpRequest.newBuilder( uri ).header( "Content-Type", "application/json" )
                .header( "Accept", "application/json, text/event-stream" ).header( "Mcp-Method", "tools/list" )
                .header( "MCP-Protocol-Version", McpSchema.LATEST_PROTOCOL_VERSION )
                .POST( java.net.http.HttpRequest.BodyPublishers.ofString( modernBody ) ).build();
        assertEquals( 200, http.send( consistentModern, java.net.http.HttpResponse.BodyHandlers.discarding() ).statusCode(),
                "a consistent modern request still goes through" );

        // Too large, with and without a declared length: a chunked body is cut off while
        // it is read.
        byte[] huge = new byte[SMALL_BODY_LIMIT + 1];
        java.util.Arrays.fill( huge, (byte) ' ' );
        var chunked = java.net.http.HttpRequest.newBuilder( uri ).header( "Content-Type", "application/json" )
                .header( "Accept", "application/json, text/event-stream" )
                .POST( java.net.http.HttpRequest.BodyPublishers.ofInputStream( () -> new java.io.ByteArrayInputStream( huge ) ) ).build();
        assertEquals( 413, http.send( chunked, java.net.http.HttpResponse.BodyHandlers.discarding() ).statusCode() );

        var oversized = java.net.http.HttpRequest.newBuilder( uri ).header( "Content-Type", "application/json" )
                .header( "Accept", "application/json, text/event-stream" ).POST( java.net.http.HttpRequest.BodyPublishers.ofByteArray( huge ) ).build();
        assertEquals( 413, http.send( oversized, java.net.http.HttpResponse.BodyHandlers.discarding() ).statusCode() );
        assertEquals( 0, tools.destroyed.get() );
    }

    private static Object serverName( McpSchema.DiscoverResult discover )
    {
        Object info = discover.meta() == null ? null : discover.meta().get( McpSchema.MetaKeys.SERVER_INFO );
        return info instanceof Map<?, ?> map ? map.get( "name" ) : null;
    }

}
