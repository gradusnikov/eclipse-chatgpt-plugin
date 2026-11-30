package com.github.gradusnikov.eclipse.assistai.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmTestTools;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationForm;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.local.InMemoryTransport;
import com.github.gradusnikov.eclipse.assistai.mcp.modern.ModernMcpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.models.ToolResponseFormat;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.schema.jackson2.JacksonJsonSchemaValidatorSupplier;
import io.modelcontextprotocol.modern.JsonRpc;
import io.modelcontextprotocol.modern.server.McpTransportResponse;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;

/**
 * With a configured tool prefix, every tool is advertised as {@code <prefix><name>} but
 * must still be dispatched by its own name - normal tools, tools asking for a
 * confirmation, and the shared operation tools alike, on both protocols.
 */
@Timeout( 60 )
public class PrefixedToolDispatchPDETest
{
    private static final String PREFIX = "tor_";

    private McpSyncClient client;
    private McpSyncServer server;

    @AfterEach
    public void tearDown()
    {
        if ( client != null )
        {
            client.closeGracefully();
        }
        if ( server != null )
        {
            server.closeGracefully();
        }
    }

    private static McpServerFactory factory()
    {
        var gate = new ConfirmationGate( ConfirmationPolicy.ASK_OR_DENY, Duration.ofSeconds( 30 ), 4 );
        return new McpServerFactory( ILog.of( PrefixedToolDispatchPDETest.class ), new OperationRegistry(), ToolResponseFormat.PLAIN, gate );
    }

    private static String text( McpSchema.CallToolResult result )
    {
        return ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
    }

    @Test
    public void legacyCallsUnderAPrefixReachTheirTools()
    {
        var tools = new ConfirmTestTools();
        var transports = new InMemoryTransport( ILog.of( InMemoryTransport.class ) ).createEntangledTransportPair();
        server = factory().createSyncServer( tools, transports.getServerTransport(), List.of(), PREFIX );
        client = McpClient.sync( transports.getClientTransport() )
                .capabilities( McpSchema.ClientCapabilities.builder().elicitation( true, false ).build() )
                .elicitation( request -> new McpSchema.ElicitResult( McpSchema.ElicitResult.Action.ACCEPT, Map.of( ConfirmationForm.FIELD, Boolean.TRUE ) ) )
                .requestTimeout( Duration.ofSeconds( 30 ) )
                .jsonSchemaValidator( new JacksonJsonSchemaValidatorSupplier().get() )
                .build();
        client.initialize();

        var names = client.listTools().tools().stream().map( McpSchema.Tool::name ).toList();
        assertTrue( names.containsAll( List.of( "tor_harmless", "tor_destroy", "tor_slowDestroy", "tor_listOperations" ) ), names.toString() );

        var harmless = client.callTool( McpSchema.CallToolRequest.builder( "tor_harmless" ).arguments( Map.of() ).build() );
        assertFalse( harmless.isError(), () -> text( harmless ) );
        assertEquals( 1, tools.harmless.get() );

        var destroy = client.callTool( McpSchema.CallToolRequest.builder( "tor_destroy" ).arguments( Map.of( "target", "x" ) ).build() );
        assertFalse( destroy.isError(), () -> text( destroy ) );
        assertEquals( 1, tools.destroyed.get() );

        var slow = client.callTool( McpSchema.CallToolRequest.builder( "tor_slowDestroy" ).arguments( Map.of( "target", "y" ) ).build() );
        assertFalse( slow.isError(), () -> text( slow ) );
        assertEquals( 1, tools.slowDestroyed.get() );

        var operations = client.callTool( McpSchema.CallToolRequest.builder( "tor_listOperations" ).arguments( Map.of() ).build() );
        assertFalse( operations.isError(), () -> text( operations ) );
        assertTrue( text( operations ).contains( "slowDestroy" ), text( operations ) );
    }

    @SuppressWarnings( "unchecked" )
    private static Map<String, Object> modernCall( io.modelcontextprotocol.modern.server.McpServer modern, String tool, Map<String, Object> arguments,
            Map<String, Object> inputResponses, String requestState )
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
        params.put( "_meta", Map.of( io.modelcontextprotocol.modern.McpSchema.MetaKeys.PROTOCOL_VERSION,
                io.modelcontextprotocol.modern.McpSchema.LATEST_PROTOCOL_VERSION,
                io.modelcontextprotocol.modern.McpSchema.MetaKeys.CLIENT_CAPABILITIES, Map.of( "elicitation", Map.of( "form", Map.of() ) ) ) );
        var response = modern.handle( McpTransportContext.EMPTY, new JsonRpc.JSONRPCRequest( "2.0", "tools/call", tool + System.nanoTime(), params ) )
                .block( Duration.ofSeconds( 20 ) );
        var rpc = ( (McpTransportResponse.Result) response ).response();
        return (Map<String, Object>) rpc.result();
    }

    @SuppressWarnings( "unchecked" )
    private static String modernText( Map<String, Object> result )
    {
        return (String) ( (List<Map<String, Object>>) result.get( "content" ) ).get( 0 ).get( "text" );
    }

    @Test
    public void modernCallsUnderAPrefixReachTheirTools()
    {
        var tools = new ConfirmTestTools();
        var modern = new ModernMcpServerFactory( factory() ).createServer( tools, List.of(), PREFIX );

        var harmless = modernCall( modern, "tor_harmless", Map.of(), null, null );
        assertFalse( Boolean.TRUE.equals( harmless.get( "isError" ) ), harmless::toString );
        assertEquals( 1, tools.harmless.get() );

        // A confirmed tool: asked, then run on the accepted retry.
        var asked = modernCall( modern, "tor_destroy", Map.of( "target", "x" ), null, null );
        assertEquals( "input_required", asked.get( "resultType" ), asked::toString );
        var destroyed = modernCall( modern, "tor_destroy", Map.of( "target", "x" ),
                Map.of( ModernMcpServerFactory.CONFIRM_KEY, Map.of( "action", "accept", "content", Map.of( "confirm", true ) ) ),
                (String) asked.get( "requestState" ) );
        assertFalse( Boolean.TRUE.equals( destroyed.get( "isError" ) ), destroyed::toString );
        assertEquals( "destroyed x", modernText( destroyed ) );
        assertEquals( 1, tools.destroyed.get() );

        // A long-execution tool, also confirmed; its gate is open so it finishes inline.
        var askedSlow = modernCall( modern, "tor_slowDestroy", Map.of( "target", "y" ), null, null );
        var slow = modernCall( modern, "tor_slowDestroy", Map.of( "target", "y" ),
                Map.of( ModernMcpServerFactory.CONFIRM_KEY, Map.of( "action", "accept", "content", Map.of( "confirm", true ) ) ),
                (String) askedSlow.get( "requestState" ) );
        assertEquals( "slowly destroyed y", modernText( slow ), slow::toString );
        assertEquals( 1, tools.slowDestroyed.get() );

        // The shared operation tools.
        var operations = modernCall( modern, "tor_listOperations", Map.of(), null, null );
        assertFalse( Boolean.TRUE.equals( operations.get( "isError" ) ), operations::toString );
        assertTrue( modernText( operations ).contains( "slowDestroy" ), modernText( operations ) );
    }
}
