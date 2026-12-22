package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.CheckboxTableViewer;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

import com.github.gradusnikov.eclipse.assistai.chat.ChatPlugin;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.EnvironmentVariable;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor.Status;

/**
 * Preference page for the MCP servers the user adds for the chat.
 */
public class ExternalMcpServersPage extends PreferencePage implements IWorkbenchPreferencePage
{
    private UISynchronize               uiSync;

    private ExternalMcpServersPresenter presenter;

    private CheckboxTableViewer         serverViewer;

    private Button                      removeButton;

    private Text                        nameText;

    private Text                        commandText;

    private TableViewer                 envViewer;

    private Button                      addEnvButton;

    private Button                      editEnvButton;

    private Button                      removeEnvButton;

    /**
     * What was last found out, by the very settings it was found out for: a status that
     * arrives after its server was edited or toggled does not match the row any more.
     */
    private Map<McpServerDescriptor, Status> status = Map.of();

    private List<EnvironmentVariable>   environment = new ArrayList<>();

    /** The server whose details are shown, or null while a new one is being added. */
    private McpServerDescriptor         shownServer;

    /** Whether the fields can be used: a server is selected, or Add was pressed. */
    private boolean                     editing;

    public ExternalMcpServersPage()
    {
        setDescription( "Other MCP servers whose tools the chat may use. External agents do not see them." );
        noDefaultButton();
    }

    @Override
    public void init( IWorkbench workbench )
    {
        init( ChatPlugin.getDefault().getExternalMcpServersPresenter(), workbench.getService( IEclipseContext.class ).get( UISynchronize.class ) );
    }

    void init( ExternalMcpServersPresenter presenter, UISynchronize uiSync )
    {
        this.presenter = presenter;
        this.uiSync = uiSync;
    }

    @Override
    protected Control createContents( Composite parent )
    {
        SashForm sashForm = new SashForm( parent, SWT.VERTICAL );
        sashForm.setLayoutData( new GridData( GridData.FILL_BOTH ) );
        createServerList( sashForm );
        createDetails( sashForm );
        sashForm.setWeights( 1, 2 );

        showDetails( null, false );
        sashForm.addDisposeListener( event -> presenter.unregisterView( this ) );
        presenter.registerView( this );
        return sashForm;
    }

    private void createServerList( Composite parent )
    {
        Composite composite = new Composite( parent, SWT.NONE );
        composite.setLayout( new GridLayout( 2, false ) );

        serverViewer = CheckboxTableViewer.newCheckList( composite, SWT.BORDER | SWT.FULL_SELECTION );
        serverViewer.getTable().setLayoutData( new GridData( SWT.FILL, SWT.FILL, true, true ) );
        serverViewer.getTable().setHeaderVisible( true );
        serverViewer.setContentProvider( ArrayContentProvider.getInstance() );
        addColumn( serverViewer, "Name", 245, server -> ( (McpServerDescriptor) server ).name() );
        addColumn( serverViewer, "Status", 120, server -> status.containsKey( server ) ? status.get( server ).name() : "" );
        serverViewer.addPostSelectionChangedListener( event -> {
            if ( selectedServer() != null )
            {
                showDetails( selectedServer(), true );
            }
        } );
        serverViewer.addCheckStateListener(
                event -> presenter.setServerEnabled( ( (McpServerDescriptor) event.getElement() ).uid(), event.getChecked() ) );

        Composite buttons = createButtons( composite );
        addButton( buttons, "Add", () -> {
            serverViewer.setSelection( StructuredSelection.EMPTY );
            showDetails( null, true );
            nameText.setFocus();
        } );
        removeButton = addButton( buttons, "Remove", () -> {
            McpServerDescriptor selected = selectedServer();
            if ( selected != null )
            {
                showDetails( null, false );
                presenter.removeServer( selected );
            }
        } );
    }

