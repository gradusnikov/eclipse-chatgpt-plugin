package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.EnvironmentVariable;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.Status;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Presenter for the MCP servers the user added for the chat.
 * <p>
 * It only stores the settings. {@link InMemoryMcpClientRetistry} notices the change and
 * restarts the servers, and the page is then shown their new status. Finding that out
 * means waiting for the servers, so it is done by a job. The job never overlaps itself, so
 * an older status cannot replace a newer one.
 */
@Creatable
@Singleton
public class ExternalMcpServersPresenter
{
    private final InMemoryMcpClientRetistry clients;
    private final McpServerRepository       repository;
    private final Job                       statusJob;

    private volatile ExternalMcpServersPage view;

    @Inject
    public ExternalMcpServersPresenter( InMemoryMcpClientRetistry clients, McpServerRepository repository )
    {
        this.clients = Objects.requireNonNull( clients );
        this.repository = Objects.requireNonNull( repository );
        this.statusJob = Job.create( "Checking the MCP servers of the chat", monitor -> {
            showStatus();
            return org.eclipse.core.runtime.Status.OK_STATUS;
        } );
        statusJob.setSystem( true );
    }

    public void registerView( ExternalMcpServersPage page )
    {
        view = page;
        clients.setStatusListener( statusJob::schedule );
        showServers();
    }

    /** The page was closed. Does nothing if another one has been opened since. */
    public void unregisterView( ExternalMcpServersPage page )
    {
        if ( view == page )
        {
            view = null;
            clients.setStatusListener( null );
            statusJob.cancel();
        }
    }

    private void showServers()
    {
        view.showServers( repository.listExternalServers() );
        statusJob.schedule();
    }

    private void showStatus()
    {
        ExternalMcpServersPage page = view;
        Map<McpServerDescriptor, Status> status = new HashMap<>();
        for ( McpServerDescriptor server : repository.listExternalServers() )
        {
            if ( page == null || page != view )
            {
                return;
            }
            status.put( server, clients.status( server ) );
        }
        if ( page != null )
        {
            page.showStatus( status );
        }
    }

    private Optional<McpServerDescriptor> find( String uid )
    {
        return repository.listExternalServers().stream().filter( server -> server.uid().equals( uid ) ).findAny();
    }

    public void setServerEnabled( String uid, boolean enabled )
    {
        find( uid ).ifPresent( server -> repository.save( new McpServerDescriptor( server.uid(), server.name(), server.command(),
                server.environmentVariables(), enabled, false, server.excludedTools() ) ) );
        showServers();
    }

    public void removeServer( McpServerDescriptor server )
    {
        repository.remove( server.uid() );
        showServers();
    }

    /**
     * @param uid the server whose details were edited, or null to add a new one. Whether it
     *            is turned on is not one of the details, and stays as it is stored
     * @return false if the server was not saved, and the user told why
     */
    public boolean saveServer( String uid, String name, String command, List<EnvironmentVariable> environment )
    {
        // The built-in servers count as well: the chat finds a server by its name.
        boolean nameTaken = repository.listConfiguredBuiltInServers().stream().anyMatch( server -> server.name().equals( name ) )
                || repository.listExternalServers().stream().anyMatch( server -> server.name().equals( name ) && !server.uid().equals( uid ) );
        if ( nameTaken )
        {
            view.showError( "Server name must be unique" );
            return false;
        }
        Optional<McpServerDescriptor> stored = find( uid );
        repository.save( new McpServerDescriptor( uid == null ? UUID.randomUUID().toString() : uid, name, command, environment,
                stored.map( McpServerDescriptor::enabled ).orElse( true ), false,
                stored.map( McpServerDescriptor::excludedTools ).orElse( List.of() ) ) );
        showServers();
        return true;
    }
}
