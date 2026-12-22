package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.Status;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRestarter;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;
import com.github.gradusnikov.eclipse.assistai.tools.EclipseVariableUtilities;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * The MCP servers of the chat, and its connections to them.
 * <p>
 * The connections are replaced as a whole when the settings change. Callers never hold one:
 * they name a server, and the connection stays open until their call has returned, even if it
 * was replaced meanwhile. A server that is still starting is waited for - except on the UI
 * thread, where it counts as missing.
 */
@Creatable
@Singleton
public class InMemoryMcpClientRetistry
{
    /** Longer than the SDK takes to give up on a server that does not start (20 s). */
    private static final int                                   START_TIMEOUT_SECONDS = 60;

    private static final int                                   PING_TIMEOUT_SECONDS  = 1;

    /** How long the shutdown of the workbench may wait for external servers to end. */
    private static final int                                   CLOSE_TIMEOUT_SECONDS = 3;

    private final ILog                                         logger;

    private final InMemoryClientServerFactory                  factory;

    private final McpServerRepository                          repository;

    private final McpServerRestarter                           restarter;

    private final IPropertyChangeListener                      settingsListener;

    private final Object                                       restartLock           = new Object();

    /** The connections by server name. Not completed while they are being put together. */
    private volatile CompletableFuture<Map<String, Connection>> current              = new CompletableFuture<>();

    /** Everything not closed yet, including replaced connections with a call still running. */
    private final Set<Connection>                              open                  = ConcurrentHashMap.newKeySet();

    private volatile Runnable                                  statusListener;

    private IPreferenceStore                                   preferences;

    /** Guarded by this. */
    private boolean                                            disposed;

    @Inject
    public InMemoryMcpClientRetistry( ILog logger, InMemoryClientServerFactory factory, McpServerRepository repository )
    {
        this( logger, factory, repository, McpServerRestarter.DELAY_MILLIS );
    }

    InMemoryMcpClientRetistry( ILog logger, InMemoryClientServerFactory factory, McpServerRepository repository, long restartDelayMillis )
    {
        this.logger = Objects.requireNonNull( logger );
        this.factory = Objects.requireNonNull( factory );
        this.repository = Objects.requireNonNull( repository );
        this.restarter = new McpServerRestarter( "Starting the MCP servers of the chat", this::restart, restartDelayMillis, logger );
        this.settingsListener = event -> {
            if ( McpPreferenceConstants.ASSISTAI_DEFINED_MCP_SERVERS.equals( event.getProperty() ) )
            {
                restarter.restart();
            }
        };
    }

    /**
     * Starts the servers in the background, and restarts them whenever their settings
     * change - whichever page changed them.
     */
    @PostConstruct
    public void start()
    {
        try
        {
            preferences = repository.getPreferenceStore();
            preferences.addPropertyChangeListener( settingsListener );
            restarter.restartNow();
        }
        catch ( RuntimeException e )
        {
            // The injector drops an object whose start failed, and nothing would clean up after it.
            dispose();
            throw e;
        }
    }

    /** Closes everything, also what is still in use. The workbench calls it when it shuts down. */
    @PreDestroy
    public void dispose()
    {
        if ( preferences != null )
        {
            preferences.removePropertyChangeListener( settingsListener );
        }
        restarter.dispose();
        statusListener = null;
        synchronized ( this )
        {
            disposed = true;
            // Releases those who wait for a start, and tells a running restart that it came too late.
            current.complete( Map.of() );
            current = CompletableFuture.completedFuture( Map.of() );
        }
        try
        {
            CompletableFuture.allOf( open.stream()
                    .map( connection -> CompletableFuture.runAsync( connection::close, Thread::startVirtualThread ) )
                    .toArray( CompletableFuture[]::new ) ).get( CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS );
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
        }
        catch ( ExecutionException | TimeoutException e )
        {
            logger.warn( "Not all MCP servers of the chat closed in time: " + e );
        }
    }

    /**
     * @param listener runs whenever the {@link #status} of a server may have changed, on a
     *            background thread; null for none
     */
    public void setStatusListener( Runnable listener )
    {
        statusListener = listener;
    }

    private void statusChanged()
    {
        Runnable listener = statusListener;
        if ( listener != null )
        {
            listener.run();
        }
    }

    /**
     * Replaces the connections with new ones for the current settings. Returns when they
     * are known, they may still be starting then. Not for the UI thread.
     */
    public void restart()
    {
        synchronized ( restartLock )
        {
            Map<String, Connection> previous = Map.of();
            CompletableFuture<Map<String, Connection>> next;
            synchronized ( this )
            {
                if ( disposed )
                {
                    return;
                }
                if ( current.isDone() )
                {
                    previous = current.join();
                    current = new CompletableFuture<>();
                }
                next = current;
            }
            Map<String, Connection> connections = new LinkedHashMap<>();
            try
            {
                // First, as far as they are idle: an external server may not tolerate a second instance.
                previous.values().forEach( Connection::retire );
                for ( McpServerDescriptor server : listEnabledServers() )
                {
                    if ( connections.containsKey( server.name() ) )
                    {
                        logger.warn( "The MCP server '" + server.name() + "' is not started: another server has the same name." );
                    }
                    else
                    {
                        connections.put( server.name(), connect( server ) );
                    }
                }
            }
            finally
            {
                if ( next.complete( Collections.unmodifiableMap( connections ) ) )
                {
                    connections.values().forEach( Connection::start );
                }
                else
                {
                    connections.values().forEach( Connection::close );
                }
            }
        }
        statusChanged();
    }