    private void createDetails( Composite parent )
    {
        Group group = new Group( parent, SWT.NONE );
        group.setText( "Server Details" );
        group.setLayout( new GridLayout( 2, false ) );

        nameText = addText( group, "Name:", "Letters, numbers, underscores and hyphens. Names must be unique." );
        commandText = addText( group, "Command:", "Starts the server. Example: npx -y @modelcontextprotocol/server-everything dir" );

        Label label = new Label( group, SWT.NONE );
        label.setText( "Environment variables:" );
        label.setLayoutData( new GridData( SWT.LEFT, SWT.CENTER, false, false, 2, 1 ) );

        envViewer = new TableViewer( group, SWT.BORDER | SWT.FULL_SELECTION | SWT.V_SCROLL );
        envViewer.getTable().setLayoutData( new GridData( SWT.FILL, SWT.FILL, true, true ) );
        envViewer.getTable().setHeaderVisible( true );
        envViewer.setContentProvider( ArrayContentProvider.getInstance() );
        addColumn( envViewer, "Name", 150, variable -> ( (EnvironmentVariable) variable ).name() );
        addColumn( envViewer, "Value", 250, variable -> ( (EnvironmentVariable) variable ).value() );

        Composite buttons = createButtons( group );
        addEnvButton = addButton( buttons, "Add", () -> editVariable( -1 ) );
        editEnvButton = addButton( buttons, "Edit", () -> {
            if ( envViewer.getTable().getSelectionIndex() >= 0 )
            {
                editVariable( envViewer.getTable().getSelectionIndex() );
            }
        } );
        removeEnvButton = addButton( buttons, "Remove", () -> {
            if ( envViewer.getTable().getSelectionIndex() >= 0 )
            {
                environment.remove( envViewer.getTable().getSelectionIndex() );
                envViewer.refresh();
            }
        } );
    }

    private static Composite createButtons( Composite parent )
    {
        Composite buttons = new Composite( parent, SWT.NONE );
        buttons.setLayout( new GridLayout() );
        buttons.setLayoutData( new GridData( SWT.FILL, SWT.TOP, false, false ) );
        return buttons;
    }

    private static Button addButton( Composite parent, String text, Runnable action )
    {
        Button button = new Button( parent, SWT.PUSH );
        button.setText( text );
        button.setLayoutData( new GridData( SWT.FILL, SWT.CENTER, true, false ) );
        button.addListener( SWT.Selection, event -> action.run() );
        return button;
    }

    private static Text addText( Composite parent, String labelText, String toolTip )
    {
        Label label = new Label( parent, SWT.NONE );
        label.setText( labelText );
        Text text = new Text( parent, SWT.BORDER );
        text.setToolTipText( toolTip );
        text.setLayoutData( new GridData( SWT.FILL, SWT.CENTER, true, false ) );
        return text;
    }

    private static void addColumn( TableViewer viewer, String title, int width, java.util.function.Function<Object, String> text )
    {
        TableViewerColumn column = new TableViewerColumn( viewer, SWT.NONE );
        column.getColumn().setText( title );
        column.getColumn().setWidth( width );
        column.setLabelProvider( ColumnLabelProvider.createTextProvider( text ) );
    }

    /** @param index the variable to edit, or -1 to add one */
    private void editVariable( int index )
    {
        EnvironmentVariable current = index < 0 ? new EnvironmentVariable( "", "" ) : environment.get( index );
        EnvironmentVariableDialog dialog = new EnvironmentVariableDialog( getShell(), current );
        if ( dialog.open() != Window.OK )
        {
            return;
        }
        if ( index < 0 )
        {
            environment.add( dialog.variable() );
        }
        else
        {
            environment.set( index, dialog.variable() );
        }
        envViewer.refresh();
    }

    private McpServerDescriptor selectedServer()
    {
        return serverViewer.getStructuredSelection().getFirstElement() instanceof McpServerDescriptor server ? server : null;
    }

    /**
     * @param server the server to show, or null to empty the fields
     * @param edit   whether the fields can be used
     */
    private void showDetails( McpServerDescriptor server, boolean edit )
    {
        shownServer = server;
        editing = edit;
        nameText.setText( server == null ? "" : server.name() );
        commandText.setText( server == null ? "" : server.command() );
        environment = new ArrayList<>( server == null ? List.of() : server.environmentVariables() );
        envViewer.setInput( environment );
        for ( Control control : new Control[] { nameText, commandText, envViewer.getTable(), addEnvButton, editEnvButton, removeEnvButton } )
        {
            control.setEnabled( edit );
        }
        removeButton.setEnabled( server != null );
    }

