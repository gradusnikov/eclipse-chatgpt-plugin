package com.github.gradusnikov.eclipse.assistai.mcp.modern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.mcp.skills.SkillRepository;
import com.github.gradusnikov.eclipse.assistai.models.ToolResponseFormat;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.modern.JsonRpc;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.McpTransportResponse;

/**
 * The skills extension on the 2026-07-28 server, driven through the server's request
 * manager exactly as the HTTP transport drives it.
 */
public class ModernSkillsPDETest
{
    /** Shares its name with the server whose skills it publishes. */
    @McpServer( name = "eclipse-coder" )
    public static class CoderNamedTools
    {
        @Tool( name = "noop", description = "Does nothing." )
        public String noop()
        {
            return "";
        }
    }

    private final AtomicLong ids = new AtomicLong();

    private io.modelcontextprotocol.modern.server.McpServer server( String prefix )
    {
        var gate = new ConfirmationGate( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 5 ), 2 );
        var legacy = new McpServerFactory( ILog.of( ModernSkillsPDETest.class ), new OperationRegistry(), ToolResponseFormat.PLAIN, gate );
        return new ModernMcpServerFactory( legacy ).createServer( new CoderNamedTools(), List.of(), prefix );
    }

    private JsonRpc.JSONRPCResponse call( io.modelcontextprotocol.modern.server.McpServer server, String method, Map<String, Object> params )
    {
        Map<String, Object> withMeta = new LinkedHashMap<>( params );
        withMeta.put( "_meta", Map.of( McpSchema.MetaKeys.PROTOCOL_VERSION, McpSchema.LATEST_PROTOCOL_VERSION, McpSchema.MetaKeys.CLIENT_CAPABILITIES,
                Map.of() ) );
        var request = new JsonRpc.JSONRPCRequest( "2.0", method, ids.incrementAndGet(), withMeta );
        McpTransportResponse response = server.handle( McpTransportContext.EMPTY, request ).block( Duration.ofSeconds( 10 ) );
        if ( response instanceof McpTransportResponse.Result result )
        {
            return result.response();
        }
        return assertInstanceOf( McpTransportResponse.Error.class, response ).response();
    }

    @SuppressWarnings( "unchecked" )
    private static Map<String, Object> result( JsonRpc.JSONRPCResponse response )
    {
        assertEquals( null, response.error(), () -> String.valueOf( response.error() ) );
        return (Map<String, Object>) response.result();
    }

    @Test
    @SuppressWarnings( "unchecked" )
    public void discoverDeclaresTheExtensionAndResources()
    {
        var capabilities = (Map<String, Object>) result( call( server( "" ), "server/discover", Map.of() ) ).get( "capabilities" );
        assertNotNull( capabilities.get( "resources" ) );
        assertTrue( ( (Map<String, Object>) capabilities.get( "extensions" ) ).containsKey( SkillsFeature.EXTENSION_ID ) );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    public void listGetAndReadAgreeOnEveryByte()
    {
        var server = server( "" );
        var listed = result( call( server, SkillsFeature.METHOD_LIST, Map.of() ) );
        assertEquals( "complete", listed.get( "resultType" ) );
        assertNotNull( listed.get( "ttlMs" ) );
        assertNotNull( listed.get( "cacheScope" ) );
        var skills = (List<Map<String, Object>>) listed.get( "skills" );
        assertEquals( 1, skills.size() );
        var skill = skills.get( 0 );
        assertEquals( "skill://eclipse-edit/SKILL.md", skill.get( "uri" ) );
        assertEquals( "eclipse-edit", ( (Map<String, Object>) skill.get( "frontmatter" ) ).get( "name" ) );

        var got = (Map<String, Object>) result( call( server, SkillsFeature.METHOD_GET, Map.of( "uri", skill.get( "uri" ) ) ) ).get( "skill" );
        assertEquals( skill, got );

        for ( var resource : (List<Map<String, Object>>) got.get( "resources" ) )
        {
            var read = result( call( server, "resources/read", Map.of( "uri", resource.get( "uri" ) ) ) );
            var contents = (List<Map<String, Object>>) read.get( "contents" );
            byte[] bytes = ( (String) contents.get( 0 ).get( "text" ) ).getBytes( StandardCharsets.UTF_8 );
            assertEquals( resource.get( "digest" ), SkillRepository.digest( bytes ) );
            assertEquals( ( (Number) resource.get( "size" ) ).longValue(), bytes.length );
            assertEquals( "text/markdown", contents.get( 0 ).get( "mimeType" ) );
        }

        var resources = (List<Map<String, Object>>) result( call( server, "resources/list", Map.of() ) ).get( "resources" );
        assertTrue( resources.stream().anyMatch( r -> "skill://eclipse-edit/SKILL.md".equals( r.get( "uri" ) ) ) );
    }

    @Test
    public void unknownSkillsAndFilesAreInvalidParams()
    {
        var server = server( "" );
        assertEquals( -32602, call( server, SkillsFeature.METHOD_GET, Map.of( "uri", "skill://nope/SKILL.md" ) ).error().code() );
        assertEquals( -32602, call( server, SkillsFeature.METHOD_GET, Map.of() ).error().code() );
        assertEquals( -32602, call( server, "resources/read", Map.of( "uri", "skill://nope/SKILL.md" ) ).error().code() );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    public void thePrefixReachesTheServedSkill()
    {
        var server = server( "tor_" );
        var read = result( call( server, "resources/read", Map.of( "uri", "skill://eclipse-edit/SKILL.md" ) ) );
        String text = (String) ( (List<Map<String, Object>>) read.get( "contents" ) ).get( 0 ).get( "text" );
        assertTrue( text.contains( "tor_" ) );
    }
}
