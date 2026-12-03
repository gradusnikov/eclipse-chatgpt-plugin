package com.github.gradusnikov.eclipse.assistai.mcp.servers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.ServerSocket;

import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorResponse.Outcome;

/**
 * Drives {@link TcpIpMonitorMcpServer} against the real WST TCP/IP Monitor. Skipped when
 * the monitor plug-ins are not in the test runtime.
 */
public class TcpIpMonitorMcpServerPDETest
{
    private TcpIpMonitorMcpServer server;
    /** The local port of the monitor a test created: WST gives monitors no id. */
    private String createdMonitorPort;

    @BeforeEach
    public void setUp()
    {
        IEclipseContext context = EclipseContextFactory.create();
        context.set( UISynchronize.class, new UISynchronize()
        {
            @Override
            public void syncExec( Runnable runnable ) { runnable.run(); }

            @Override
            public void asyncExec( Runnable runnable ) { runnable.run(); }

            @Override
            protected boolean isUIThread( Thread thread ) { return true; }

            @Override
            protected void showBusyWhile( Runnable runnable ) { runnable.run(); }

            @Override
            protected boolean dispatchEvents() { return false; }
        } );
        server = ContextInjectionFactory.make( TcpIpMonitorMcpServer.class, context );

        TcpIpMonitorListResponse list = server.listMonitors();
        assumeTrue( list.diagnostics().isEmpty(), () -> "Skipping: " + list.diagnostics() );
    }

    @AfterEach
    public void tearDown()
    {
        if ( createdMonitorPort != null )
        {
            server.deleteMonitor( createdMonitorPort );
        }
    }

    @Test
    public void listMonitors_offersTheHttpProtocol()
    {
        assertTrue( server.listMonitors().protocols().contains( "HTTP" ) );
    }

    @Test
    public void monitorLifecycle_createUpdateStartStopDelete() throws IOException
    {
        int localPort = freePort();
        int otherPort = freePort();

        TcpIpMonitorResponse created = server.createMonitor( String.valueOf( localPort ), "example.test", "80",
                null, "5000", null, "false" );
        assertEquals( Outcome.CREATED, created.outcome(), () -> String.valueOf( created.diagnostics() ) );
        createdMonitorPort = String.valueOf( localPort );
        assertEquals( localPort, created.monitor().localPort() );
        assertEquals( "HTTP", created.monitor().protocol() );
        assertEquals( 5000, created.monitor().timeoutMs() );
        assertFalse( created.monitor().running() );

        TcpIpMonitorResponse updated = server.updateMonitor( createdMonitorPort, String.valueOf( otherPort ), null,
                "8080", null, null, null );
        assertEquals( Outcome.UPDATED, updated.outcome(), () -> String.valueOf( updated.diagnostics() ) );
        createdMonitorPort = String.valueOf( otherPort );
        assertEquals( otherPort, updated.monitor().localPort() );
        assertEquals( 8080, updated.monitor().remotePort() );
        assertEquals( "example.test", updated.monitor().remoteHost() );

        TcpIpMonitorResponse started = server.startMonitor( createdMonitorPort );
        assertEquals( Outcome.STARTED, started.outcome(), () -> String.valueOf( started.diagnostics() ) );
        assertTrue( started.monitor().running() );
        assertEquals( Outcome.ALREADY_RUNNING, server.startMonitor( createdMonitorPort ).outcome() );

        TcpIpMonitorResponse stopped = server.stopMonitor( createdMonitorPort );
        assertEquals( Outcome.STOPPED, stopped.outcome() );
        assertFalse( stopped.monitor().running() );
        assertEquals( Outcome.ALREADY_STOPPED, server.stopMonitor( createdMonitorPort ).outcome() );

        TcpIpMonitorResponse deleted = server.deleteMonitor( createdMonitorPort );
        assertEquals( Outcome.DELETED, deleted.outcome() );
        createdMonitorPort = null;
        assertFalse( server.listMonitors().monitors().stream().anyMatch( m -> m.localPort() == otherPort ) );
    }

    @Test
    public void createMonitor_rejectsALocalPortAnotherMonitorUses() throws IOException
    {
        int localPort = freePort();
        TcpIpMonitorResponse first = server.createMonitor( String.valueOf( localPort ), "example.test", "80",
                null, null, null, "false" );
        assertNotNull( first.monitor(), () -> String.valueOf( first.diagnostics() ) );
        createdMonitorPort = String.valueOf( localPort );

        TcpIpMonitorResponse second = server.createMonitor( String.valueOf( localPort ), "other.test", "80",
                null, null, null, "false" );

        assertEquals( Outcome.FAILED, second.outcome() );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, second.diagnostics().get( 0 ).code() );
    }

    @Test
    public void createMonitor_rejectsAnUnknownProtocol() throws IOException
    {
        TcpIpMonitorResponse response = server.createMonitor( String.valueOf( freePort() ), "example.test", "80",
                "GOPHER", null, null, "false" );

        assertEquals( Outcome.FAILED, response.outcome() );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, response.diagnostics().get( 0 ).code() );
    }

    @Test
    public void unknownMonitor_isNotFound()
    {
        TcpIpMonitorResponse response = server.startMonitor( "no-such-monitor" );

        assertEquals( Outcome.FAILED, response.outcome() );
        assertEquals( DiagnosticCode.RESOURCE_NOT_FOUND, response.diagnostics().get( 0 ).code() );
    }

    @Test
    public void getMessage_outOfRangeIsNotFound()
    {
        TcpIpMessageResponse response = server.getMessage( String.valueOf( Integer.MAX_VALUE ), null, null, null, null );

        assertEquals( DiagnosticCode.RESOURCE_NOT_FOUND, response.diagnostics().get( 0 ).code() );
    }

    @Test
    public void badArguments_areRejectedNamingTheParameter()
    {
        IllegalArgumentException port = assertThrows( IllegalArgumentException.class,
                () -> server.createMonitor( "eighty", "example.test", "80", null, null, null, null ) );
        assertTrue( port.getMessage().contains( "localPort" ) );

        IllegalArgumentException start = assertThrows( IllegalArgumentException.class,
                () -> server.createMonitor( "8080", "example.test", "80", null, null, null, "ture" ) );
        assertTrue( start.getMessage().contains( "start" ) );

        IllegalArgumentException sortBy = assertThrows( IllegalArgumentException.class,
                () -> server.listMessages( null, "size", null, null ) );
        assertTrue( sortBy.getMessage().contains( "sortBy" ) );

        IllegalArgumentException part = assertThrows( IllegalArgumentException.class,
                () -> server.getMessage( "0", "body", null, null, null ) );
        assertTrue( part.getMessage().contains( "part" ) );

        IllegalArgumentException host = assertThrows( IllegalArgumentException.class,
                () -> server.createMonitor( "8080", " ", "80", null, null, null, null ) );
        assertTrue( host.getMessage().contains( "remoteHost" ) );
    }

    private static int freePort() throws IOException
    {
        try ( ServerSocket socket = new ServerSocket( 0 ) )
        {
            return socket.getLocalPort();
        }
    }
}
