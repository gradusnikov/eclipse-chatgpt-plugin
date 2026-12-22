package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerPreferencesProvider;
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
    private final BooleanSupplier     httpEnabled;
    private final Predicate<String>   isServing;

    private volatile McpServerPreferencePage view;

    @Inject
    public McpServerPreferencePresenter( HttpMcpServerRegistry httpServers, HttpMcpServerPreferencesProvider httpPreferences,
            McpServerRepository repository )
    {
        this( httpServers::restartLater, repository, httpPreferences::isEnabled, httpServers::isServing );
        httpServers.addStatusListener( this::showHttpStatus );
    }

    /**
     * @param isServing whether external agents can reach the server with the given name
     */
    McpServerPreferencePresenter( Runnable restartServers, McpServerRepository repository, BooleanSupplier httpEnabled,
            Predicate<String> isServing )
    {
        this.restartServers = Objects.requireNonNull( restartServers );
        this.repository = Objects.requireNonNull( repository );
        this.httpEnabled = Objects.requireNonNull( httpEnabled );
        this.isServing = Objects.requireNonNull( isServing );
    }

    public void registerView( McpServerPreferencePage page )
    {
        view = page;
        view.showServers( repository.listConfiguredBuiltInServers() );
    }

    /** The page was closed. Does nothing if another one has been opened since. */
    public void unregisterView( McpServerPreferencePage page )
    {
        if ( view == page )
        {
            view = null;
        }
    }

    /** The HTTP servers were started or stopped. Runs on any thread. */
    void showHttpStatus()
    {
        McpServerPreferencePage page = view;
        if ( page != null )
        {
            page.refreshHttpStatus();
        }
    }

    /** @return whether external agents can use the server now, which the settings alone do not say */
    String httpStatus( String uid )
    {
        McpServerDescriptor server = find( uid ).orElse( null );
        if ( server != null && isServing.test( server.name() ) )
        {
            return "Running";
        }
        if ( !httpEnabled.getAsBoolean() )
        {
            return "HTTP server disabled";
        }
        return server != null && server.enabled() ? "Not running" : "Off";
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
