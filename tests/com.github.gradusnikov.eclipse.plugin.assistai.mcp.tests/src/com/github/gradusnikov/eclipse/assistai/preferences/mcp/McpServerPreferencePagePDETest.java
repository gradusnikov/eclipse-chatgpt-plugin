package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.ILog;
import org.eclipse.jface.viewers.CheckboxTableViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.PlatformUI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerBuiltins;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;

/** The MCP Servers page, operated through its widgets, over servers kept in memory. */
public class McpServerPreferencePagePDETest
{
    private static final McpServerDescriptor ONE      = new McpServerDescriptor( "1", "one", "", List.of(), true, true, List.of() );
    private static final McpServerDescriptor TWO      = new McpServerDescriptor( "2", "two", "", List.of(), true, true, List.of() );
    private static final McpServerDescriptor EXTERNAL = new McpServerDescriptor( "x", "external", "run", List.of(), true, false, List.of() );

    private final Display             display  = PlatformUI.getWorkbench().getDisplay();
    private final AtomicInteger       restarts = new AtomicInteger();
    /** "two" is missing, like a server that a later version of the plug-in added. */
    private List<McpServerDescriptor> stored   = new ArrayList<>( List.of( ONE, EXTERNAL ) );
    private Shell                     shell;
    private McpServerPreferencePage   page;
    private McpServerPreferencePresenter presenter;
    private volatile boolean          httpEnabled = true;
    private volatile Set<String>      serving     = Set.of( "one" );

    @BeforeEach
    public void open()
    {
        var repository = new McpServerRepository( new McpServerBuiltins(), ILog.of( getClass() ) )
        {
            @Override
            public List<McpServerDescriptor> listBuiltInServers()
            {
                return List.of( ONE, TWO );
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

            @Override
            public List<String> listToolsForServer( String serverName )
            {
                return List.of( serverName + "A", serverName + "B" );
            }
        };
        page = new McpServerPreferencePage();
        presenter = new McpServerPreferencePresenter( restarts::incrementAndGet, repository, () -> httpEnabled, name -> serving.contains( name ) );
        page.init( presenter );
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
            Field declared = McpServerPreferencePage.class.getDeclaredField( name );
            declared.setAccessible( true );
            return (T) declared.get( page );
        }
        catch ( ReflectiveOperationException e )
        {
            throw new AssertionError( e );
        }
    }

    private Table table( String viewer )
    {
        return this.<CheckboxTableViewer> field( viewer ).getTable();
    }

    private void select( int server )
    {
        ui( () -> {
            table( "serverViewer" ).setSelection( server );
            table( "serverViewer" ).notifyListeners( SWT.Selection, new Event() );
        } );
    }

    private void tick( String viewer, int row, boolean checked )
    {
        ui( () -> {
            table( viewer ).getItem( row ).setChecked( checked );
            Event event = new Event();
            event.item = table( viewer ).getItem( row );
            event.detail = SWT.CHECK;
            table( viewer ).notifyListeners( SWT.Selection, event );
        } );
    }

    private McpServerDescriptor stored( String uid )
    {
        return stored.stream().filter( server -> server.uid().equals( uid ) ).findFirst().orElseThrow();
    }

    @Test
    public void onlyTheBuiltInServersAreListed()
    {
        ui( () -> {
            assertEquals( 2, table( "serverViewer" ).getItemCount(), "with the one that was never stored, without the external one" );
            assertTrue( table( "serverViewer" ).getItem( 1 ).getChecked() );
        } );
    }

    @Test
    public void untickedToolsAreStoredForTheSelectedServer()
    {
        select( 1 );
        tick( "toolViewer", 0, false );
        tick( "toolViewer", 1, false );
        tick( "toolViewer", 0, true );

        assertEquals( List.of( "twoB" ), stored( "2" ).excludedTools() );
        assertEquals( ONE, stored( "1" ) );
        assertEquals( EXTERNAL, stored( "x" ) );
        assertEquals( 3, restarts.get(), "asked for each time; the registry makes one restart of them" );
    }

    @Test
    public void aServerCanBeTurnedOff()
    {
        tick( "serverViewer", 0, false );

        assertFalse( stored( "1" ).enabled() );
        assertTrue( stored( "1" ).builtIn() );
    }

    @Test
    public void restoringTheDefaultsKeepsTheExternalServers()
    {
        select( 0 );
        tick( "toolViewer", 0, false );
        tick( "serverViewer", 0, false );

        ui( () -> page.performDefaults() );

        assertEquals( List.of( ONE, TWO, EXTERNAL ), stored );
    }

    private List<String> httpStatus()
    {
        List<String> status = new ArrayList<>();
        ui( () -> {
            for ( var item : table( "serverViewer" ).getItems() )
            {
                status.add( item.getText( 1 ) );
            }
        } );
        return status;
    }

    /** What the registry does when it has started or stopped the servers. */
    private void serversChanged()
    {
        CompletableFuture.runAsync( presenter::showHttpStatus ).join();
    }

    @Test
    public void theHttpStatusIsWhatTheServersDoNotWhatIsTicked()
    {
        assertEquals( List.of( "Running", "Not running" ), httpStatus() );

        tick( "serverViewer", 0, false );
        serving = Set.of( "two" );
        serversChanged();
        assertEquals( List.of( "Off", "Running" ), httpStatus() );
        ui( () -> assertFalse( table( "serverViewer" ).getItem( 0 ).getChecked(), "only the status is refreshed" ) );

        httpEnabled = false;
        serving = Set.of();
        serversChanged();
        assertEquals( List.of( "HTTP server disabled", "HTTP server disabled" ), httpStatus() );
    }

    @Test
    public void aRestartThatEndsWhileThePageIsClosedIsHarmless()
    {
        ui( () -> {
            serversChanged();
            shell.dispose();
        } );
        serversChanged();
    }
}
