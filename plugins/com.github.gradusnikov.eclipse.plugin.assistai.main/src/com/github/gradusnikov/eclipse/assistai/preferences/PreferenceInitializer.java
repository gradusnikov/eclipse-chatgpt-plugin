package com.github.gradusnikov.eclipse.assistai.preferences;

import org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jface.preference.IPreferenceStore;

import java.util.UUID;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.services.McpEditorSettings;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptor;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptorRepository;
import com.github.gradusnikov.eclipse.assistai.models.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpServerDescriptorUtilities;
import com.github.gradusnikov.eclipse.assistai.prompt.PromptLoader;
import com.github.gradusnikov.eclipse.assistai.prompt.Prompts;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Class used to initialize default preference values.
 */
@Creatable
@Singleton
public class PreferenceInitializer extends AbstractPreferenceInitializer
{
    @Inject
    private ModelApiDescriptorRepository modelApiDescriptorRepository;
    
    private McpServerRepository mcpServerRepository;
    
    public void init()
    {
        modelApiDescriptorRepository = Activator.getDefault().getModelApiDescriptorRepository();
        mcpServerRepository = Activator.getDefault().make( McpServerRepository.class );
    }
    
    public void initializeDefaultPreferences()
    {
        init();
        
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();

        ModelApiDescriptor gpt4 = new ModelApiDescriptor( "5e8d3a9f-c5e2-4c1d-9f3b-a7e6b4d2c1e0", "openai", "https://api.openai.com/v1/responses", "", 10, 30, "gpt-5.5", ModelApiDescriptor.TEMPERATURE_NOT_SUPPORTED, true, true, ToolResponseFormat.PLAIN );
        ModelApiDescriptor claude = new ModelApiDescriptor( "8d099c40-5a01-483b-878f-bfed8c0d1bbf", "claude", "https://api.anthropic.com/v1/messages", "", 10, 30, "claude-opus-4-7", ModelApiDescriptor.TEMPERATURE_NOT_SUPPORTED, true, true, ToolResponseFormat.PLAIN );
        ModelApiDescriptor groq = new ModelApiDescriptor( "9c4d7e8f-a1b2-3c4d-5e6f-7a8b9c0d1e2f", "groq", "https://api.groq.com/openai/v1/chat/completions", "", 10, 30, "groq/compound", ModelApiDescriptor.TEMPERATURE_NOT_SUPPORTED, false, true, ToolResponseFormat.PLAIN );
        ModelApiDescriptor deepseek = new ModelApiDescriptor( "4e28814b-d7cd-42f5-bd3e-0df577a3d2c4", "deepseek", "https://api.deepseek.com/chat/completions", "", 10, 30, "deepseek-chat", 7, false, true, ToolResponseFormat.PLAIN );
        ModelApiDescriptor gemini = new ModelApiDescriptor( "15742962-271f-4ffb-80aa-58224631015a", "gemini", "https://generativelanguage.googleapis.com/v1beta", "", 10, 30, "gemini-3-flash-preview", 7, true, true, ToolResponseFormat.PLAIN );
        ModelApiDescriptor grok = new ModelApiDescriptor( "8c7a9874-02c2-4ac3-aaec-051860da3c02", "grok", "https://api.x.ai/v1/chat/completions", "", 10, 30, "grok-code-fast", ModelApiDescriptor.TEMPERATURE_NOT_SUPPORTED, true, true, ToolResponseFormat.PLAIN );
        
        modelApiDescriptorRepository.initializeDefaultDescriptors( gpt4, claude, groq, deepseek, gemini, grok );
        modelApiDescriptorRepository.initializeDefaultDescriptorInUse( gpt4 );
        
        var descriptors = mcpServerRepository.listBuiltInServers();
        
        String mcpServersJson = McpServerDescriptorUtilities.toJson( descriptors );
        store.setDefault(PreferenceConstants.ASSISTAI_DEFINED_MCP_SERVERS, mcpServersJson);

        // Initialize HTTP MCP Server defaults
        store.setDefault(PreferenceConstants.ASSISTAI_MCP_HTTP_HOSTNAME, "localhost");
        store.setDefault(PreferenceConstants.ASSISTAI_MCP_HTTP_PORT, 8080);
        store.setDefault(PreferenceConstants.ASSISTAI_MCP_HTTP_ENABLED, false);
        store.setDefault(PreferenceConstants.ASSISTAI_MCP_CONFIRMATION_POLICY, ConfirmationPolicy.defaultPolicy().name());
        store.setDefault(PreferenceConstants.ASSISTAI_MCP_CONFIRMATION_TIMEOUT_SECONDS, ConfirmationGate.DEFAULT_TIMEOUT_SECONDS);
        McpEditorSettings editorDefaults = McpEditorSettings.defaults();
        store.setDefault(PreferenceConstants.ASSISTAI_MCP_EDITOR_POLICY, editorDefaults.policy().name());
        store.setDefault(PreferenceConstants.ASSISTAI_MCP_EDITOR_KEEP_MAX, editorDefaults.keepMax());
        store.setDefault(PreferenceConstants.ASSISTAI_MCP_EDITOR_BRING_TO_FRONT, editorDefaults.bringToFront());
        // Off by default: long operations keep running on the MCP tool threads.
        store.setDefault(PreferenceConstants.ASSISTAI_MCP_PROGRESS_VIEW_JOBS, false);
        // Generate auth token once and persist it — using setDefault(randomUUID) would
        // produce a new token on every Eclipse restart since defaults are not persisted.
        initializeAuthToken( store );

        // Initialize Code Completion defaults
        store.setDefault(PreferenceConstants.ASSISTAI_COMPLETION_ENABLED, true);
        store.setDefault(PreferenceConstants.ASSISTAI_COMPLETION_MODEL, ""); // Empty means use chat model
        store.setDefault(PreferenceConstants.ASSISTAI_COMPLETION_TIMEOUT_SECONDS, 8);
        store.setDefault(PreferenceConstants.ASSISTAI_COMPLETION_HOTKEY, PreferenceConstants.ASSISTAI_COMPLETION_HOTKEY_DEFAULT);

        // AI Ignore defaults
        store.setDefault(PreferenceConstants.ASSISTAI_IGNORE_FILENAME, ".aiignore");
        store.setDefault(PreferenceConstants.ASSISTAI_GLOBAL_EXCLUDE_PATTERNS, "*.pem\n*.key\n*.env\n.env.*\ncredentials.json\nsecrets.properties");

        // Memory store defaults
        store.setDefault(PreferenceConstants.ASSISTAI_MEMORY_STORE_PROJECT, "");

        PromptLoader promptLoader = new PromptLoader();
        for ( Prompts prompt : Prompts.values() )
        {
            store.setDefault( prompt.preferenceName(), promptLoader.getDefaultPrompt( prompt.getFileName() ) );
        }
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
        if ( store.getBoolean( PreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN_INITIALIZED ) )
        {
            return;
        }
        if ( store.getString( PreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN ).isBlank() )
        {
            store.setValue( PreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN, UUID.randomUUID().toString() );
        }
        store.setValue( PreferenceConstants.ASSISTAI_MCP_HTTP_AUTH_TOKEN_INITIALIZED, true );
    }

}
