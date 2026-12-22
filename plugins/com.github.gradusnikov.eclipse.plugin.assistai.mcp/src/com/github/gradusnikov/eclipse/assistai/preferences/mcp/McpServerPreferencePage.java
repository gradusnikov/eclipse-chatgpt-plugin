package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import java.util.List;
import java.util.function.Function;

import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.CheckboxTableViewer;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Group;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;
import org.eclipse.ui.PlatformUI;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;

/**
 * Preference page for the built-in MCP servers. What is ticked is stored at once.
 */
public class McpServerPreferencePage extends PreferencePage implements IWorkbenchPreferencePage
{
    private McpServerPreferencePresenter presenter;

    private CheckboxTableViewer          serverViewer;

    private CheckboxTableViewer          toolViewer;

    public McpServerPreferencePage()
    {
        // This side does not know the chat, so the page says what its status column leaves out.
        setDescription( "The servers and tools offered to external agents and to the chat. Changes apply at once.\n"
                + "The HTTP status is that for external agents. The chat runs the servers for itself, also while HTTP is disabled." );
    }

    @Override
    public void init( IWorkbench workbench )
    {
        presenter = Activator.getDefault().getMCPServerPreferencePresenter();
    }

    /** For tests: the page without the workbench's presenter. */
    void init( McpServerPreferencePresenter presenter )
    {
        this.presenter = presenter;
    }

    @Override
    protected Control createContents( Composite parent )
    {
        SashForm sashForm = new SashForm( parent, SWT.VERTICAL );
        sashForm.setLayoutData( new GridData( GridData.FILL_BOTH ) );

        serverViewer = createCheckList( sashForm, "Servers" );
        serverViewer.getTable().setHeaderVisible( true );
        addColumn( "Name", 245, McpServerDescriptor::name );
        addColumn( "HTTP status", 160, server -> presenter.httpStatus( server.uid() ) );
        serverViewer.addSelectionChangedListener( event -> {
            if ( selectedServer() != null )
            {
                presenter.selectServer( selectedServer() );
            }
        } );
        serverViewer.addCheckStateListener( event -> presenter.setServerEnabled( ( (McpServerDescriptor) event.getElement() ).uid(), event.getChecked() ) );

        toolViewer = createCheckList( sashForm, "Tools of the selected server" );
        toolViewer.addCheckStateListener( event -> {
            if ( selectedServer() != null )
            {
                presenter.setToolEnabled( selectedServer(), (String) event.getElement(), event.getChecked() );
            }
        } );

        sashForm.setWeights( 1, 2 );
        sashForm.addDisposeListener( event -> presenter.unregisterView( this ) );
        presenter.registerView( this );
        return sashForm;
    }

    private static CheckboxTableViewer createCheckList( Composite parent, String title )
    {
        Group group = new Group( parent, SWT.NONE );
        group.setText( title );
        group.setLayout( new GridLayout() );
        CheckboxTableViewer viewer = CheckboxTableViewer.newCheckList( group, SWT.BORDER | SWT.FULL_SELECTION | SWT.V_SCROLL );
        viewer.getTable().setLayoutData( new GridData( SWT.FILL, SWT.FILL, true, true ) );
        viewer.setContentProvider( ArrayContentProvider.getInstance() );
        return viewer;
    }

    private void addColumn( String title, int width, Function<McpServerDescriptor, String> text )
    {
        TableViewerColumn column = new TableViewerColumn( serverViewer, SWT.NONE );
        column.getColumn().setText( title );
        column.getColumn().setWidth( width );
        column.setLabelProvider( ColumnLabelProvider.createTextProvider( server -> text.apply( (McpServerDescriptor) server ) ) );
    }

    /** @return the uid of the selected server, or null */
    private String selectedServer()
    {
        return serverViewer.getStructuredSelection().getFirstElement() instanceof McpServerDescriptor server ? server.uid() : null;
    }

    @Override
    protected void performDefaults()
    {
        super.performDefaults();
        presenter.onPerformDefaults();
    }

    void showServers( List<McpServerDescriptor> servers )
    {
        serverViewer.setInput( servers );
        servers.forEach( server -> serverViewer.setChecked( server, server.enabled() ) );
    }

    /** Updates the status column and nothing else. May be called from any thread, and after the page was closed. */
    void refreshHttpStatus()
    {
        PlatformUI.getWorkbench().getDisplay().asyncExec( () -> {
            if ( !serverViewer.getControl().isDisposed() && serverViewer.getInput() instanceof List<?> servers )
            {
                serverViewer.update( servers.toArray(), null );
            }
        } );
    }

    void showTools( List<String> tools, List<String> excludedTools )
    {
        toolViewer.setInput( tools );
        tools.forEach( tool -> toolViewer.setChecked( tool, !excludedTools.contains( tool ) ) );
    }
}
