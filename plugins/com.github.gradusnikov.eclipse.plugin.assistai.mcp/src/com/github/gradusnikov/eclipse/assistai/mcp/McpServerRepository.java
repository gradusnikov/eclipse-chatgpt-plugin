package com.github.gradusnikov.eclipse.assistai.mcp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jface.preference.IPreferenceStore;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Creatable
@Singleton
public class McpServerRepository
{
    private final ILog logger;
    private final McpServerBuiltins mcpBuiltins;
    

    @Inject
    public McpServerRepository(McpServerBuiltins mcpServerBuiltins,  ILog logger)
    {
        Objects.requireNonNull( mcpServerBuiltins );
        Objects.requireNonNull( logger );
        this.mcpBuiltins = mcpServerBuiltins;
        this.logger = logger;
    }
    
    public IPreferenceStore getPreferenceStore()
    {
        return  Activator.getDefault().getPreferenceStore();
    }
    
    /**
     * Retrieves all defined MCP servers from preferences.
     *
     * @return A list of MCP server descriptors.
     */
    public List<McpServerDescriptor> listStoredServers()
    {
        String serversJson = getPreferenceStore().getString( McpPreferenceConstants.ASSISTAI_DEFINED_MCP_SERVERS );
        return McpServerDescriptorUtilities.fromJson( serversJson );
    }

    public List<McpServerDescriptor> listBuiltInServers()
    {
        return mcpBuiltins.listBuiltInImplementations();
    }

    /**
     * @return the built-in servers with the user's settings. A server that was added to the
     *         plug-in after the settings were stored is included with its defaults
     */
    public List<McpServerDescriptor> listConfiguredBuiltInServers()
    {
        List<McpServerDescriptor> stored = listStoredServers();
        return listBuiltInServers().stream()
                .map( builtIn -> stored.stream().filter( server -> server.uid().equals( builtIn.uid() ) ).findAny().orElse( builtIn ) )
                .toList();
    }

    /** @return the servers the user added, which only the chat uses */
    public List<McpServerDescriptor> listExternalServers()
    {
        return listStoredServers().stream().filter( server -> !server.builtIn() ).toList();
    }

    /** Stores a server, in place of the one with the same uid if there is one. */
    public void save( McpServerDescriptor server )
    {
        List<McpServerDescriptor> servers = new ArrayList<>( listStoredServers() );
        int index = IntStream.range( 0, servers.size() ).filter( i -> servers.get( i ).uid().equals( server.uid() ) ).findFirst().orElse( -1 );
        if ( index < 0 )
        {
            servers.add( server );
        }
        else
        {
            servers.set( index, server );
        }
        save( servers );
    }

    public void remove( String uid )
    {
        save( listStoredServers().stream().filter( server -> !server.uid().equals( uid ) ).toList() );
    }

    /** Gives the built-in servers their default settings. The servers the user added stay. */
    public void resetBuiltInServers()
    {
        save( Stream.concat( listBuiltInServers().stream(), listExternalServers().stream() ).toList() );
    }

    public Class<?> findImplementation( String name )
    {
        return mcpBuiltins.findImplementation( name );
    }
    
    public Object makeImplementation( String name )
    {
        var clazz = findImplementation( name );
        var implementation =  Activator.getDefault().make( clazz );
        Objects.requireNonNull( implementation, "No actual object of class " + clazz + " found!" );
        return implementation;
        
    }
    
    /**
     * Save the list of servers
     * 
     * @param servers
     *            the servers to save
     */
    public void save( List<McpServerDescriptor> servers )
    {
        String json = McpServerDescriptorUtilities.toJson( servers );
        getPreferenceStore().setValue( McpPreferenceConstants.ASSISTAI_DEFINED_MCP_SERVERS, json );
        logger.info( "MCP Servers Updated" );
    }

    public List<String> listToolsForServer( String serverName )
    {
        try
        {
            Class<?> clazz = findImplementation( serverName );
            List<Tool> tools = toolsOf( clazz );
            // A server with long running tools also gets the ones that follow an operation.
            Stream<Tool> operationTools = tools.stream().anyMatch( Tool::longExecution )
                    ? toolsOf( McpServerFactory.OperationTools.class ).stream()
                    : Stream.empty();
            return Stream.concat( tools.stream(), operationTools )
                    .map( Tool::name )
                    .sorted()
                    .collect( Collectors.toList() );
        }
        catch ( IllegalArgumentException e )
        {
            return Collections.emptyList();
        }
    }

    private static List<Tool> toolsOf( Class<?> clazz )
    {
        return Stream.of( clazz.getDeclaredMethods() )
                .map( method -> method.getAnnotation( Tool.class ) )
                .filter( Objects::nonNull )
                .toList();
    }
}
