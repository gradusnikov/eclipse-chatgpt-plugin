package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.core.di.InjectionException;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.PreferenceStore;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.ui.PlatformUI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerBuiltins;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.Status;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import jakarta.inject.Inject;

/** The chat's MCP servers over settings kept in memory: which ones run, and how they are replaced. */
@Timeout( 120 )
public class InMemoryMcpClientRetistryPDETest
{
    private static final McpServerDescriptor ONE      = server( "1", "one", true, true );
    private static final McpServerDescriptor TWO      = server( "2", "two", true, true );
    private static final McpServerDescriptor EXTERNAL = server( "x", "external", true, false );

    /** A built-in server. */
    @McpServer( name = "built-in" )
    public static class BuiltInTools
    {
        final CountDownLatch entered = new CountDownLatch( 1 );
        final CountDownLatch release = new CountDownLatch( 1 );

        @Tool( name = "builtin", description = "Answers." )
        public String builtin()
        {
            return "from the built-in server";
        }

        @Tool( name = "slow", description = "Answers when it is told to." )
        public String slow() throws InterruptedException
        {
            entered.countDown();
            return release.await( 60, TimeUnit.SECONDS ) ? "finished" : "never released";
        }
    }

    /** What an external server would offer. */
    @McpServer( name = "external" )
    public static class ExternalTools
    {
        @Tool( name = "remote", description = "Answers." )
        public String remote()
        {
            return "from the external server";
        }
    }

    private static class CountingStore extends PreferenceStore
    {
        final AtomicInteger listeners = new AtomicInteger();

        @Override
        public void addPropertyChangeListener( IPropertyChangeListener listener )
        {
            listeners.incrementAndGet();
            super.addPropertyChangeListener( listener );
        }

        @Override
        public void removePropertyChangeListener( IPropertyChangeListener listener )
        {
            listeners.decrementAndGet();
            super.removePropertyChangeListener( listener );
        }
    }

    /** Not a singleton, so that each injector context has its own. */
    public static class TestRegistry extends InMemoryMcpClientRetistry
    {
        private final InMemoryClientServerFactory factory;
        /** Held up here, an external server is one that takes long to start. */
        volatile CountDownLatch                   externalMayStart = new CountDownLatch( 0 );
        volatile boolean                          externalIsBroken;

        @Inject
        public TestRegistry( ILog logger, InMemoryClientServerFactory factory, McpServerRepository repository )
        {
            super( logger, factory, repository, 50 );
            this.factory = factory;
        }

        @Override
        McpSyncClient createExternalClient( McpServerDescriptor server )
        {
            if ( externalIsBroken )
            {
                throw new IllegalArgumentException( "no such program" );
            }
            try
            {
                externalMayStart.await( 60, TimeUnit.SECONDS );
            }
            catch ( InterruptedException e )
            {
                Thread.currentThread().interrupt();
            }
            return factory.creteInMemorySyncClientServerPair( new ExternalTools() ).client();
        }
    }

    private final ILog                        log       = ILog.of( getClass() );
    private final BuiltInTools                tools     = new BuiltInTools();
    private final InMemoryTransport           transport = new InMemoryTransport( log );
    private final InMemoryClientServerFactory factory   = new InMemoryClientServerFactory( new McpServerFactory( log, new OperationRegistry() ), transport );
    private CountingStore                     store     = new CountingStore();
    private final McpServerRepository         repository = new McpServerRepository( new McpServerBuiltins(), log )
    {
        @Override
        public IPreferenceStore getPreferenceStore()
        {
            return store;
        }

        @Override
        public List<McpServerDescriptor> listBuiltInServers()
        {
            return List.of( ONE, TWO );
        }

        @Override
        public Object makeImplementation( String name )
        {
            return tools;
        }
    };
    private final TestRegistry                registry  = new TestRegistry( log, factory, repository );

    private static McpServerDescriptor server( String uid, String name, boolean enabled, boolean builtIn )
    {
        return new McpServerDescriptor( uid, name, builtIn ? "" : "run", List.of(), enabled, builtIn, List.of() );
    }

    @AfterEach
    public void close()
    {
        tools.release.countDown();
        registry.externalMayStart.countDown();
        registry.dispose();
    }

    private static CallToolRequest call( String tool )
    {
        return CallToolRequest.builder( tool ).arguments( Map.of() ).build();
    }

