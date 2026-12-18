
package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;

import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptor;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptorRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.DialogElicitationHandler;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.json.schema.jackson2.JacksonJsonSchemaValidatorSupplier;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Factory for creating Model Context Protocol (MCP) client-server pairs that communicate
 * through an in-memory transport mechanism. This class facilitates the integration of
 * AI assistants with Eclipse IDE tools by providing a communication bridge between them.
 * <p>
 * The factory extracts tool definitions from annotated methods, configures the MCP server
 * with these tools, and creates a client that can communicate with the server.
 */
@Creatable
@Singleton
public class InMemoryClientServerFactory
{
    private final McpServerFactory mcpServerFactory;
    private final InMemoryTransport inMemoryTransport;
    /**
     * Record representing a synchronized MCP client-server pair that communicate
     * through an in-memory transport.
     */
    public record InMemorySyncClientServer( McpSyncClient client, McpSyncServer server ) {};
    
    @Inject
    public InMemoryClientServerFactory( McpServerFactory serverFactory, InMemoryTransport inMemoryTransport, ModelApiDescriptorRepository models )
    {
        // The chat's servers answer the way its model is configured, the HTTP ones have a
        // setting of their own.
        this( serverFactory.withResponseFormat( () -> {
            ModelApiDescriptor model = models.getChatModelInUse();
            return model == null ? null : model.toolResponseFormat();
        } ), inMemoryTransport );
    }

    InMemoryClientServerFactory( McpServerFactory serverFactory, InMemoryTransport inMemoryTransport )
    {
        Objects.requireNonNull( serverFactory );
        Objects.requireNonNull( inMemoryTransport );
        this.mcpServerFactory = serverFactory;
        this.inMemoryTransport = inMemoryTransport;
    }
    
    /**
     * Creates a synchronized MCP client-server pair that communicate through an
     * in-memory transport. The server implementation must be annotated with
     * {@link com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer}.
     * 
     * @param serverImplementation An object whose class is annotated with {@link com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer}
     *                            and contains methods annotated with {@link com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool}
     * @return A record containing the synchronized client and server
     * @throws IllegalArgumentException If the serverImplementation is not annotated with {@link com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer}
     */
    public InMemorySyncClientServer creteInMemorySyncClientServerPair( Object serverImplementation )
    {
        return creteInMemorySyncClientServerPair( serverImplementation, java.util.Collections.emptyList() );
    }

    public InMemorySyncClientServer creteInMemorySyncClientServerPair( Object serverImplementation, java.util.Collection<String> excludedTools )
    {
        var handler = new DialogElicitationHandler( mcpServerFactory.getConfirmationGate()::timeout );
        return creteInMemorySyncClientServerPair( serverImplementation, excludedTools, handler );
    }

    /**
     * Creates a client-server pair whose client answers confirmations with the given
     * handler instead of a dialog.
     *
     * @param serverImplementation the annotated server object
     * @param excludedTools        tools not to register
     * @param elicitationHandler   answers the server's form elicitations
     * @return the client and server
     */
    InMemorySyncClientServer creteInMemorySyncClientServerPair( Object serverImplementation, java.util.Collection<String> excludedTools,
            Function<McpSchema.ElicitFormRequest, McpSchema.ElicitResult> elicitationHandler )
    {
        var transports =  inMemoryTransport.createEntangledTransportPair();

        var server = mcpServerFactory.createSyncServer(serverImplementation, transports.getServerTransport(), excludedTools );
        
        McpSyncClient client = buildClient( server.getServerInfo(), transports.getClientTransport(), elicitationHandler );
        
        return new InMemorySyncClientServer( client, server );
        
    }

    /**
     * Builds an MCP client that communicates through the provided transport.
     * 
     * @param info Information about the client implementation
     * @param clientTransport The client side of the transport pair
     * @param elicitationHandler Answers the server's form elicitations
     * @return A synchronized MCP client
     */
    private McpSyncClient buildClient( McpSchema.Implementation info, McpClientTransport clientTransport,
            Function<McpSchema.ElicitFormRequest, McpSchema.ElicitResult> elicitationHandler )
    {
        McpSyncClient client = McpClient.sync( clientTransport )
                .clientInfo( info )
                // The chat can ask the user, so tools declaring a confirmation are
                // confirmed with a dialog rather than run unasked or refused.
                .capabilities( McpSchema.ClientCapabilities.builder().elicitation( true, false ).build() )
                .elicitation( elicitationHandler )
                // A tools/call may now wait on a person; the 20 s SDK default would
                // abandon the call while the confirmation dialog is still open.
                .requestTimeout( clientRequestTimeout() )
                .jsonSchemaValidator( new JacksonJsonSchemaValidatorSupplier().get() )
                .build();
        return client;
    }

    /**
     * How long the chat waits for one request: above the longest confirmation timeout the
     * gate honours plus the longest inline wait of a long-running tool (60 s by default),
     * after which such a tool hands back an operation id instead of its result.
     * <p>
     * Deliberately independent of the current timeout preference: the client is built
     * once, and the confirmation itself - dialog and server alike - enforces the timeout
     * in force when it is asked. A client deadline derived from the preference at build
     * time would cut confirmations short after the preference is raised.
     */
    static Duration clientRequestTimeout()
    {
        return ConfirmationGate.maxTimeout().plus( Duration.ofMinutes( 5 ) );
    }
}
