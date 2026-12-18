package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.PlatformUI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerBuiltins;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.EnvironmentVariable;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.local.InMemoryMcpClientRetistry;

import io.modelcontextprotocol.client.McpSyncClient;

/** The MCP Servers page, operated through its widgets, over servers kept in memory. */
public class McpServerPreferencePagePDETest
{
    private static final int BUILT_IN = 0;
    private static final int CUSTOM   = 1;

    private final Display             display  = PlatformUI.getWorkbench().getDisplay();
    private final AtomicInteger       restarts = new AtomicInteger();
    private final List<String>        errors   = new ArrayList<>();
    private List<McpServerDescriptor> stored   = new ArrayList<>( List.of(
            new McpServerDescriptor( "b", "builtin", "", List.of(), true, true, List.of() ),
            new McpServerDescriptor( "c", "custom", "run it", List.of( new EnvironmentVariable( "ONE", "1" ), new EnvironmentVariable( "TWO", "2" ) ),
                    false, false, List.of( "hidden" ) ) ) );
    private Shell                     shell;
    private McpServerPreferencePage   page;

    @BeforeEach
    public void open()
    {
        ILog log = ILog.of( getClass() );
        var repository = new McpServerRepository( new McpServerBuiltins(), log )
        {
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

            @Override
            public List<String> listToolsForServer( String serverName )
            {
                return List.of( "hidden", "shown", "third" );
            }
        };
        var clients = new InMemoryMcpClientRetistry()
        {
            @Override
            public Map<String, McpSyncClient> listClients()
            {
                return Map.of();
            }
        };
        var restarter = new McpServerRestarter( restarts::incrementAndGet, () -> {}, 300, log );
        page = new McpServerPreferencePage()
        {
            @Override
            public void showError( String message )
            {
                errors.add( message );
            }
        };
        page.init( new McpServerPreferencePresenter( clients, restarter, repository, log ), new UISynchronize()
        {
            @Override public void syncExec( Runnable r ) { display.syncExec( r ); }
            @Override public void asyncExec( Runnable r ) { display.asyncExec( r ); }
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
        ui( () -> shell.dispose() );
    }

    /** Runs on the UI thread and then lets the updates it queued run as well. */
    private void ui( Runnable action )
    {
        display.syncExec( action );
        display.syncExec( () -> {} );
    }

    @SuppressWarnings( "unchecked" )
    private <T> T widget( String field )
    {
        try
        {
            Field declared = McpServerPreferencePage.class.getDeclaredField( field );
            declared.setAccessible( true );
            return (T) declared.get( page );
        }
        catch ( ReflectiveOperationException e )
        {
            throw new AssertionError( e );
        }
    }

    private void click( String button )
    {
        ui( () -> this.<Button> widget( button ).notifyListeners( SWT.Selection, new Event() ) );
    }

    private void select( int server )
    {
        ui( () -> {
            Table table = widget( "serverTable" );
            table.setSelection( server );
            table.notifyListeners( SWT.Selection, new Event() );
        } );
    }

    private void tick( int tool, boolean checked )
    {
        ui( () -> {
            Table table = widget( "toolTable" );
            table.getItem( tool ).setChecked( checked );
            Event event = new Event();
            event.item = table.getItem( tool );
            event.detail = SWT.CHECK;
            table.notifyListeners( SWT.Selection, event );
        } );
    }

    private void type( String name, String command )
    {
        ui( () -> {
            this.<Text> widget( "nameText" ).setText( name );
            this.<Text> widget( "commandText" ).setText( command );
        } );
    }

    private boolean ok()
    {
        boolean[] result = new boolean[1];
        ui( () -> result[0] = page.performOk() );
        return result[0];
    }

    private void waitForRestart() throws InterruptedException
    {
        for ( int i = 0; i < 100 && restarts.get() == 0; i++ )
        {
            Thread.sleep( 50 );
        }
        Thread.sleep( 600 ); // a second restart would come within this time
        ui( () -> {} );
    }

    @Test
    public void severalTickedToolsAreOneRestartAndKeepTheServerSelected() throws Exception
    {
        select( BUILT_IN );
        tick( 0, false );
        tick( 1, false );
        assertEquals( List.of( "hidden", "shown" ), stored.get( BUILT_IN ).excludedTools(), "stored at once" );
        assertEquals( 0, restarts.get(), "the click itself must not restart anything" );

        waitForRestart();
        assertEquals( 1, restarts.get() );

        // The page was refreshed after the restart; the next tick must still find its server.
        tick( 2, false );
        assertEquals( List.of( "hidden", "shown", "third" ), stored.get( BUILT_IN ).excludedTools() );
    }

    @Test
    public void aServerIsAddedByOkAsWellAsByApply()
    {
        click( "addButton" );
        type( "added", "npx something" );

        assertTrue( ok() );

        assertEquals( 3, stored.size() );
        assertEquals( "added", stored.get( 2 ).name() );
        assertTrue( stored.get( 2 ).enabled() );
        assertTrue( ok(), "pressing it again saves nothing more" );
        assertEquals( 3, stored.size() );
    }

    @Test
    public void anIncompleteServerKeepsThePageOpen()
    {
        click( "addButton" );
        type( "added", "" );

        assertFalse( ok() );
        assertEquals( List.of( "Command cannot be empty" ), errors );
        assertEquals( 2, stored.size() );
    }

    @Test
    public void aBuiltInServerNeedsNoCommand()
    {
        select( BUILT_IN );
        tick( 0, false );

        assertTrue( ok() );
        assertEquals( List.of(), errors );
        assertTrue( stored.get( BUILT_IN ).builtIn() );
        assertEquals( List.of( "hidden" ), stored.get( BUILT_IN ).excludedTools() );
    }

    @Test
    public void editingAServerKeepsItsToolsAndWhetherItIsEnabled()
    {
        select( CUSTOM );
        type( "custom", "run something else" );

        assertTrue( ok() );

        McpServerDescriptor saved = stored.get( CUSTOM );
        assertEquals( "run something else", saved.command() );
        assertEquals( List.of( "hidden" ), saved.excludedTools() );
        assertFalse( saved.enabled() );
    }

    @Test
    public void removingAVariableRemovesOnlyTheVariable()
    {
        select( CUSTOM );
        ui( () -> this.<Table> widget( "envTable" ).setSelection( 1 ) );
        click( "removeEnvButton" );

        assertEquals( 2, stored.size(), "the second variable is not the second server" );
        assertTrue( ok() );
        assertEquals( List.of( new EnvironmentVariable( "ONE", "1" ) ), stored.get( CUSTOM ).environmentVariables() );
    }

    @Test
    public void aRestartThatEndsAfterThePageWasClosedIsHarmless() throws Exception
    {
        select( BUILT_IN );
        tick( 0, false );
        ui( () -> shell.dispose() );

        waitForRestart();
        assertEquals( 1, restarts.get() );
    }
}