    /**
     * The servers that are turned on, as the preference pages show them. The built-in ones
     * come first, see {@link #enabledServers}.
     */
    private List<McpServerDescriptor> listEnabledServers()
    {
        return Stream.concat( repository.listConfiguredBuiltInServers().stream(), repository.listExternalServers().stream() )
                .filter( McpServerDescriptor::enabled ).toList();
    }

    /**
     * The servers that are turned on by name. A name belongs to the first server that has
     * it, or their tools could not be told apart: a later version of the plug-in may add a
     * built-in server whose name an external one already has, and that must not take its place.
     */
    private Map<String, McpServerDescriptor> enabledServers()
    {
        Map<String, McpServerDescriptor> servers = new LinkedHashMap<>();
        listEnabledServers().forEach( server -> servers.putIfAbsent( server.name(), server ) );
        return servers;
    }

    private Connection connect( McpServerDescriptor server )
    {
        try
        {
            if ( server.builtIn() )
            {
                var pair = factory.creteInMemorySyncClientServerPair( makeImplementation( server.name() ), server.excludedTools() );
                return new Connection( server, pair.client(), pair.server() );
            }
            return new Connection( server, createExternalClient( server ), null );
        }
        catch ( RuntimeException | LinkageError e )
        {
            logger.error( "Failed to create the MCP server '" + server.name() + "': " + e.getMessage(), e );
            return new Connection( server, null, null );
        }
    }

    /**
     * On the UI thread, where the views have their objects made as well. The injector does
     * not lock: two threads that make a singleton at the same time get one each, and the
     * chat and its tools would then not share the resource cache, for example.
     */
    private Object makeImplementation( String name )
    {
        Object[] implementation = new Object[1];
        PlatformUI.getWorkbench().getDisplay().syncExec( () -> implementation[0] = repository.makeImplementation( name ) );
        return implementation[0];
    }

    McpSyncClient createExternalClient( McpServerDescriptor server )
    {
        // Replace variables in the command string
        String resolvedCommand = EclipseVariableUtilities.resolveEclipseVariables( server.command() );
        var commandParts = parseCommand( resolvedCommand );
        if ( commandParts.isEmpty() )
        {
            throw new IllegalArgumentException( "it has no command" );
        }
        String executable = commandParts.get( 0 );
        String[] args = commandParts.subList( 1, commandParts.size() ).toArray( new String[0] );

        // Also resolve variables in environment variables
        Map<String, String> resolvedEnvVars = server.environmentVariables().stream()
                .collect( Collectors.toMap( McpServerDescriptor.EnvironmentVariable::name,
                        variable -> EclipseVariableUtilities.resolveEclipseVariables( variable.value() ) ) );

        ServerParameters stdioParameters = ServerParameters.builder( executable ).args( args ).env( resolvedEnvVars ).build();
        McpClientTransport transport = new StdioClientTransport( stdioParameters, new JacksonMcpJsonMapperSupplier().get() );
        return McpClient.sync( transport ).jsonSchemaValidator( McpServerFactory.createStrictJsonSchemaValidator() ).build();
    }

    /**
     * Parses a command string into a list of command parts.
     *
     * @param command
     *            The command string to parse.
     * @return A list of command parts.
     */
    private static List<String> parseCommand( String command )
    {
        List<String> commandParts = new ArrayList<>();
        Matcher matcher = Pattern.compile( "([^\"]\\S*|\".+?\")\\s*" ).matcher( command );
        while ( matcher.find() )
        {
            commandParts.add( matcher.group( 1 ).replace( "\"", "" ) );
        }
        return commandParts;
    }

    /**
     * @return the tools of every server that is turned on, by server name. A server that did
     *         not start or does not answer is left out
     */
    public Map<String, List<Tool>> listTools()
    {
        Map<String, List<Tool>> tools = new LinkedHashMap<>();
        enabledServers().forEach( ( name, server ) -> {
            try
            {
                use( name, server.uid(), client -> client.listTools().tools() ).ifPresent( listed -> tools.put( name, listed ) );
            }
            catch ( RuntimeException e )
            {
                logger.error( "The MCP server '" + name + "' did not list its tools: " + e.getMessage(), e );
            }
        } );
        return tools;
    }

    /**
     * Calls a tool and waits for its result.
     *
     * @return the result, or empty if there is no such server
     */
    public Optional<CallToolResult> callTool( String serverName, CallToolRequest request )
    {
        return use( serverName, null, client -> client.callTool( request ) );
    }

