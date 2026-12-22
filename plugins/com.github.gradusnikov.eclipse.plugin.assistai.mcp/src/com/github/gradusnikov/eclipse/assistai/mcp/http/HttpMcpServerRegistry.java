package com.github.gradusnikov.eclipse.assistai.mcp.http;


import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.startup.Tomcat;

import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRestarter;
import com.github.gradusnikov.eclipse.assistai.mcp.modern.ModernMcpServerFactory;

import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.servlet.Servlet;

@Creatable
@Singleton
public class HttpMcpServerRegistry
{
    
    private static String MCP_ENDPOINT = "/mcp";

    /**
     * Where each server is also served by the 2026-07-28 protocol alone. The main
     * endpoint speaks both protocols; this one lets a modern client reach a server
     * without the routing in between, e.g. to rule the routing out when diagnosing.
     */
    private static String MODERN_ONLY_ENDPOINT = "/mcp2";
    
    /**
     * How long a session may be idle before it is dropped.
     * <p>
     * The SDK's default is 30 minutes, which is a lunch break: a client that only POSTs
     * looks idle, and one that does not start a new session after the 404 it then gets
     * stays broken until it is restarted. A day still clears out the sessions of clients
     * that went away without closing theirs.
     */
    private static final Duration SESSION_SWEEP_INTERVAL = Duration.ofHours( 24 );

    /** How long the shutdown of the workbench waits for a restart that is under way. */
    private static final int SHUTDOWN_TIMEOUT_SECONDS = 3;

    private final HttpMcpServerPreferencesProvider httpServerPreferncesProvider;
    private final McpServerRepository mcpServerRepository;
    private final McpServerFactory mcpServerFactory;
    private final ModernMcpServerFactory modernMcpServerFactory;
    private final ILog logger;
    private final List<io.modelcontextprotocol.modern.server.McpServer> modernServers;
    
    private final List<McpSyncServer> servers;
    /** The names of the servers that can be reached. */
    private volatile List<String> endpoints = List.of();

    private final McpServerRestarter restarter;

    private final List<Runnable> statusListeners = new CopyOnWriteArrayList<>();

    /** Held while the servers are started or stopped. */
    private final ReentrantLock lifecycle = new ReentrantLock();
    private volatile boolean disposed;

    private volatile Tomcat tomcat;

    private JacksonMcpJsonMapperSupplier jsonMapperSupplier;

    
    @Inject
    public HttpMcpServerRegistry( HttpMcpServerPreferencesProvider serverPreferncesProvider,
                                  McpServerRepository mcpServerRepository, 
                                  McpServerFactory mcpServerFactory,
                                  ModernMcpServerFactory modernMcpServerFactory,
                                  ILog logger )
    {
        Objects.requireNonNull( serverPreferncesProvider );
        Objects.requireNonNull( mcpServerRepository );
        Objects.requireNonNull( mcpServerFactory );
        Objects.requireNonNull( modernMcpServerFactory );
        Objects.requireNonNull( logger );
        this.httpServerPreferncesProvider = serverPreferncesProvider;
        this.mcpServerFactory = mcpServerFactory;
        this.modernMcpServerFactory = modernMcpServerFactory;
        this.modernServers = new ArrayList<>();
        this.mcpServerRepository = mcpServerRepository;
        this.logger = logger;
        
        this.servers = new ArrayList<>();
        this.jsonMapperSupplier = new JacksonMcpJsonMapperSupplier();
        this.restarter = new McpServerRestarter( "Restarting the MCP HTTP servers", this::restart, McpServerRestarter.DELAY_MILLIS, logger );

    }
    
    /**
     * Stops the servers for good. The workbench calls it when it shuts down.
     */
    @PreDestroy
    public void handleShutdown()
    {
        disposed = true;
        restarter.dispose();
        statusListeners.clear();
        try
        {
            // A restart that takes longer notices that it came too late, and stops the servers itself.
            if ( lifecycle.tryLock( SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS ) )
            {
                try
                {
                    stop();
                }
                finally
                {
                    lifecycle.unlock();
                }
            }
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
        }
    }