    /**
     * Saves the server being added or edited. "Apply" ends here as well, so both ways of
     * leaving the page keep what was typed.
     */
    @Override
    public boolean performOk()
    {
        return saveDetails() && super.performOk();
    }

    /** @return false if the details are not valid and the user has to correct them */
    private boolean saveDetails()
    {
        String name = nameText.getText().trim();
        String command = commandText.getText().trim();
        if ( !editing || !detailsChanged( name, command ) )
        {
            return true;
        }
        if ( !name.matches( "[a-zA-Z0-9_-]+" ) )
        {
            showError( name.isEmpty() ? "Server name cannot be empty"
                    : "Server name can only contain letters, numbers, underscores and hyphens" );
            return false;
        }
        if ( command.isEmpty() )
        {
            showError( "Command cannot be empty" );
            return false;
        }
        if ( !presenter.saveServer( shownServer == null ? null : shownServer.uid(), name, command, List.copyOf( environment ) ) )
        {
            return false;
        }
        serverViewer.setSelection( StructuredSelection.EMPTY );
        showDetails( null, false );
        return true;
    }

    private boolean detailsChanged( String name, String command )
    {
        if ( shownServer == null )
        {
            return !name.isEmpty() || !command.isEmpty() || !environment.isEmpty();
        }
        return !name.equals( shownServer.name() ) || !command.equals( shownServer.command() ) || !environment.equals( shownServer.environmentVariables() );
    }

    /** Shows the servers and keeps the selection. */
    void showServers( List<McpServerDescriptor> servers )
    {
        uiSync.asyncExec( () -> {
            if ( serverViewer.getControl().isDisposed() )
            {
                return;
            }
            McpServerDescriptor selected = selectedServer();
            serverViewer.setInput( servers );
            servers.forEach( server -> serverViewer.setChecked( server, server.enabled() ) );
            servers.stream().filter( server -> selected != null && server.uid().equals( selected.uid() ) ).findFirst()
                    .ifPresent( server -> serverViewer.getTable().setSelection( servers.indexOf( server ) ) );
        } );
    }

    /**
     * Updates the status column and nothing else. May be called from any thread, and after
     * the page was closed: the servers restart in the background and report when they are
     * done.
     */
    void showStatus( Map<McpServerDescriptor, Status> found )
    {
        uiSync.asyncExec( () -> {
            if ( serverViewer.getControl().isDisposed() )
            {
                return;
            }
            status = found;
            // Before the servers are shown there is nothing to update, and the column then reads the field.
            if ( serverViewer.getInput() instanceof List<?> servers )
            {
                serverViewer.update( servers.toArray(), null );
            }
        } );
    }

    void showError( String message )
    {
        MessageDialog.openError( getShell(), "Error", message );
    }

    private static final class EnvironmentVariableDialog extends Dialog
    {
        private EnvironmentVariable variable;
        private Text                name;
        private Text                value;

        EnvironmentVariableDialog( Shell parent, EnvironmentVariable variable )
        {
            super( parent );
            this.variable = variable;
        }

        @Override
        protected void configureShell( Shell shell )
        {
            super.configureShell( shell );
            shell.setText( "Environment Variable" );
        }

        @Override
        protected boolean isResizable()
        {
            return true;
        }

        @Override
        protected Control createDialogArea( Composite parent )
        {
            Composite container = (Composite) super.createDialogArea( parent );
            container.setLayout( new GridLayout( 2, false ) );
            name = addText( container, "Name:", null );
            name.setText( variable.name() );
            value = addText( container, "Value:", null );
            value.setText( variable.value() );
            ( (GridData) name.getLayoutData() ).widthHint = convertWidthInCharsToPixels( 50 );
            return container;
        }

        @Override
        protected void okPressed()
        {
            variable = new EnvironmentVariable( name.getText(), value.getText() );
            super.okPressed();
        }

        EnvironmentVariable variable()
        {
            return variable;
        }
    }
}