    /**
     * @param uid the server that has to have this name, or null for any
     */
    private <T> Optional<T> use( String serverName, String uid, Function<McpSyncClient, T> action )
    {
        while ( true )
        {
            CompletableFuture<Map<String, Connection>> connections = current;
            Connection connection = await( connections ).map( map -> map.get( serverName ) ).orElse( null );
            if ( connection == null || uid != null && !uid.equals( connection.server.uid() ) )
            {
                return Optional.empty();
            }
            if ( await( connection.started ).orElse( false ) && connection.acquire() )
            {
                try
                {
                    return Optional.ofNullable( action.apply( connection.client ) );
                }
                finally
                {
                    connection.release();
                }
            }
            if ( connections == current )
            {
                return Optional.empty();
            }
            // Replaced while we waited for it: use the new one.
        }
    }

    private static <T> Optional<T> await( CompletableFuture<T> future )
    {
        if ( !future.isDone() && Display.getCurrent() != null )
        {
            return Optional.empty();
        }
        try
        {
            return Optional.of( future.get( START_TIMEOUT_SECONDS, TimeUnit.SECONDS ) );
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
        catch ( ExecutionException | TimeoutException e )
        {
            return Optional.empty();
        }
    }

    /**
     * Finds out how a server is doing. Asks the server and waits a moment for its answer, so
     * this is not for the UI thread.
     */
    public Status status( McpServerDescriptor server )
    {
        if ( !server.enabled() )
        {
            return Status.NOT_CONNECTED;
        }
        McpServerDescriptor owner = enabledServers().get( server.name() );
        if ( owner != null && !owner.uid().equals( server.uid() ) )
        {
            return Status.NAME_CONFLICT;
        }
        Connection connection = current.getNow( Map.of() ).get( server.name() );
        if ( connection == null || !connection.server.equals( server ) || !connection.started.isDone() )
        {
            // Its settings have just changed, and the restart is still to come.
            return Status.STARTING;
        }
        if ( !connection.started.join() )
        {
            return Status.FAILED;
        }
        if ( !connection.acquire() )
        {
            return Status.STARTING;
        }
        CompletableFuture<Object> ping = CompletableFuture.supplyAsync( connection.client::ping, Thread::startVirtualThread );
        ping.whenComplete( ( answer, error ) -> connection.release() );
        try
        {
            ping.get( PING_TIMEOUT_SECONDS, TimeUnit.SECONDS );
            return Status.RUNNING;
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
            return Status.FAILED;
        }
        catch ( ExecutionException | TimeoutException e )
        {
            logger.error( "MCP server '" + server.name() + "' does not answer: " + e );
            return Status.FAILED;
        }
    }

    /** A client and, for a built-in server, the server it talks to. Closed when it was replaced and nobody uses it any more. */
    private final class Connection
    {
        private final McpServerDescriptor        server;
        /** Null if it could not be created. */
        private final McpSyncClient              client;
        private final McpSyncServer              builtInServer;
        /** Whether the client can be used; not completed while it is starting. */
        private final CompletableFuture<Boolean> started = new CompletableFuture<>();
        /** Its own start counts as well. */
        private int                              users   = 1;
        private boolean                          retired;

        Connection( McpServerDescriptor server, McpSyncClient client, McpSyncServer builtInServer )
        {
            this.server = server;
            this.client = client;
            this.builtInServer = builtInServer;
            open.add( this );
        }

        void start()
        {
            Thread.ofVirtual().name( "Starting MCP server " + server.name() ).start( () -> {
                boolean initialized = client != null && initialize();
                if ( !initialized )
                {
                    retire();
                }
                started.complete( initialized );
                release();
                statusChanged();
            } );
        }

        private boolean initialize()
        {
            try
            {
                client.initialize();
                logger.info( "Initialized MCP client: " + server.name() );
                return true;
            }
            catch ( RuntimeException | LinkageError e )
            {
                logger.error( "Failed to initialize MCP client: " + server.name(), e );
                return false;
            }
        }

        /** @return false if it was replaced. Otherwise {@link #release} has to follow */
        synchronized boolean acquire()
        {
            if ( retired )
            {
                return false;
            }
            users++;
            return true;
        }

        void release()
        {
            boolean unused;
            synchronized ( this )
            {
                users--;
                unused = retired && users == 0;
            }
            if ( unused )
            {
                // The caller has its result and need not wait for a process to end.
                Thread.startVirtualThread( this::close );
            }
        }

        /** Lets nobody use it any more, and closes it now if nobody does. */
        void retire()
        {
            boolean unused;
            synchronized ( this )
            {
                unused = !retired && users == 0;
                retired = true;
            }
            if ( unused )
            {
                close();
            }
        }

        /**
         * Closes it even if it is in use. Closing twice is harmless, and needed for one that
         * was closed while it was starting: its process may have come up after that.
         */
        void close()
        {
            synchronized ( this )
            {
                retired = true;
            }
            try
            {
                if ( client != null )
                {
                    client.closeGracefully();
                }
                if ( builtInServer != null )
                {
                    builtInServer.closeGracefully();
                }
            }
            catch ( RuntimeException e )
            {
                logger.error( "Failed to close the MCP server '" + server.name() + "': " + e.getMessage(), e );
            }
            finally
            {
                open.remove( this );
            }
        }
    }
}