    @PostConstruct
    public void init()
    {
        logger.info( "Initializing MCP Http Server." );
        restart();
    }
    
    /** @return the names of the servers that were added */
    private List<String> initializeBuiltInServers(Context context, List<McpServerDescriptor> stored, List<McpServerDescriptor> builtin )
    {
        List<String> names = new ArrayList<>();
        String toolPrefix = httpServerPreferncesProvider.get().toolPrefix();
        for ( McpServerDescriptor builtInServerDescriptor : builtin )
        {
            McpServerDescriptor updated = stored.stream()
                                                .filter( other -> builtInServerDescriptor.uid().equals( other.uid() ) )
                                                .findAny()
                                                .orElse( builtInServerDescriptor );
    
            if ( updated.enabled() )
            {
                var implementation = mcpServerRepository.makeImplementation( updated.name() );
                var transportProvider = createStreamableHttpTransportProvider( updated.name() );
                var server = mcpServerFactory.createSyncServer( implementation, transportProvider, updated.excludedTools(), toolPrefix );
                servers.add( server );

                // The same tools over the 2026-07-28 protocol. The modern server is
                // stateless, so one instance serves both of its mounts.
                var modernServer = modernMcpServerFactory.createServer( implementation, updated.excludedTools(), toolPrefix );
                modernServers.add( modernServer );
                var modernTransport = HttpServletMcpTransport.builder( modernServer )
                        .jsonMapper( jsonMapperSupplier.get() )
                        .endpoint( MCP_ENDPOINT + "/" + updated.name() )
                        .build();
                addServlet( context, updated.name(), new DualProtocolServlet( transportProvider, modernTransport, jsonMapperSupplier.get() ) );

                var modernOnlyEndpoint = MODERN_ONLY_ENDPOINT + "/" + updated.name();
                var modernOnly = HttpServletMcpTransport.builder( modernServer )
                        .jsonMapper( jsonMapperSupplier.get() )
                        .endpoint( modernOnlyEndpoint )
                        .build();
                mountServlet( context, "mcpModernServlet_" + updated.name(), modernOnlyEndpoint, modernOnly );
                names.add( updated.name() );
            }
        }
        return List.copyOf( names );
    }
    
    private void addServlet(Context context, String serverName, Servlet servlet)
    {
        // Add transport servlet to the shared context
        mountServlet( context, "mcpServlet_" + serverName, MCP_ENDPOINT + "/" + serverName, servlet );
    }

    private void mountServlet( Context context, String wrapperName, String endpoint, Servlet servlet )
    {
        var wrapper = context.createWrapper();
        wrapper.setName( wrapperName ); // Unique name per servlet
        wrapper.setServlet( servlet );
        wrapper.setLoadOnStartup( 1 );
        wrapper.setAsyncSupported( true );
        context.addChild( wrapper );
        context.addServletMappingDecoded( endpoint + "/*", wrapperName );
    }

    private HttpServletStreamableServerTransportProvider createStreamableHttpTransportProvider( String name )
    {
        var transportProvider = HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper(jsonMapperSupplier.get())
                .sessionSweepInterval( SESSION_SWEEP_INTERVAL )
                .mcpEndpoint(MCP_ENDPOINT + "/" + name )
                .build();
        return transportProvider;
    }
    
    public List<String> listEndpoints()
    {
        var config = httpServerPreferncesProvider.get();
        String baseUrl = "http://" + config.hostname() + ":" + config.port();
        
        return endpoints.stream()
                .map(name -> baseUrl + MCP_ENDPOINT + "/"  + name)
                .toList();
    }

    
    private Tomcat createTomcatServer()
    {
        // Disable Tomcat's URL stream handler factory to avoid conflicts with OSGi
        System.setProperty("tomcat.util.buf.StringCache.byte.enabled", "true");
        org.apache.catalina.webresources.TomcatURLStreamHandlerFactory.disable();
        var tomcat = new Tomcat();
        tomcat.setPort(httpServerPreferncesProvider.get().port());
        tomcat.setHostname(httpServerPreferncesProvider.get().hostname());
        
        String baseDir = System.getProperty("java.io.tmpdir");
        tomcat.setBaseDir(baseDir);

        var connector = tomcat.getConnector();
        connector.setAsyncTimeout(3000);

        return tomcat;
    }

