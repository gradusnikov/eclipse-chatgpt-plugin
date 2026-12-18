package com.github.gradusnikov.eclipse.assistai.preferences;

import org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jface.preference.IPreferenceStore;

import com.github.gradusnikov.eclipse.assistai.chat.ChatPlugin;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptor;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptorRepository;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;
import com.github.gradusnikov.eclipse.assistai.prompt.PromptLoader;
import com.github.gradusnikov.eclipse.assistai.prompt.Prompts;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * The default preferences of the chat.
 */
@Creatable
@Singleton
public class PreferenceInitializer extends AbstractPreferenceInitializer
{
    @Inject
    private ModelApiDescriptorRepository modelApiDescriptorRepository;
    
    public void init()
    {
        modelApiDescriptorRepository = ChatPlugin.getDefault().getModelApiDescriptorRepository();
    }
    
    public void initializeDefaultPreferences()
    {
        init();
        
        IPreferenceStore store = ChatPlugin.getDefault().getPreferenceStore();

        ModelApiDescriptor gpt4 = new ModelApiDescriptor( "5e8d3a9f-c5e2-4c1d-9f3b-a7e6b4d2c1e0", "openai", "https://api.openai.com/v1/responses", "", 10, 30, "gpt-5.5", ModelApiDescriptor.TEMPERATURE_NOT_SUPPORTED, true, true, ToolResponseFormat.PLAIN );
        ModelApiDescriptor claude = new ModelApiDescriptor( "8d099c40-5a01-483b-878f-bfed8c0d1bbf", "claude", "https://api.anthropic.com/v1/messages", "", 10, 30, "claude-opus-4-7", ModelApiDescriptor.TEMPERATURE_NOT_SUPPORTED, true, true, ToolResponseFormat.PLAIN );
        ModelApiDescriptor groq = new ModelApiDescriptor( "9c4d7e8f-a1b2-3c4d-5e6f-7a8b9c0d1e2f", "groq", "https://api.groq.com/openai/v1/chat/completions", "", 10, 30, "groq/compound", ModelApiDescriptor.TEMPERATURE_NOT_SUPPORTED, false, true, ToolResponseFormat.PLAIN );
        ModelApiDescriptor deepseek = new ModelApiDescriptor( "4e28814b-d7cd-42f5-bd3e-0df577a3d2c4", "deepseek", "https://api.deepseek.com/chat/completions", "", 10, 30, "deepseek-chat", 7, false, true, ToolResponseFormat.PLAIN );
        ModelApiDescriptor gemini = new ModelApiDescriptor( "15742962-271f-4ffb-80aa-58224631015a", "gemini", "https://generativelanguage.googleapis.com/v1beta", "", 10, 30, "gemini-3-flash-preview", 7, true, true, ToolResponseFormat.PLAIN );
        ModelApiDescriptor grok = new ModelApiDescriptor( "8c7a9874-02c2-4ac3-aaec-051860da3c02", "grok", "https://api.x.ai/v1/chat/completions", "", 10, 30, "grok-code-fast", ModelApiDescriptor.TEMPERATURE_NOT_SUPPORTED, true, true, ToolResponseFormat.PLAIN );
        
        modelApiDescriptorRepository.initializeDefaultDescriptors( gpt4, claude, groq, deepseek, gemini, grok );
        modelApiDescriptorRepository.initializeDefaultDescriptorInUse( gpt4 );
        
        // Initialize Code Completion defaults
        store.setDefault(PreferenceConstants.ASSISTAI_COMPLETION_ENABLED, true);
        store.setDefault(PreferenceConstants.ASSISTAI_COMPLETION_MODEL, ""); // Empty means use chat model
        store.setDefault(PreferenceConstants.ASSISTAI_COMPLETION_TIMEOUT_SECONDS, 8);
        store.setDefault(PreferenceConstants.ASSISTAI_COMPLETION_HOTKEY, PreferenceConstants.ASSISTAI_COMPLETION_HOTKEY_DEFAULT);

        PromptLoader promptLoader = new PromptLoader();
        for ( Prompts prompt : Prompts.values() )
        {
            store.setDefault( prompt.preferenceName(), promptLoader.getDefaultPrompt( prompt.getFileName() ) );
        }

        ModelApiDescriptor chatModel = modelApiDescriptorRepository.getChatModelInUse();
        takeOverResponseFormat( store, chatModel == null ? ToolResponseFormat.PLAIN : chatModel.toolResponseFormat() );
    }

    /**
     * Gives the HTTP servers the response format of the chat model, once.
     * <p>
     * The chat model used to decide the format for external agents as well. The servers have
     * a setting of their own now, and it starts with what the user had, so that an update
     * does not change what their agents receive.
     */
    static void takeOverResponseFormat( IPreferenceStore store, ToolResponseFormat chatModelFormat )
    {
        if ( store.getBoolean( McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT_INITIALIZED ) )
        {
            return;
        }
        store.setValue( McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT, chatModelFormat.name() );
        store.setValue( McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT_INITIALIZED, true );
    }
}
