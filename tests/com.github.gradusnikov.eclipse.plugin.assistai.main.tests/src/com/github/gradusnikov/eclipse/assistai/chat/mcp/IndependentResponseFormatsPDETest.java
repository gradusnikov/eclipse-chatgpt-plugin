package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerBuiltins;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerPreferences;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerPreferencesProvider;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerRegistry;
import com.github.gradusnikov.eclipse.assistai.mcp.modern.ModernMcpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptor;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptorRepository;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;

/**
 * What a structured result looks like to an external agent and to the chat, each with a
 * format of its own, through the real servers of both.
 */
@Timeout( 120 )
public class IndependentResponseFormatsPDETest
{
    public record Answer( int value )
    {
    }

    @McpServer( name = "formats" )
    public static class Tools
    {
        @Tool( name = "answer", description = "Answers.", outputType = Answer.class )
        public Answer answer()
        {
            return new Answer( 42 );
        }
    }

    /** What arrives of a structured result. */
    private record Shape( boolean text, boolean structured, boolean schema )
    {
    }

    private static final Map<ToolResponseFormat, Shape> SHAPES = Map.of(
            ToolResponseFormat.PLAIN, new Shape( true, true, false ),
            ToolResponseFormat.JSON, new Shape( false, true, false ),
            ToolResponseFormat.BOTH, new Shape( true, true, true ) );

    private final ILog                                log        = ILog.of( getClass() );
    private final AtomicReference<ToolResponseFormat> httpFormat = new AtomicReference<>();
    private final AtomicReference<ToolResponseFormat> chatFormat = new AtomicReference<>();
    private final McpServerFactory                    servers    = new McpServerFactory( log, new OperationRegistry() ).withResponseFormat( httpFormat::get );
    private final HttpMcpServerRegistry               http       = httpServers();

    private final InMemoryClientServerFactory         chat       = new InMemoryClientServerFactory( servers, new InMemoryTransport( log ),
            new ModelApiDescriptorRepository( log )
            {
                @Override
                public ModelApiDescriptor getChatModelInUse()
                {
                    return new ModelApiDescriptor( "m", "openai", "", "", 10, 30, "m", 7, false, true, chatFormat.get() );
                }
            } );

    private HttpMcpServerRegistry httpServers()
    {
        var preferences = new HttpMcpServerPreferencesProvider()
        {
            @Override
            public HttpMcpServerPreferences get()
            {
                return new HttpMcpServerPreferences( 0, "localhost", "", "" );
            }

            @Override
            public boolean isEnabled()
            {
                return true;
            }
        };
        var repository = new McpServerRepository( new McpServerBuiltins(), log )
        {
            @Override
            public List<McpServerDescriptor> listBuiltInServers()
            {
                return List.of( new McpServerDescriptor( "f", "formats", "", List.of(), true, true, List.of() ) );
            }

            @Override
            public List<McpServerDescriptor> listStoredServers()
            {
                return List.of();
            }

            @Override
            public Object makeImplementation( String name )
            {
                return new Tools();
            }
        };
        return new HttpMcpServerRegistry( preferences, repository, servers, new ModernMcpServerFactory( servers ), log );
    }

    @AfterEach
    public void close()
    {
        http.handleShutdown();
    }

    private static Shape shape( McpSyncClient client )
    {
        try
        {
            client.initialize();
            var tool = client.listTools().tools().stream().filter( listed -> listed.name().equals( "answer" ) ).findFirst().orElseThrow();
            var result = client.callTool( CallToolRequest.builder( "answer" ).arguments( Map.of() ).build() );
            if ( result.structuredContent() != null )
            {
                assertEquals( Map.of( "value", 42 ), result.structuredContent() );
            }
            return new Shape( !result.content().isEmpty(), result.structuredContent() != null, tool.outputSchema() != null && !tool.outputSchema().isEmpty() );
        }
        finally
        {
            client.closeGracefully();
        }
    }

    private Shape seenByAnAgent()
    {
        http.restart();
        assertTrue( http.isServing( "formats" ) );
        var transport = HttpClientStreamableHttpTransport.builder( "http://localhost:" + http.getLocalPort() ).endpoint( "/mcp/formats" )
                .jsonMapper( new JacksonMcpJsonMapperSupplier().get() ).build();
        return shape( McpClient.sync( transport ).jsonSchemaValidator( McpServerFactory.createStrictJsonSchemaValidator() ).build() );
    }

    private Shape seenByTheChat()
    {
        var pair = chat.creteInMemorySyncClientServerPair( new Tools() );
        try
        {
            return shape( pair.client() );
        }
        finally
        {
            pair.server().closeGracefully();
        }
    }

    @Test
    public void eachSideHasItsOwnFormat()
    {
        for ( ToolResponseFormat agents : ToolResponseFormat.values() )
        {
            for ( ToolResponseFormat model : ToolResponseFormat.values() )
            {
                httpFormat.set( agents );
                chatFormat.set( model );
                String formats = "HTTP " + agents + ", chat " + model;
                assertEquals( SHAPES.get( agents ), seenByAnAgent(), formats );
                assertEquals( SHAPES.get( model ), seenByTheChat(), formats );
            }
        }
    }
}
