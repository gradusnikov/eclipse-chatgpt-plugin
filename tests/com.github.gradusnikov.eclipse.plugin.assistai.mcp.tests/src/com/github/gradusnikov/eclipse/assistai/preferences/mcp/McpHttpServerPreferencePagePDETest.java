package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.PlatformUI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerBuiltins;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerPreferences;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerPreferencesProvider;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerRegistry;
import com.github.gradusnikov.eclipse.assistai.mcp.modern.ModernMcpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;

/** The HTTP MCP Server page, over settings kept in memory and servers that are only pretended to run. */
public class McpHttpServerPreferencePagePDETest
{
    private final Display                display = PlatformUI.getWorkbench().getDisplay();
    /** What went wrong in updates queued for the UI thread, where nobody else would notice. */
    private final List<Throwable>        errors  = new CopyOnWriteArrayList<>();
    private HttpMcpServerPreferences     saved   = new HttpMcpServerPreferences( 8080, "localhost", "secret", "" );
    private ToolResponseFormat           format  = ToolResponseFormat.PLAIN;
    private volatile boolean             enabled = true;
    private volatile boolean             running;
    private Runnable                     serversChanged;
    private Shell                        shell;
    private McpHttpServerPreferencePage  page;

    private class Preferences extends HttpMcpServerPreferencesProvider
    {
        @Override public HttpMcpServerPreferences get() { return saved; }
        @Override public void save( HttpMcpServerPreferences preferences ) { saved = preferences; }
        @Override public boolean isEnabled() { return enabled; }
        @Override public void setEnabled( boolean value ) { enabled = value; }
        @Override public ToolResponseFormat getResponseFormat() { return format; }
        @Override public void setResponseFormat( ToolResponseFormat value ) { format = value; }
        @Override public ConfirmationPolicy getConfirmationPolicy() { return ConfirmationPolicy.defaultPolicy(); }
        @Override public int getConfirmationTimeoutSeconds() { return 30; }
        @Override public void saveConfirmation( ConfirmationPolicy policy, int timeoutSeconds ) {}
    }

    @BeforeEach
    public void open()
    {
        ILog log = ILog.of( getClass() );
        var preferences = new Preferences();
        var factory = new McpServerFactory( log, new OperationRegistry() );
        var registry = new HttpMcpServerRegistry( preferences, new McpServerRepository( new McpServerBuiltins(), log ), factory,
                new ModernMcpServerFactory( factory ), log )
        {
            @Override public boolean isRunning() { return running; }
            @Override public List<String> listEndpoints() { return running ? List.of( "http://localhost/mcp/time" ) : List.of(); }
            @Override public void restartLater() {}
            @Override public void addStatusListener( Runnable listener ) { serversChanged = listener; }
        };
        page = new McpHttpServerPreferencePage();
        page.init( new McpHttpServerPreferencePresenter( preferences, registry, log ), new UISynchronize()
        {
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
                        errors.add( e );
                    }
                } );
            }

            @Override public void syncExec( Runnable r ) { display.syncExec( r ); }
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
        assertEquals( List.of(), errors );
    }

    /** Runs on the UI thread and then lets the updates it queued run as well. */
    private void ui( Runnable action )
    {
        display.syncExec( action );
        display.syncExec( () -> {
            // Eclipse's own launcher runs the tests on the UI thread, where nothing queued runs by itself.
            while ( display.readAndDispatch() )
            {
            }
        } );
    }

    @SuppressWarnings( "unchecked" )
    private <T> T field( String name )
    {
        try
        {
            Field declared = McpHttpServerPreferencePage.class.getDeclaredField( name );
            declared.setAccessible( true );
            return (T) declared.get( page );
        }
        catch ( ReflectiveOperationException e )
        {
            throw new AssertionError( e );
        }
    }

    private String status()
    {
        String[] status = new String[1];
        ui( () -> status[0] = this.<Label> field( "statusLabel" ).getText() );
        return status[0];
    }

    private void restarted( boolean nowRunning )
    {
        running = nowRunning;
        CompletableFuture.runAsync( serversChanged ).join();
    }

    @Test
    public void okSavesAndClosesThePageBeforeItsUpdatesAreRun()
    {
        ui( () -> {
            this.<Text> field( "hostnameText" ).setText( "127.0.0.1" );
            assertTrue( page.performOk() );
            shell.dispose();
        } );
        restarted( true );
        ui( () -> {} );

        assertEquals( "127.0.0.1", saved.hostname() );
        assertEquals( List.of(), errors );
    }

    @Test
    public void generatingATokenKeepsTheOtherChanges()
    {
        ui( () -> {
            this.<Text> field( "hostnameText" ).setText( "127.0.0.1" );
            this.<Combo> field( "responseFormatCombo" ).select( ToolResponseFormat.JSON.ordinal() );
            this.<Text> field( "confirmationTimeoutText" ).setText( "45" );
            this.<Button> field( "enabledCheckbox" ).setSelection( false );
            this.<Button> field( "generateTokenButton" ).notifyListeners( SWT.Selection, new Event() );
        } );

        assertNotEquals( "secret", saved.token(), "a new token is stored at once" );
        assertEquals( new HttpMcpServerPreferences( 8080, "localhost", saved.token(), "" ), saved, "and nothing else is" );
        assertEquals( ToolResponseFormat.PLAIN, format );
        ui( () -> {
            assertEquals( saved.token(), this.<Text> field( "tokenText" ).getText() );
            assertEquals( "127.0.0.1", this.<Text> field( "hostnameText" ).getText() );
            assertEquals( ToolResponseFormat.JSON.ordinal(), this.<Combo> field( "responseFormatCombo" ).getSelectionIndex() );
            assertEquals( "45", this.<Text> field( "confirmationTimeoutText" ).getText() );
            assertEquals( false, this.<Button> field( "enabledCheckbox" ).getSelection() );
            assertTrue( page.performOk() );
        } );
        assertEquals( ToolResponseFormat.JSON, format );
    }

    @Test
    public void theStatusFollowsTheServersAndLeavesTheFieldsAlone()
    {
        assertTrue( status().startsWith( "HTTP Server is not running" ), status() );
        ui( () -> this.<Text> field( "hostnameText" ).setText( "half typed" ) );

        restarted( true );

        assertEquals( "HTTP Server is running", status() );
        ui( () -> {
            assertEquals( "http://localhost/mcp/time", this.<Text> field( "endpointsText" ).getText() );
            assertEquals( "half typed", this.<Text> field( "hostnameText" ).getText() );
        } );

        enabled = false;
        restarted( false );
        assertEquals( "HTTP Server is disabled", status() );
    }
}
