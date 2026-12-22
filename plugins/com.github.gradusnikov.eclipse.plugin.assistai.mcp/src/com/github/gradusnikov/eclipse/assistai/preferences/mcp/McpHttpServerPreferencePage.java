package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import java.util.List;
import java.util.stream.Collectors;

import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerPreferences;
import com.github.gradusnikov.eclipse.assistai.mcp.services.McpEditorPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.services.McpEditorSettings;

/**
 * Preference page for HTTP MCP Server settings
 */
public class McpHttpServerPreferencePage extends PreferencePage implements IWorkbenchPreferencePage
{
    private UISynchronize uiSync;
    private McpHttpServerPreferencePresenter presenter;

    private Text hostnameText;
    private Text portText;
    private Text tokenText;
    private Text toolPrefixText;
    private Button enabledCheckbox;
    private Button generateTokenButton;
    private Button copyTokenButton;
    private Label statusLabel;
    private Text endpointsText;
    private Combo responseFormatCombo;
    private Combo confirmationPolicyCombo;
    private Text confirmationTimeoutText;
    private Combo editorPolicyCombo;
    private Spinner editorKeepMaxSpinner;
    private Button editorBringToFrontCheckbox;
    private Button progressViewJobsCheckbox;

    @Override
    public void init(IWorkbench workbench)
    {
        presenter = Activator.getDefault().getHttpMcpServerPreferencePresenter();

        // Get UISynchronize service
        IEclipseContext eclipseContext = workbench.getService(IEclipseContext.class);
        uiSync = eclipseContext.get(UISynchronize.class);
    }

    /** For tests: the page without the workbench's presenter. */
    void init(McpHttpServerPreferencePresenter presenter, UISynchronize uiSync)
    {
        this.presenter = presenter;
        this.uiSync = uiSync;
    }

    @Override
    protected Control createContents(Composite parent)
    {
        Composite container = new Composite(parent, SWT.NONE);
        container.setLayout(new GridLayout(1, false));

        // Server Configuration Group
        createServerConfigGroup(container);

        // Tool confirmation Group
        createConfirmationGroup(container);

        // Editors for files changed by MCP tools
        createEditorsGroup(container);

        // Long operations Group
        createLongOperationsGroup(container);

        // Server Status Group
        createServerStatusGroup(container);

        // Endpoints Group
        createEndpointsGroup(container);

        // Register with presenter and load initial data
        container.addDisposeListener(event -> presenter.unregisterView(this));
        presenter.registerView(this);

        return container;
    }

