package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import java.util.UUID;

import org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer;
import org.eclipse.jface.preference.IPreferenceStore;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptorUtilities;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.services.McpEditorSettings;

/**
 * The default preferences of the MCP server.
 */
public class McpPreferenceInitializer extends AbstractPreferenceInitializer
{
    @Override
    public void initializeDefaultPreferences()
    {
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        McpServerRepository mcpServerRepository = Activator.getDefault().make( McpServerRepository.class );

        var descriptors = mcpServerRepository.listBuiltInServers();
        
        String mcpServersJson = McpServerDescriptorUtilities.toJson( descriptors );
        store.setDefault(McpPreferenceConstants.ASSISTAI_DEFINED_MCP_SERVERS, mcpServersJson);

        // Initialize HTTP MCP Server defaults
        store.setDefault(McpPreferenceConstants.ASSISTAI_MCP_HTTP_HOSTNAME, "localhost");
        store.setDefault(McpPreferenceConstants.ASSISTAI_MCP_HTTP_PORT, 8080);
        store.setDefault(McpPreferenceConstants.ASSISTAI_MCP_HTTP_ENABLED, false);
        store.setDefault(McpPreferenceConstants.ASSISTAI_MCP_CONFIRMATION_POLICY, ConfirmationPolicy.defaultPolicy().name());
        store.setDefault(McpPreferenceConstants.ASSISTAI_MCP_CONFIRMATION_TIMEOUT_SECONDS, ConfirmationGate.DEFAULT_TIMEOUT_SECONDS);
        // Generate auth token once and persist it — using setDefault(randomUUID) would
        // produce a new token on every Eclipse restart since defaults are not persisted.
        initializeAuthToken( store );
        store.setDefault(McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT, ToolResponseFormat.PLAIN.name());

        McpEditorSettings editorDefaults = McpEditorSettings.defaults();
        store.setDefault(McpPreferenceConstants.ASSISTAI_MCP_EDITOR_POLICY, editorDefaults.policy().name());
        store.setDefault(McpPreferenceConstants.ASSISTAI_MCP_EDITOR_KEEP_MAX, editorDefaults.keepMax());
        store.setDefault(McpPreferenceConstants.ASSISTAI_MCP_EDITOR_BRING_TO_FRONT, editorDefaults.bringToFront());
        store.setDefault(McpPreferenceConstants.ASSISTAI_MCP_PROGRESS_VIEW_JOBS, false);

        // AI Ignore defaults
        store.setDefault(McpPreferenceConstants.ASSISTAI_IGNORE_FILENAME, ".aiignore");
        store.setDefault(McpPreferenceConstants.ASSISTAI_GLOBAL_EXCLUDE_PATTERNS, "*.pem\n*.key\n*.env\n.env.*\ncredentials.json\nsecrets.properties");

        // Memory store defaults
        store.setDefault(McpPreferenceConstants.ASSISTAI_MEMORY_STORE_PROJECT, "");
    }

    /**
     * Generates the HTTP MCP server authentication token exactly once and persists it.
     * <p>
     * Generation is guarded by a one-time marker rather than a "token is blank" check.
     * This lets a user intentionally clear the token (to run the server without bearer
     * authentication) without it being regenerated on the next startup. A token that was
     * already stored by a version predating the marker is preserved, so upgrading does
     * not silently change an existing user's token.
     */
    static void initializeAuthToken( IPreferenceStore store )
    {
        if ( store.getBoolean( McpPreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN_INITIALIZED ) )
        {
            return;
        }
        if ( store.getString( McpPreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN ).isBlank() )
        {
            store.setValue( McpPreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN, UUID.randomUUID().toString() );
        }
        store.setValue( McpPreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN_INITIALIZED, true );
    }
}
