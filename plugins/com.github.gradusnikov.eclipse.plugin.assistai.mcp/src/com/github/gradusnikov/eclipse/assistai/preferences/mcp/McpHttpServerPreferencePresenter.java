package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import java.util.Objects;
import java.util.UUID;

import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerPreferences;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerPreferencesProvider;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerRegistry;
import com.github.gradusnikov.eclipse.assistai.mcp.services.McpEditorSettings;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Presenter for HTTP MCP Server preferences
 */
@Creatable
@Singleton
public class McpHttpServerPreferencePresenter
{
    private final HttpMcpServerPreferencesProvider preferencesProvider;
    private final HttpMcpServerRegistry httpServerRegistry;
    private final ILog logger;

    private volatile McpHttpServerPreferencePage view;

    @Inject
    public McpHttpServerPreferencePresenter(
            HttpMcpServerPreferencesProvider preferencesProvider,
            HttpMcpServerRegistry httpServerRegistry,
            ILog logger)
    {
        Objects.requireNonNull(preferencesProvider);
        Objects.requireNonNull(httpServerRegistry);
        Objects.requireNonNull(logger);

        this.preferencesProvider = preferencesProvider;
        this.httpServerRegistry = httpServerRegistry;
        this.logger = logger;
        httpServerRegistry.addStatusListener( this::showStatus );
    }

    /**
     * Save the HTTP MCP server preferences
     *
     * @param port the port number
     * @param token the authentication token
     * @param enabled whether the server is enabled
     * @param responseFormat how tool results are represented
     */
    public void savePreferences(int port, String hostname, String token, String toolPrefix, boolean enabled, ToolResponseFormat responseFormat,
            ConfirmationPolicy confirmationPolicy, int confirmationTimeoutSeconds, McpEditorSettings editorSettings,
            boolean progressViewJobs)
    {
        HttpMcpServerPreferences preferences = new HttpMcpServerPreferences(port, hostname, token, toolPrefix);
        preferencesProvider.save(preferences);
        preferencesProvider.setEnabled(enabled);
        preferencesProvider.setResponseFormat(responseFormat);
        // Both settings are read when a confirmation is asked, by the HTTP servers and
        // the in-Eclipse chat alike, so they apply without rebuilding anything.
        preferencesProvider.saveConfirmation(confirmationPolicy, confirmationTimeoutSeconds);
        // Read at each edit, so it too applies without a restart.
        preferencesProvider.saveEditorSettings(editorSettings);
        // Read at every long tool call, so it applies to the next one.
        preferencesProvider.setProgressViewJobs(progressViewJobs);
        
        logger.info( "MCP Http server preferences updated" );
        initializeView( view );
        
        httpServerRegistry.restartLater();
        
    }

    /**
     * Generate a new authentication token
     *
     * @return the generated token
     */
    public String generateToken()
    {
        return UUID.randomUUID().toString();
    }

    /**
     * Register the view
     *
     * @param view the view to register
     */
    public void registerView(McpHttpServerPreferencePage view)
    {
        this.view = view;
        
        initializeView( view );
    }

    /** The page was closed. Does nothing if another one has been opened since. */
    public void unregisterView( McpHttpServerPreferencePage view )
    {
        if ( this.view == view )
        {
            this.view = null;
        }
    }

    private void initializeView( McpHttpServerPreferencePage view )
    {
        if ( view != null )
        {
            // initialize view
            view.updateHttpMcpPreferences( preferencesProvider.get() );
            view.updateHttpMcpEnbled( preferencesProvider.isEnabled() );
            view.updateResponseFormat( preferencesProvider.getResponseFormat() );
            view.updateConfirmation( preferencesProvider.getConfirmationPolicy(), preferencesProvider.getConfirmationTimeoutSeconds() );
            view.updateEditorSettings( preferencesProvider.getEditorSettings() );
            view.updateProgressViewJobs( preferencesProvider.isProgressViewJobs() );
            showStatus();
        }
    }

    /** Shows what the servers are doing, and leaves the settings alone: the user may be editing them. */
    private void showStatus()
    {
        McpHttpServerPreferencePage page = view;
        if ( page != null )
        {
            page.updateServerStatus( preferencesProvider.isEnabled(), httpServerRegistry.isRunning() );
            page.updateEnabledEndpoints( httpServerRegistry.listEndpoints() );
        }
    }

    /**
     * Reset to default values
     */
    public void onPerformDefaults()
    {
        // Set default values
        preferencesProvider.resetToDefaults();
        initializeView( view );
    }

    /** Stores a new token at once. The other fields may hold changes that are not applied yet, and are left alone. */
    public void onGenerateNewToken()
    {
        var old =  preferencesProvider.get();
        HttpMcpServerPreferences preferences = new HttpMcpServerPreferences(old.port(), old.hostname(), generateToken(), old.toolPrefix());
        preferencesProvider.save(preferences);
        
        logger.info( "MCP Http server preferences updated" );
        
        McpHttpServerPreferencePage page = view;
        if ( page != null )
        {
            page.updateToken( preferences.token() );
        }
    }
}
