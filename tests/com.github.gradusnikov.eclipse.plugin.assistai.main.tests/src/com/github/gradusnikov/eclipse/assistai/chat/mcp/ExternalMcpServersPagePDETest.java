package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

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

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerBuiltins;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.EnvironmentVariable;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;

import io.modelcontextprotocol.client.McpSyncClient;

/** The External MCP Servers page, operated through its widgets, over servers kept in memory. */
public class ExternalMcpServersPagePDETest
{
    private static final McpServerDescriptor BUILT_IN = new McpServerDescriptor( "b", "builtin", "", List.of(), true, true, List.of() );
    private static final McpServerDescriptor FIRST    = new McpServerDescriptor( "1", "first", "run first", List.of(), true, false, List.of() );
    private static final McpServerDescriptor SECOND   = new McpServerDescriptor( "2", "second", "run second",
            List.of( new EnvironmentVariable( "ONE", "1" ), new EnvironmentVariable( "TWO", "2" ) ), false, false, List.of( "hidden" ) );

    private final Display             display = PlatformUI.getWorkbench().getDisplay();
    private final List<String>        errors  = new ArrayList<>();
    private List<McpServerDescriptor> stored  = new ArrayList<>( List.of( BUILT_IN, FIRST, SECOND ) );
    private Runnable                  restartListener;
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
        var clients = new InMemoryMcpClientRetistry()
        {
            @Override
            public Map<String, McpSyncClient> listClients()
            {
                return Map.of();
            }

            @Override
            public void setRestartListener( Runnable listener )
            {
                restartListener = listener;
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
        page.init( new ExternalMcpServersPresenter( clients, repository, log ), new UISynchronize()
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

        restartListener.run();
        ui( () -> {} );

        ui( () -> assertEquals( 1, servers().getSelectionIndex() ) );
        assertTrue( ok() );
        assertEquals( "half typed", stored.get( 2 ).command() );
    }

    @Test
    public void aRestartThatEndsAfterThePageWasClosedIsHarmless()
    {
        ui( () -> shell.dispose() );

        restartListener.run();
        ui( () -> {} );
    }
}