    private static String text( CallToolResult result )
    {
        return ( (TextContent) result.content().get( 0 ) ).text();
    }

    private static void waitFor( String what, BooleanSupplier condition ) throws InterruptedException
    {
        Instant deadline = Instant.now().plusSeconds( 20 );
        while ( !condition.getAsBoolean() )
        {
            assertTrue( Instant.now().isBefore( deadline ), what );
            Thread.sleep( 20 );
        }
    }

    // ---- which servers run ------------------------------------------------

    @Test
    public void aBuiltInServerAddedAfterTheSettingsWereStoredIsOffered()
    {
        repository.save( List.of( ONE, EXTERNAL ) );
        registry.restart();

        assertEquals( Set.of( "one", "two", "external" ), registry.listTools().keySet(), "what the preference pages show as turned on" );
        assertEquals( "from the built-in server", text( registry.callTool( "two", call( "builtin" ) ).orElseThrow() ) );
    }

    @Test
    public void aServerThatIsTurnedOffIsNotOffered()
    {
        McpServerDescriptor off = server( "1", "one", false, true );
        repository.save( List.of( off, TWO ) );
        registry.restart();

        assertEquals( Set.of( "two" ), registry.listTools().keySet() );
        assertTrue( registry.callTool( "one", call( "builtin" ) ).isEmpty() );
        assertEquals( Status.NOT_CONNECTED, registry.status( off ) );
    }

    @Test
    public void aBuiltInServerKeepsItsNameAndTheOthersStillRun()
    {
        McpServerDescriptor sameName = server( "x", "two", true, false );
        McpServerDescriptor another = server( "y", "another", true, false );
        McpServerDescriptor duplicate = server( "z", "another", true, false );
        repository.save( List.of( sameName, another, duplicate, ONE ) );
        registry.restart();

        assertEquals( Set.of( "one", "two", "another" ), registry.listTools().keySet() );
        assertEquals( "from the built-in server", text( registry.callTool( "two", call( "builtin" ) ).orElseThrow() ) );
        assertEquals( Status.NAME_CONFLICT, registry.status( sameName ) );
        assertEquals( Status.RUNNING, registry.status( another ) );
        assertEquals( Status.NAME_CONFLICT, registry.status( duplicate ) );
        assertEquals( Status.RUNNING, registry.status( TWO ) );
    }

    @Test
    public void theNameOfABuiltInServerThatIsTurnedOffIsFree()
    {
        repository.save( List.of( ONE, server( "2", "two", false, true ), server( "x", "two", true, false ) ) );
        registry.restart();

        assertEquals( "from the external server", text( registry.callTool( "two", call( "remote" ) ).orElseThrow() ) );
    }

    @Test
    public void aServerThatDoesNotStartLeavesTheOthersAlone()
    {
        registry.externalIsBroken = true;
        repository.save( List.of( EXTERNAL ) );
        registry.restart();

        assertEquals( Set.of( "one", "two" ), registry.listTools().keySet() );
        assertTrue( registry.callTool( "external", call( "remote" ) ).isEmpty() );
        assertEquals( Status.FAILED, registry.status( EXTERNAL ) );
    }

    // ---- restarts ---------------------------------------------------------

    @Test
    public void aRunningCallSurvivesARestart() throws Exception
    {
        registry.restart();
        registry.listTools();
        int idle = transport.activeReaders();
        var running = CompletableFuture.supplyAsync( () -> registry.callTool( "one", call( "slow" ) ).orElseThrow() );
        assertTrue( tools.entered.await( 20, TimeUnit.SECONDS ) );

        registry.restart();

        assertEquals( "from the built-in server", text( registry.callTool( "one", call( "builtin" ) ).orElseThrow() ), "the new server is there" );
        assertFalse( running.isDone() );
        assertEquals( idle + 2, transport.activeReaders(), "only the server in use is still open" );

        tools.release.countDown();
        assertEquals( "finished", text( running.get( 20, TimeUnit.SECONDS ) ) );
        waitFor( "the replaced server was not closed after its last call", () -> transport.activeReaders() == idle );
    }

