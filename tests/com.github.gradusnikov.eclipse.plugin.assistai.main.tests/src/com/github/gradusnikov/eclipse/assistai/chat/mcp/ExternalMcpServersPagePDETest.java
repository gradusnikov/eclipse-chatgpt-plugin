package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jface.viewers.CheckboxTableViewer;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.PlatformUI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerBuiltins;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.EnvironmentVariable;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.Status;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;

/** The External MCP Servers page, operated through its widgets, over servers kept in memory. */
@Timeout( 60 )
public class ExternalMcpServersPagePDETest
{
    private static final McpServerDescriptor BUILT_IN = new McpServerDescriptor( "b", "builtin", "", List.of(), true, true, List.of() );
    private static final McpServerDescriptor FIRST    = new McpServerDescriptor( "1", "first", "run first", List.of(), true, false, List.of() );
    private static final McpServerDescriptor SECOND   = new McpServerDescriptor( "2", "second", "run second",
            List.of( new EnvironmentVariable( "ONE", "1" ), new EnvironmentVariable( "TWO", "2" ) ), false, false, List.of( "hidden" ) );

    private final Display             display = PlatformUI.getWorkbench().getDisplay();
    private final List<String>        errors  = new ArrayList<>();
    /** What went wrong in updates queued for the UI thread, where nobody else would notice. */
    private final List<Throwable>     failures = new CopyOnWriteArrayList<>();
    private final List<Thread>        askers  = new CopyOnWriteArrayList<>();
    private volatile List<McpServerDescriptor> stored = new ArrayList<>( List.of( BUILT_IN, FIRST, SECOND ) );
    /** Held up here, a server is one that takes long to answer. */
    private volatile CountDownLatch   answer  = new CountDownLatch( 0 );
    private volatile Runnable         statusListener;
    private ExternalMcpServersPresenter presenter;
    private Shell                     shell;
    private ExternalMcpServersPage    page;

    @BeforeEach
    public void open()
    {
        ILog log = ILog.of( getClass() );
        var repository = new McpServerRepository( new McpServerBuiltins(), log )
        {
            @Override
            public List<McpServerDescriptor> listBuiltInServers()
            {
                return List.of( BUILT_IN );
            }

            @Override
            public List<McpServerDescriptor> listStoredServers()
            {
                return new ArrayList<>( stored );
            }

            @Override
            public void save( List<McpServerDescriptor> servers )
            {
                stored = new ArrayList<>( servers );
            }
        };
        var factory = new InMemoryClientServerFactory( new McpServerFactory( log, new OperationRegistry() ), new InMemoryTransport( log ) );
        var clients = new InMemoryMcpClientRetistry( log, factory, repository )
        {
            @Override
            public Status status( McpServerDescriptor server )
            {
                askers.add( Thread.currentThread() );
                try
                {
                    answer.await( 30, TimeUnit.SECONDS );
                }
                catch ( InterruptedException e )
                {
                    Thread.currentThread().interrupt();
                }
                return server.enabled() ? Status.RUNNING : Status.NOT_CONNECTED;
            }

            @Override
            public void setStatusListener( Runnable listener )
            {
                statusListener = listener;
            }
        };
        page = new ExternalMcpServersPage()
        {
            @Override
            void showError( String message )
            {
                errors.add( message );
            }
        };
        presenter = new ExternalMcpServersPresenter( clients, repository )
        {
            @Override
            public void registerView( ExternalMcpServersPage view )
            {
                // A check started for the page can be faster than the page.
                view.showStatus( Map.of( FIRST, Status.STARTING ) );
                super.registerView( view );
            }
        };
        page.init( presenter, new UISynchronize()
        {
            @Override public void syncExec( Runnable r ) { display.syncExec( r ); }
            @Override
            public void asyncExec( Runnable r )
            {
                display.asyncExec( () -> {
                    try
                    {
                        r.run();
                    }
                    catch ( RuntimeException e )
                    {
                        failures.add( e );
                    }
                } );
            }

            @Override protected boolean isUIThread( Thread t ) { return display.getThread() == t; }
            @Override protected void showBusyWhile( Runnable r ) { r.run(); }
            @Override protected boolean dispatchEvents() { return false; }
        } );
        ui( () -> {
            shell = new Shell( display );
            shell.setLayout( new FillLayout() );
            page.createContents( shell );
        } );
    }

