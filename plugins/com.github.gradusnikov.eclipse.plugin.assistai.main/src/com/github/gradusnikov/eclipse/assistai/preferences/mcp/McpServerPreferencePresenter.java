package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerRegistry;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Presenter for the built-in MCP servers: which are used, and with which tools.
 */
@Creatable
@Singleton
public class McpServerPreferencePresenter
{
    private final McpServerRepository repository;
    private final Runnable            restartServers;

    private McpServerPreferencePage   view;

    @Inject
    public McpServerPreferencePresenter( HttpMcpServerRegistry httpServers, McpServerRepository repository )
    {
        this( httpServers::restartLater, repository );
    }

    McpServerPreferencePresenter( Runnable restartServers, McpServerRepository repository )
    {
        this.restartServers = Objects.requireNonNull( restartServers );
        this.repository = Objects.requireNonNull( repository );
    }

    public void registerView( McpServerPreferencePage page )
    {
        view = page;
        view.showServers( repository.listConfiguredBuiltInServers() );
    }

    public void selectServer( String uid )
    {
        find( uid ).ifPresent( server -> view.showTools( repository.listToolsForServer( server.name() ), server.excludedTools() ) );
    }

    public void setServerEnabled( String uid, boolean enabled )
    {
        find( uid ).ifPresent( server -> save( server, enabled, server.excludedTools() ) );
    }

    public void setToolEnabled( String uid, String toolName, boolean enabled )
    {
        find( uid ).ifPresent( server -> {
            List<String> excludedTools = new ArrayList<>( server.excludedTools() );
            excludedTools.remove( toolName );
            if ( !enabled )
            {
                excludedTools.add( toolName );
            }
            save( server, server.enabled(), excludedTools );
        } );
    }

    public void onPerformDefaults()
    {
        repository.resetBuiltInServers();
        restartServers.run();
        view.showServers( repository.listConfiguredBuiltInServers() );
        view.showTools( List.of(), List.of() );
    }

    private Optional<McpServerDescriptor> find( String uid )
    {
        return repository.listConfiguredBuiltInServers().stream().filter( server -> server.uid().equals( uid ) ).findAny();
    }

    private void save( McpServerDescriptor server, boolean enabled, List<String> excludedTools )
    {
        repository.save( new McpServerDescriptor( server.uid(), server.name(), server.command(), server.environmentVariables(), enabled,
                server.builtIn(), excludedTools ) );
        restartServers.run();
    }
}
