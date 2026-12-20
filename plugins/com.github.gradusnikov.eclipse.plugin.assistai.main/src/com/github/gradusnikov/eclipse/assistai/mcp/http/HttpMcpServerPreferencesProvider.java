package com.github.gradusnikov.eclipse.assistai.mcp.http;

import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jface.preference.IPreferenceStore;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.services.McpEditorPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.services.McpEditorSettings;
import com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants;

import jakarta.inject.Singleton;

@Creatable
@Singleton
public class HttpMcpServerPreferencesProvider
{
    public HttpMcpServerPreferences get()
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();

        String hostname = preferenceStore.getString(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_HOSTNAME);
        int port = preferenceStore.getInt(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_PORT);
        String token = preferenceStore.getString(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN);
        String toolPrefix = preferenceStore.getString(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_TOOL_PREFIX);

        return new HttpMcpServerPreferences(port, hostname, token, toolPrefix);
    }

    public void save(HttpMcpServerPreferences preferences)
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();

        preferenceStore.setValue(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_HOSTNAME, preferences.hostname());
        preferenceStore.setValue(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_PORT, preferences.port());
        preferenceStore.setValue(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN, preferences.token());
        preferenceStore.setValue(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_TOOL_PREFIX, preferences.toolPrefix());
    }

    public boolean isEnabled()
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        return preferenceStore.getBoolean(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_ENABLED);
    }

    public void setEnabled(boolean enabled)
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        preferenceStore.setValue(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_ENABLED, enabled);
    }

    /**
     * @return how tools declaring a confirmation are confirmed
     */
    public ConfirmationPolicy getConfirmationPolicy()
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        return ConfirmationPolicy.parse( preferenceStore.getString( PreferenceConstants.ASSISTAI_MCP_CONFIRMATION_POLICY ) );
    }

    /**
     * @return seconds the user has to answer a confirmation
     */
    public int getConfirmationTimeoutSeconds()
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        return preferenceStore.getInt( PreferenceConstants.ASSISTAI_MCP_CONFIRMATION_TIMEOUT_SECONDS );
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
        preferenceStore.setValue( PreferenceConstants.ASSISTAI_MCP_CONFIRMATION_POLICY, policy.name() );
        preferenceStore.setValue( PreferenceConstants.ASSISTAI_MCP_CONFIRMATION_TIMEOUT_SECONDS, timeoutSeconds );
    }

    /**
     * @return what happens to the editors of files changed by MCP tools
     */
    public McpEditorSettings getEditorSettings()
    {
        return McpEditorSettings.fromPreferences();
    }

    /**
     * Stores the editor settings for files changed by MCP tools.
     *
     * @param settings the policy, the limit for {@link McpEditorPolicy#KEEP_AT_MOST_N} and
     *                 whether an edited file's editor is brought to the front
     */
    public void saveEditorSettings( McpEditorSettings settings )
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        preferenceStore.setValue( PreferenceConstants.ASSISTAI_MCP_EDITOR_POLICY, settings.policy().name() );
        preferenceStore.setValue( PreferenceConstants.ASSISTAI_MCP_EDITOR_KEEP_MAX, settings.keepMax() );
        preferenceStore.setValue( PreferenceConstants.ASSISTAI_MCP_EDITOR_BRING_TO_FRONT, settings.bringToFront() );
    }

    /**
     * @return whether long execution tools run as Eclipse jobs, shown in the Progress view
     */
    public boolean isProgressViewJobs()
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        return preferenceStore.getBoolean( PreferenceConstants.ASSISTAI_MCP_PROGRESS_VIEW_JOBS );
    }

    /**
     * @param progressViewJobs whether long execution tools run as Eclipse jobs
     */
    public void setProgressViewJobs( boolean progressViewJobs )
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        preferenceStore.setValue( PreferenceConstants.ASSISTAI_MCP_PROGRESS_VIEW_JOBS, progressViewJobs );
    }

    public void resetToDefaults()
    {
        IPreferenceStore preferenceStore = Activator.getDefault().getPreferenceStore();
        preferenceStore.setToDefault( PreferenceConstants.ASSISTAI_MCP_CONFIRMATION_POLICY );
        preferenceStore.setToDefault( PreferenceConstants.ASSISTAI_MCP_CONFIRMATION_TIMEOUT_SECONDS );
        preferenceStore.setToDefault( PreferenceConstants.ASSISTAI_MCP_EDITOR_POLICY );
        preferenceStore.setToDefault( PreferenceConstants.ASSISTAI_MCP_EDITOR_KEEP_MAX );
        preferenceStore.setToDefault( PreferenceConstants.ASSISTAI_MCP_EDITOR_BRING_TO_FRONT );
        preferenceStore.setToDefault( PreferenceConstants.ASSISTAI_MCP_PROGRESS_VIEW_JOBS );
        
        preferenceStore.setToDefault(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_HOSTNAME);
        preferenceStore.setToDefault(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_PORT);
        preferenceStore.setToDefault(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN);
        preferenceStore.setToDefault(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_ENABLED);
        preferenceStore.setToDefault(com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants.ASSISTAI_MCP_HTTP_TOOL_PREFIX);
    }

}