    @Test
    public void callersNeverSeeAnIncompleteOrClosedServer() throws Exception
    {
        registry.restart();
        AtomicBoolean done = new AtomicBoolean();
        var callers = List.of( 1, 2, 3 ).stream().map( n -> CompletableFuture.runAsync( () -> {
            while ( !done.get() )
            {
                assertEquals( Set.of( "one", "two" ), registry.listTools().keySet() );
                assertEquals( "from the built-in server", text( registry.callTool( "two", call( "builtin" ) ).orElseThrow() ) );
            }
        }, Thread::startVirtualThread ) ).toList();

        for ( int i = 0; i < 30; i++ )
        {
            registry.restart();
        }
        done.set( true );

        for ( var caller : callers )
        {
            caller.get( 30, TimeUnit.SECONDS );
        }
        waitFor( "replaced servers still hold " + transport.activeReaders() + " readers", () -> transport.activeReaders() == 4 );
    }

    @Test
    public void aClosedPairReleasesItsReaders() throws Exception
    {
        var pair = factory.creteInMemorySyncClientServerPair( tools );
        assertEquals( 1, transport.activeReaders(), "the client connects when it is first used" );
        pair.client().initialize();
        assertEquals( 2, transport.activeReaders() );

        pair.client().closeGracefully();
        pair.server().closeGracefully();
        waitFor( "idle readers are not woken", () -> transport.activeReaders() == 0 );

        var unused = factory.creteInMemorySyncClientServerPair( tools );
        unused.client().closeGracefully();
        unused.server().closeGracefully();
        waitFor( "nor are those of a pair that was never used", () -> transport.activeReaders() == 0 );
    }

    // ---- start and end ----------------------------------------------------

    @Test
    public void theFirstStartDoesNotHoldUpTheUiThread() throws Exception
    {
        registry.externalMayStart = new CountDownLatch( 1 );
        repository.save( List.of( EXTERNAL ) );
        Duration[] onUi = new Duration[1];

        PlatformUI.getWorkbench().getDisplay().syncExec( () -> {
            Instant before = Instant.now();
            registry.start();
            assertEquals( Map.of(), registry.listTools(), "nothing yet, rather than a frozen workbench" );
            onUi[0] = Duration.between( before, Instant.now() );
        } );

        assertTrue( onUi[0].toMillis() < 5_000, "blocked for " + onUi[0] );
        var tools = CompletableFuture.supplyAsync( registry::listTools );
        Thread.sleep( 200 );
        assertFalse( tools.isDone(), "other threads wait for the start" );
        registry.externalMayStart.countDown();
        assertEquals( Set.of( "one", "two", "external" ), tools.get( 30, TimeUnit.SECONDS ).keySet() );
    }

    private IEclipseContext context()
    {
        IEclipseContext context = EclipseContextFactory.create( "test" );
        context.set( ILog.class, log );
        context.set( InMemoryClientServerFactory.class, factory );
        context.set( McpServerRepository.class, repository );
        return context;
    }

    @Test
    public void theEndOfTheContextClosesEverything() throws Exception
    {
        IEclipseContext context = context();
        TestRegistry injected = ContextInjectionFactory.make( TestRegistry.class, context );
        assertEquals( Set.of( "one", "two" ), injected.listTools().keySet() );
        assertEquals( 1, store.listeners.get() );
        var running = CompletableFuture.supplyAsync( () -> injected.callTool( "one", call( "slow" ) ) );
        assertTrue( tools.entered.await( 20, TimeUnit.SECONDS ) );

        context.dispose();

        assertEquals( 0, store.listeners.get() );
        waitFor( "a server is still open", () -> transport.activeReaders() == 0 );
        repository.save( List.of( ONE ) );
        injected.restart();
        assertEquals( Map.of(), injected.listTools() );
        assertEquals( 0, transport.activeReaders(), "nothing starts after the end" );
        waitFor( "the caller is stuck", running::isDone );
    }

    @Test
    public void aFailedStartLeavesNothingBehind() throws Exception
    {
        store = new CountingStore()
        {
            @Override
            public void addPropertyChangeListener( IPropertyChangeListener listener )
            {
                super.addPropertyChangeListener( listener );
                throw new IllegalStateException( "test" );
            }
        };
        IEclipseContext context = context();

        assertThrows( InjectionException.class, () -> ContextInjectionFactory.make( TestRegistry.class, context ) );

        assertEquals( 0, store.listeners.get() );
        repository.save( List.of( ONE ) );
        Thread.sleep( 500 );
        assertEquals( 0, transport.activeReaders(), "the dropped object still follows the settings" );
        context.dispose();
    }
}