    @AfterEach
    public void close()
    {
        answer.countDown();
        ui( () -> shell.dispose() );
        assertEquals( List.of(), failures );
    }

    /** Runs on the UI thread and then lets the updates it queued run as well. */
    private void ui( Runnable action )
    {
        display.syncExec( action );
        display.syncExec( () -> {} );
    }

    @SuppressWarnings( "unchecked" )
    private <T> T field( String name )
    {
        try
        {
            Field declared = ExternalMcpServersPage.class.getDeclaredField( name );
            declared.setAccessible( true );
            return (T) declared.get( page );
        }
        catch ( ReflectiveOperationException e )
        {
            throw new AssertionError( e );
        }
    }

    private Table servers()
    {
        return this.<CheckboxTableViewer> field( "serverViewer" ).getTable();
    }

    private void select( int server )
    {
        ui( () -> {
            servers().setSelection( server );
            servers().notifyListeners( SWT.Selection, new Event() );
        } );
    }

    /** Presses the first button with this text, which is the one beside the server list. */
    private void press( String text )
    {
        ui( () -> button( shell, text ).notifyListeners( SWT.Selection, new Event() ) );
    }

    private static Button button( Composite parent, String text )
    {
        for ( Control child : parent.getChildren() )
        {
            Button found = child instanceof Button button && button.getText().equals( text ) ? button
                    : child instanceof Composite composite ? button( composite, text ) : null;
            if ( found != null )
            {
                return found;
            }
        }
        return null;
    }

    private void type( String name, String command )
    {
        ui( () -> {
            this.<Text> field( "nameText" ).setText( name );
            this.<Text> field( "commandText" ).setText( command );
        } );
    }

    private boolean ok()
    {
        boolean[] result = new boolean[1];
        ui( () -> result[0] = page.performOk() );
        return result[0];
    }

    @Test
    public void aServerIsAddedByOkAsWellAsByApply()
    {
        press( "Add" );
        type( "added", "npx something" );

        assertTrue( ok() );

        assertEquals( 4, stored.size() );
        assertEquals( "added", stored.get( 3 ).name() );
        assertTrue( stored.get( 3 ).enabled() );
        assertFalse( stored.get( 3 ).builtIn() );
        assertTrue( ok(), "pressing it again saves nothing more" );
        assertEquals( 4, stored.size() );
    }

    @Test
    public void anInvalidServerKeepsThePageOpen()
    {
        press( "Add" );
        type( "added", "" );
        assertFalse( ok() );
        type( "not valid", "run" );
        assertFalse( ok() );
        type( "builtin", "run" );
        assertFalse( ok(), "the chat could not tell it from the built-in server" );

        assertEquals( 3, errors.size(), errors.toString() );
        assertEquals( List.of( BUILT_IN, FIRST, SECOND ), stored );
    }

    @Test
    public void editingAServerKeepsTheRestOfIt()
    {
        select( 1 );
        type( "second", "run something else" );

        assertTrue( ok() );

        assertEquals( new McpServerDescriptor( "2", "second", "run something else", SECOND.environmentVariables(), false, false, List.of( "hidden" ) ),
                stored.get( 2 ) );
    }

    @Test
    public void removingAVariableRemovesOnlyTheVariable()
    {
        select( 1 );
        ui( () -> {
            this.<TableViewer> field( "envViewer" ).getTable().setSelection( 1 );
            this.<Button> field( "removeEnvButton" ).notifyListeners( SWT.Selection, new Event() );
        } );

        assertEquals( 3, stored.size(), "the second variable is not the second server" );
        assertTrue( ok() );
        assertEquals( List.of( new EnvironmentVariable( "ONE", "1" ) ), stored.get( 2 ).environmentVariables() );
    }