    private void createServerConfigGroup(Composite parent)
    {
        Group configGroup = new Group(parent, SWT.NONE);
        configGroup.setText("Server Configuration");
        configGroup.setLayout(new GridLayout(3, false));
        configGroup.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        // Enabled checkbox
        enabledCheckbox = new Button(configGroup, SWT.CHECK);
        enabledCheckbox.setText("Enable HTTP MCP Server");
        GridData enabledData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        enabledData.horizontalSpan = 3;
        enabledCheckbox.setLayoutData(enabledData);

        // Hostname field
        Label hostnameLabel = new Label(configGroup, SWT.NONE);
        hostnameLabel.setText("Hostname:");

        hostnameText = new Text(configGroup, SWT.BORDER);
        hostnameText.setToolTipText("The hostname or IP address the server will bind to");
        GridData hostnameData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        hostnameData.horizontalSpan = 2;
        hostnameText.setLayoutData(hostnameData);

        // Port field
        Label portLabel = new Label(configGroup, SWT.NONE);
        portLabel.setText("Port:");

        portText = new Text(configGroup, SWT.BORDER);
        portText.setToolTipText("The port number the server will listen on");
        GridData portData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        portData.horizontalSpan = 2;
        portText.setLayoutData(portData);

        // Auth token field
        Label tokenLabel = new Label(configGroup, SWT.NONE);
        tokenLabel.setText("Auth Token:");

        tokenText = new Text(configGroup, SWT.BORDER);
        tokenText.setToolTipText("Authentication token for securing the MCP server");
        tokenText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        // Token buttons container
        Composite tokenButtonsComposite = new Composite(configGroup, SWT.NONE);
        tokenButtonsComposite.setLayout(new GridLayout(2, true));
        tokenButtonsComposite.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));

        generateTokenButton = new Button(tokenButtonsComposite, SWT.PUSH);
        generateTokenButton.setText("Generate");
        generateTokenButton.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        generateTokenButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                presenter.onGenerateNewToken();
            }
        });

        copyTokenButton = new Button(tokenButtonsComposite, SWT.PUSH);
        copyTokenButton.setText("Copy");
        copyTokenButton.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        copyTokenButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                String token = tokenText.getText();
                if (!token.isEmpty())
                {
                    Clipboard clipboard = new Clipboard(getShell().getDisplay());
                    try
                    {
                        clipboard.setContents(
                            new Object[] { token },
                            new Transfer[] { TextTransfer.getInstance() });
                        MessageDialog.openInformation(getShell(), "Success", "Token copied to clipboard");
                    }
                    finally
                    {
                        clipboard.dispose();
                    }
                }
            }
        });

        // Tool Prefix field
        Label toolPrefixLabel = new Label(configGroup, SWT.NONE);
        toolPrefixLabel.setText("Tool Prefix:");

        toolPrefixText = new Text(configGroup, SWT.BORDER);
        toolPrefixText.setToolTipText("Optional prefix prepended to all tool names (e.g. 'tor_' makes 'listProjects' become 'tor_listProjects')");
        GridData toolPrefixData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        toolPrefixData.horizontalSpan = 2;
        toolPrefixText.setLayoutData(toolPrefixData);

        // Response format field
        Label responseFormatLabel = new Label(configGroup, SWT.NONE);
        responseFormatLabel.setText("Tool Results:");

        responseFormatCombo = new Combo(configGroup, SWT.DROP_DOWN | SWT.READ_ONLY);
        for (ToolResponseFormat format : ToolResponseFormat.values())
        {
            responseFormatCombo.add(format.displayName());
        }
        responseFormatCombo.setToolTipText("What external agents receive from tools with a structured result.\n"
                + "Plain: text and the same data as structured content.\n"
                + "JSON: structured content without the text.\n"
                + "Both: as Plain, and the tool list also describes the structured content (output schema).\n"
                + "The chat uses the setting of its model instead.");
        GridData responseFormatData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        responseFormatData.horizontalSpan = 2;
        responseFormatCombo.setLayoutData(responseFormatData);
    }

    private void createConfirmationGroup(Composite parent)
    {
        Group group = new Group(parent, SWT.NONE);
        group.setText("Tool Confirmation");
        group.setLayout(new GridLayout(2, false));
        group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        Label policyLabel = new Label(group, SWT.NONE);
        policyLabel.setText("Confirm destructive tools:");

        confirmationPolicyCombo = new Combo(group, SWT.DROP_DOWN | SWT.READ_ONLY);
        for (ConfirmationPolicy policy : ConfirmationPolicy.values())
        {
            confirmationPolicyCombo.add(policy.label());
        }
        confirmationPolicyCombo.setToolTipText("Tools such as deleteFile or gitPush ask the user before they run, through MCP "
                + "elicitation, when the client supports it. Applies to the HTTP servers and the AssistAI chat.");
        confirmationPolicyCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        Label timeoutLabel = new Label(group, SWT.NONE);
        timeoutLabel.setText("Answer timeout (seconds):");

        confirmationTimeoutText = new Text(group, SWT.BORDER);
        confirmationTimeoutText.setToolTipText("How long the user has to answer a confirmation before the tool call is refused");
        confirmationTimeoutText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
    }

    private void createEditorsGroup(Composite parent)
    {
        final String savedFirst = "Every MCP edit is saved to disk before any editor opens, so closing an editor, "
                + "or not opening one, never loses a change.";

        Group group = new Group(parent, SWT.NONE);
        group.setText("Editors");
        group.setLayout(new GridLayout(2, false));
        group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        Label policyLabel = new Label(group, SWT.NONE);
        policyLabel.setText("Editors for files changed by MCP tools:");

        editorPolicyCombo = new Combo(group, SWT.DROP_DOWN | SWT.READ_ONLY);
        for (McpEditorPolicy policy : McpEditorPolicy.values())
        {
            editorPolicyCombo.add(policy.label());
        }
        editorPolicyCombo.setToolTipText(savedFirst + "\n\n"
                + "Keep open: every edited file opens in an editor that stays open.\n"
                + "Keep at most N open: editors opened by MCP tools beyond the maximum are closed, oldest first.\n"
                + "Only update editors that are already open: no editor is opened; an open one is refreshed and "
                + "scrolled to the change.\n\n"
                + "Editors you opened yourself, and editors with unsaved changes or pinned, are never closed.");
        editorPolicyCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        editorPolicyCombo.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                updateEditorKeepMaxEnablement();
            }
        });

        Label keepMaxLabel = new Label(group, SWT.NONE);
        keepMaxLabel.setText("Maximum editors kept open:");

        editorKeepMaxSpinner = new Spinner(group, SWT.BORDER);
        editorKeepMaxSpinner.setMinimum(McpEditorSettings.MIN_KEEP_MAX);
        editorKeepMaxSpinner.setMaximum(McpEditorSettings.MAX_KEEP_MAX);
        editorKeepMaxSpinner.setToolTipText("How many editors opened by MCP tools stay open with 'Keep at most N open'. "
                + savedFirst + " Editors you opened yourself, and editors with unsaved changes or pinned, are never "
                + "closed and do not count.");
        editorKeepMaxSpinner.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));

        editorBringToFrontCheckbox = new Button(group, SWT.CHECK);
        editorBringToFrontCheckbox.setText("Bring edited files to front");
        editorBringToFrontCheckbox.setToolTipText("Activate the editor of each edited file. When off, the change is "
                + "shown without taking the focus from what you are working on. Formatting a non-Java file still "
                + "activates its editor for the moment the editor's Format command runs.");
        GridData bringToFrontData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        bringToFrontData.horizontalSpan = 2;
        editorBringToFrontCheckbox.setLayoutData(bringToFrontData);
    }

    private McpEditorPolicy selectedEditorPolicy()
    {
        int index = editorPolicyCombo.getSelectionIndex();
        return index < 0 ? McpEditorPolicy.defaultPolicy() : McpEditorPolicy.values()[index];
    }

    private void updateEditorKeepMaxEnablement()
    {
        editorKeepMaxSpinner.setEnabled(selectedEditorPolicy() == McpEditorPolicy.KEEP_AT_MOST_N);
    }

    private void createLongOperationsGroup(Composite parent)
    {
        Group group = new Group(parent, SWT.NONE);
        group.setText("Long Operations");
        group.setLayout(new GridLayout(1, false));
        group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        progressViewJobsCheckbox = new Button(group, SWT.CHECK);
        progressViewJobsCheckbox.setText("Show long MCP operations in the Progress view");
        progressViewJobsCheckbox.setToolTipText("Long running tools such as builds and test runs then run as Eclipse jobs: "
                + "they show in the Progress view with their progress and a Cancel button. Applies to the next tool call.");
        progressViewJobsCheckbox.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
    }

    private void createServerStatusGroup(Composite parent)
    {
        Group statusGroup = new Group(parent, SWT.NONE);
        statusGroup.setText("Server Status");
        statusGroup.setLayout(new GridLayout(1, false));
        statusGroup.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        statusLabel = new Label(statusGroup, SWT.NONE);
        statusLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
    }

    private void createEndpointsGroup(Composite parent)
    {
        Group endpointsGroup = new Group(parent, SWT.NONE);
        endpointsGroup.setText("Enabled Endpoints");
        endpointsGroup.setLayout(new GridLayout(1, false));
        endpointsGroup.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        endpointsText = new Text(endpointsGroup, SWT.BORDER | SWT.MULTI | SWT.READ_ONLY | SWT.V_SCROLL | SWT.WRAP);
        endpointsText.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        endpointsText.setToolTipText("Available Http MCP endpoints.");
    }


    /**
     * Changes the widgets on the UI thread, unless the page was closed by then: OK saves the
     * settings, shows them, and closes the page before the update is run.
     */
    private void update( Runnable change )
    {
        uiSync.asyncExec(() ->
        {
            if ( !statusLabel.isDisposed() )
            {
                change.run();
            }
        });
    }

    /**
     * Update the server status display
     *
     * @param enabled whether the server is turned on
     * @param isRunning whether it can be reached. It may be turned on and not run: while it
     *            restarts, or if its port is taken
     */
    public void updateServerStatus( boolean enabled, boolean isRunning )
    {
        update( () -> statusLabel.setText( isRunning ? "HTTP Server is running"
                : enabled ? "HTTP Server is not running. If it does not start, see the Error Log."
                : "HTTP Server is disabled" ) );
    }
    public void updateEnabledEndpoints( List<String> endpoints )
    {
        update( () -> endpointsText.setText( endpoints.stream().collect( Collectors.joining("\n") ) ) );
    }

    @Override
    protected void performApply()
    {
        if (validateInput())
        {
            savePreferences();
            super.performApply();
        }
    }

    @Override
    public boolean performOk()
    {
        if (validateInput())
        {
            savePreferences();
            return super.performOk();
        }
        return false;
    }

    private boolean validateInput()
    {
        // Validate port
        try
        {
            int port = Integer.parseInt(portText.getText().trim());
            if (port < 1 || port > 65535)
            {
                showError("Port must be between 1 and 65535");
                return false;
            }
        }
        catch (NumberFormatException e)
        {
            showError("Port must be a valid number");
            return false;
        }

        try
        {
            int timeout = Integer.parseInt(confirmationTimeoutText.getText().trim());
            if (timeout < 1 || timeout > ConfirmationGate.MAX_TIMEOUT_SECONDS)
            {
                showError("Confirmation timeout must be between 1 and " + ConfirmationGate.MAX_TIMEOUT_SECONDS + " seconds");
                return false;
            }
        }
        catch (NumberFormatException e)
        {
            showError("Confirmation timeout must be a valid number");
            return false;
        }

        // Validate hostname
        String hostname = hostnameText.getText().trim();
        if (hostname.isEmpty())
        {
            showError("Hostname cannot be empty");
            return false;
        }

        return true;
    }

    private void savePreferences()
    {
        int port = Integer.parseInt(portText.getText().trim());
        String hostname = hostnameText.getText().trim();
        String token = tokenText.getText().trim();
        String toolPrefix = toolPrefixText.getText().trim();
        boolean enabled = enabledCheckbox.getSelection();
        int policyIndex = confirmationPolicyCombo.getSelectionIndex();
        ConfirmationPolicy policy = policyIndex < 0 ? ConfirmationPolicy.defaultPolicy() : ConfirmationPolicy.values()[policyIndex];
        int confirmationTimeout = Integer.parseInt(confirmationTimeoutText.getText().trim());
        McpEditorSettings editorSettings = new McpEditorSettings(selectedEditorPolicy(),
                editorKeepMaxSpinner.getSelection(), editorBringToFrontCheckbox.getSelection());

        int formatIndex = responseFormatCombo.getSelectionIndex();
        ToolResponseFormat responseFormat = formatIndex < 0 ? ToolResponseFormat.PLAIN : ToolResponseFormat.values()[formatIndex];
        boolean progressViewJobs = progressViewJobsCheckbox.getSelection();

        presenter.savePreferences(port, hostname, token, toolPrefix, enabled, responseFormat, policy, confirmationTimeout, editorSettings, progressViewJobs);
    }

    @Override
    protected void performDefaults()
    {
        super.performDefaults();
        presenter.onPerformDefaults();
    }

    private void showError(String message)
    {
        MessageDialog.openError(getShell(), "Error", message);
    }

    public void updateHttpMcpPreferences( HttpMcpServerPreferences prefs )
    {
        update(() ->
        {
            hostnameText.setText(prefs.hostname() );
            portText.setText(Integer.toString( prefs.port() ));
            tokenText.setText(prefs.token());
            toolPrefixText.setText( prefs.toolPrefix() != null ? prefs.toolPrefix() : "" );
        });
    }

    public void updateToken( String token )
    {
        update( () -> tokenText.setText( token ) );
    }

    public void updateConfirmation( ConfirmationPolicy policy, int timeoutSeconds )
    {
        update(() -> {
            confirmationPolicyCombo.select( policy.ordinal() );
            confirmationTimeoutText.setText( Integer.toString( timeoutSeconds ) );
        } );
    }

    public void updateResponseFormat( ToolResponseFormat format )
    {
        update(() -> {
            responseFormatCombo.select( format.ordinal() );
        } );
    }

    public void updateEditorSettings( McpEditorSettings settings )
    {
        update(() -> {
            editorPolicyCombo.select( settings.policy().ordinal() );
            editorKeepMaxSpinner.setSelection( settings.keepMax() );
            editorBringToFrontCheckbox.setSelection( settings.bringToFront() );
            updateEditorKeepMaxEnablement();
        } );
    }

    public void updateProgressViewJobs( boolean progressViewJobs )
    {
        update(() -> {
            progressViewJobsCheckbox.setSelection( progressViewJobs );
        } );
    }

    public void updateHttpMcpEnbled( boolean enabled )
    {
        update(() -> {
            enabledCheckbox.setSelection( enabled );
        } );
        
    }
}