    /**
     * @return the port the server actually listens on - the configured one, or the one
     *         the system assigned when port 0 is configured - or -1 when not running
     */
    public int getLocalPort()
    {
        Tomcat running = tomcat;
        return isRunning( running ) ? running.getConnector().getLocalPort() : -1;
    }

    public boolean isRunning()
    {
        return isRunning( tomcat );
    }

    private static boolean isRunning( Tomcat tomcat )
    {
        // The connector as well: that is what listens on the port.
        return tomcat != null && LifecycleState.STARTED.equals( tomcat.getServer().getState() )
                && LifecycleState.STARTED.equals( tomcat.getConnector().getState() );
    }

    /** @return whether external agents can reach the server with this name */
    public boolean isServing( String serverName )
    {
        return isRunning() && endpoints.contains( serverName );
    }

    /**
     * @param listener runs after the servers were started or stopped, on the thread that did
     *            it, for as long as the registry exists
     */
    public void addStatusListener( Runnable listener )
    {
        statusListeners.add( listener );
    }

    /** Restarts in the background, once for several changes made shortly after each other. */
    public void restartLater()
    {
        restarter.restart();
    }

    public void restart()
    {
        lifecycle.lock();
        try
        {
            stop();
            if ( !disposed && httpServerPreferncesProvider.isEnabled() )
            {
                start();
            }
            if ( disposed )
            {
                stop();
            }
        }
        finally
        {
            lifecycle.unlock();
        }
        statusListeners.forEach( Runnable::run );
    }

    private void stop()
    {
        endpoints = List.of();
        servers.forEach( server -> close( server::closeGracefully ) );
        servers.clear();
        modernServers.forEach( server -> close( server::closeGracefully ) );
        modernServers.clear();

        Tomcat running = tomcat;
        tomcat = null;
        if ( running != null )
        {
            try
            {
                logger.info( "Stopping MCP Http Server." );
                running.stop();
                running.destroy();
            }
            catch ( LifecycleException e )
            {
                logger.error( "Error stopping Tomcat server: " + e.getMessage(), e );
            }
        }
    }

    private void close( Runnable server )
    {
        try
        {
            server.run();
        }
        catch ( RuntimeException e )
        {
            logger.error( "Error closing an MCP server: " + e.getMessage(), e );
        }
    }

    private void start()
    {
        // Full rebuild
        try
        {
            tomcat = createTomcatServer();
            String baseDir = System.getProperty( "java.io.tmpdir" );
            Context context = tomcat.addContext( "", baseDir );

            var builtin = mcpServerRepository.listBuiltInServers();
            var stored = mcpServerRepository.listStoredServers();
            List<String> names = initializeBuiltInServers( context, stored, builtin );

            context.getPipeline().addValve( new JsonUtf8EncodingValve() );

            String token = httpServerPreferncesProvider.get().token();
            if ( token != null && !token.isBlank() )
            {
                context.getPipeline().addValve( new BearerTokenAuthenticationValve( token ) );

                logger.info( "MCP Http Server: Bearer token authentication enabled." );
            }
            else
            {
                logger.warn( "MCP Http Server: No authentication token configured - server is unprotected!" );
            }

            logger.info( "Starting MCP Http Server." );
            tomcat.start();
            if ( !isRunning() )
            {
                // Tomcat only logs that a connector failed, such as when the port is taken, and returns normally.
                throw new LifecycleException( "Cannot listen on port " + httpServerPreferncesProvider.get().port() );
            }
            endpoints = names;
            logger.info( "MCP Http Server state: " + tomcat.getServer().getState() + " @" + tomcat.getServer().getAddress() + ":" + tomcat.getServer().getPort() );
            logger.info( "MCP Http Server endpoints:\n " + listEndpoints().stream().collect( Collectors.joining( "\n" ) ) );
        }
        catch ( LifecycleException | RuntimeException e )
        {
            logger.error( "Error starting MCP Http Server: " + e.getMessage(), e );
            stop();
        }
    }
    
    
}