    @Test
    public void removingAServerRemovesThatServer()
    {
        select( 1 );
        press( "Remove" );

        assertEquals( List.of( BUILT_IN, FIRST ), stored );
        assertTrue( ok() );
    }

    @Test
    public void aRestartKeepsTheSelectionAndWhatIsBeingTyped()
    {
        select( 1 );
        type( "second", "half typed" );

        askers.clear();
        statusListener.run();
        waitForStatus( 0, "RUNNING" );

        ui( () -> assertEquals( 1, servers().getSelectionIndex() ) );
        assertTrue( ok() );
        assertEquals( "half typed", stored.get( 2 ).command() );
    }

    @Test
    public void aRestartThatEndsAfterThePageWasClosedIsHarmless() throws Exception
    {
        waitForStatus( 0, "RUNNING" );
        Runnable listener = statusListener;
        answer = new CountDownLatch( 1 );
        askers.clear();
        listener.run();
        waitUntilAsked();

        ui( () -> shell.dispose() );
        assertNull( statusListener, "the servers do not keep a closed page" );

        answer.countDown();
        page.showStatus( Map.of( FIRST, Status.FAILED ) );
        listener.run();
        Thread.sleep( 300 );
        ui( () -> {} );
    }

    private String status( int server )
    {
        String[] status = new String[1];
        ui( () -> status[0] = servers().getItem( server ).getText( 1 ) );
        return status[0];
    }

    private void waitForStatus( int server, String expected )
    {
        Instant deadline = Instant.now().plusSeconds( 20 );
        while ( !expected.equals( status( server ) ) && Instant.now().isBefore( deadline ) )
        {
            Thread.onSpinWait();
        }
        assertEquals( expected, status( server ) );
    }

    private void waitUntilAsked() throws InterruptedException
    {
        Instant deadline = Instant.now().plusSeconds( 20 );
        while ( askers.isEmpty() )
        {
            assertTrue( Instant.now().isBefore( deadline ), "nobody asked for the status" );
            Thread.sleep( 10 );
        }
    }

    @Test
    public void theUiThreadDoesNotWaitForTheServers() throws Exception
    {
        waitForStatus( 0, "RUNNING" );
        answer = new CountDownLatch( 1 );
        askers.clear();
        statusListener.run();
        waitUntilAsked();

        // The check is stuck now, with the settings as they were. The page goes on working.
        ui( () -> presenter.setServerEnabled( FIRST.uid(), false ) );
        ui( () -> assertFalse( servers().getItem( 0 ).getChecked() ) );
        assertEquals( "", status( 0 ), "what was found out before is not true of the changed server" );

        answer.countDown();
        waitForStatus( 0, "NOT_CONNECTED" );
        ui( () -> assertFalse( servers().getItem( 0 ).getChecked() ) );
        assertFalse( askers.contains( display.getThread() ) );
    }

    @Test
    public void aLateStatusDoesNotUndoAnEdit()
    {
        answer = new CountDownLatch( 1 );
        ui( () -> presenter.setServerEnabled( FIRST.uid(), false ) );

        page.showStatus( Map.of( FIRST, Status.RUNNING, SECOND, Status.FAILED ) );

        assertEquals( "", status( 0 ), "that was the server before it was turned off" );
        assertEquals( "FAILED", status( 1 ) );
        ui( () -> assertFalse( servers().getItem( 0 ).getChecked() ) );
    }

    @Test
    public void savingTheDetailsKeepsAServerTurnedOnMeanwhile()
    {
        select( 1 );
        type( "second", "run something else" );
        ui( () -> presenter.setServerEnabled( SECOND.uid(), true ) );

        assertTrue( ok() );

        assertEquals( "run something else", stored.get( 2 ).command() );
        assertTrue( stored.get( 2 ).enabled() );
    }
}
