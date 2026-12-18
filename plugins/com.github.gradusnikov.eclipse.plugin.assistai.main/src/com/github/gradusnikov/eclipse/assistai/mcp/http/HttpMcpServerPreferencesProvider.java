package com.github.gradusnikov.eclipse.assistai.mcp.http;

import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jface.preference.IPreferenceStore;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;

import jakarta.inject.Singleton;

@Creatable
@Singleton
public class HttpMcpServerPreferencesProvider
{
    public HttpMcpServerPreferences get()
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();

        String hostname = preferenceStore.getString(McpPreferenceConstants.ASSISTAI_MCP_HTTP_HOSTNAME);
        int port = preferenceStore.getInt(McpPreferenceConstants.ASSISTAI_MCP_HTTP_PORT);
        String token = preferenceStore.getString(McpPreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN);
        String toolPrefix = preferenceStore.getString(McpPreferenceConstants.ASSISTAI_MCP_HTTP_TOOL_PREFIX);

        return new HttpMcpServerPreferences(port, hostname, token, toolPrefix);
    }

    public void save(HttpMcpServerPreferences preferences)
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();

        preferenceStore.setValue(McpPreferenceConstants.ASSISTAI_MCP_HTTP_HOSTNAME, preferences.hostname());
        preferenceStore.setValue(McpPreferenceConstants.ASSISTAI_MCP_HTTP_PORT, preferences.port());
        preferenceStore.setValue(McpPreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN, preferences.token());
        preferenceStore.setValue(McpPreferenceConstants.ASSISTAI_MCP_HTTP_TOOL_PREFIX, preferences.toolPrefix());
    }

    public boolean isEnabled()
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        return preferenceStore.getBoolean(McpPreferenceConstants.ASSISTAI_MCP_HTTP_ENABLED);
    }

    public void setEnabled(boolean enabled)
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        preferenceStore.setValue(McpPreferenceConstants.ASSISTAI_MCP_HTTP_ENABLED, enabled);
    }

    /**
     * @return how the HTTP servers represent tool results
     */
    public ToolResponseFormat getResponseFormat()
    {
        return ToolResponseFormat.parse( Activator.getDefault().getPreferenceStore().getString( McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT ) );
    }

    public void setResponseFormat( ToolResponseFormat format )
    {
        Activator.getDefault().getPreferenceStore().setValue( McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT, format.name() );
    }

    /**
     * @return how tools declaring a confirmation are confirmed
     */
    public ConfirmationPolicy getConfirmationPolicy()
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        return ConfirmationPolicy.parse( preferenceStore.getString( McpPreferenceConstants.ASSISTAI_MCP_CONFIRMATION_POLICY ) );
    }

    /**
     * @return seconds the user has to answer a confirmation
     */
    public int getConfirmationTimeoutSeconds()
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        return preferenceStore.getInt( McpPreferenceConstants.ASSISTAI_MCP_CONFIRMATION_TIMEOUT_SECONDS );
    }

    /**
     * Stores the confirmation settings.
     *
     * @param policy         how tools declaring a confirmation are confirmed
     * @param timeoutSeconds seconds the user has to answer a confirmation
     */
    public void saveConfirmation( ConfirmationPolicy policy, int timeoutSeconds )
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        preferenceStore.setValue( McpPreferenceConstants.ASSISTAI_MCP_CONFIRMATION_POLICY, policy.name() );
        preferenceStore.setValue( McpPreferenceConstants.ASSISTAI_MCP_CONFIRMATION_TIMEOUT_SECONDS, timeoutSeconds );
    }

    public void resetToDefaults()
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        preferenceStore.setToDefault( McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT );
        preferenceStore.setToDefault( McpPreferenceConstants.ASSISTAI_MCP_CONFIRMATION_POLICY );
        preferenceStore.setToDefault( McpPreferenceConstants.ASSISTAI_MCP_CONFIRMATION_TIMEOUT_SECONDS );
        
        preferenceStore.setToDefault(McpPreferenceConstants.ASSISTAI_MCP_HTTP_HOSTNAME);
        preferenceStore.setToDefault(McpPreferenceConstants.ASSISTAI_MCP_HTTP_PORT);
        preferenceStore.setToDefault(McpPreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN);
        preferenceStore.setToDefault(McpPreferenceConstants.ASSISTAI_MCP_HTTP_ENABLED);
        preferenceStore.setToDefault(McpPreferenceConstants.ASSISTAI_MCP_HTTP_TOOL_PREFIX);
    }

}
