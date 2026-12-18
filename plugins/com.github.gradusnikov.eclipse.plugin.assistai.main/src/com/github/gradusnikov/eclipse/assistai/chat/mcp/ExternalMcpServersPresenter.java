package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.EnvironmentVariable;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.McpServerDescriptorWithStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.Status;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Presenter for the MCP servers the user added for the chat.
 * <p>
 * It only stores the settings. {@link InMemoryMcpClientRetistry} notices the change and
 * restarts the servers, and the page is then shown their new status.
 */
@Creatable
@Singleton
public class ExternalMcpServersPresenter
{
    private static final int                PING_TIMEOUT_SECONDS = 1;

    private final InMemoryMcpClientRetistry clients;
    private final McpServerRepository       repository;
    private final ILog                      logger;

    private ExternalMcpServersPage          view;

    @Inject
    public ExternalMcpServersPresenter( InMemoryMcpClientRetistry clients, McpServerRepository repository, ILog logger )
    {
        this.clients = Objects.requireNonNull( clients );
        this.repository = Objects.requireNonNull( repository );
        this.logger = Objects.requireNonNull( logger );
    }

    public void registerView( ExternalMcpServersPage page )
    {
        view = page;
        clients.setRestartListener( this::showServers );
        showServers();
    }

    private void showServers()
    {
        view.showServers( repository.listExternalServers().stream().map( server -> new McpServerDescriptorWithStatus( server, statusOf( server ) ) ).toList() );
    }

    private Status statusOf( McpServerDescriptor server )
    {
        var client = clients.listClients().get( server.name() );
        if ( !server.enabled() || client == null )
        {
            return Status.NOT_CONNECTED;
        }
        try
        {
            CompletableFuture.supplyAsync( client::ping ).get( PING_TIMEOUT_SECONDS, TimeUnit.SECONDS );
            return Status.RUNNING;
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
            return Status.FAILED;
        }
        catch ( Exception e )
        {
            logger.error( "MCP server '" + server.name() + "' does not answer: " + e );
            return Status.FAILED;
        }
    }

    public void setServerEnabled( McpServerDescriptor server, boolean enabled )
    {
        repository.save( new McpServerDescriptor( server.uid(), server.name(), server.command(), server.environmentVariables(), enabled, false,
                server.excludedTools() ) );
        showServers();
    }

    public void removeServer( McpServerDescriptor server )
    {
        repository.remove( server.uid() );
        showServers();
    }

    /**
     * @param edited the server whose details were edited, or null to add a new one
     * @return false if the server was not saved, and the user told why
     */
    public boolean saveServer( McpServerDescriptor edited, String name, String command, List<EnvironmentVariable> environment )
    {
        String uid = edited == null ? UUID.randomUUID().toString() : edited.uid();
        // The built-in servers count as well: the chat finds a server by its name.
        boolean nameTaken = repository.listConfiguredBuiltInServers().stream().anyMatch( server -> server.name().equals( name ) )
                || repository.listExternalServers().stream().anyMatch( server -> server.name().equals( name ) && !server.uid().equals( uid ) );
        if ( nameTaken )
        {
            view.showError( "Server name must be unique" );
            return false;
        }
        repository.save( new McpServerDescriptor( uid, name, command, environment, edited == null || edited.enabled(), false,
                edited == null ? List.of() : edited.excludedTools() ) );
        showServers();
        return true;
    }
}
