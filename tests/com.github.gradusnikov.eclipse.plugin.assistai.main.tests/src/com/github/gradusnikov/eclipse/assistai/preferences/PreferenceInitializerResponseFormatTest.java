package com.github.gradusnikov.eclipse.assistai.preferences;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.PreferenceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;

/** The response format of the HTTP servers starts with the one the chat model used to give them. */
public class PreferenceInitializerResponseFormatTest
{
    private final IPreferenceStore store = new PreferenceStore();

    @BeforeEach
    public void defaults()
    {
        store.setDefault( McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT, ToolResponseFormat.PLAIN.name() );
    }

    private ToolResponseFormat format()
    {
        return ToolResponseFormat.parse( store.getString( McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT ) );
    }

    @Test
    public void anUpdateKeepsWhatAgentsReceive()
    {
        PreferenceInitializer.takeOverResponseFormat( store, ToolResponseFormat.JSON );

        assertEquals( ToolResponseFormat.JSON, format() );
    }

    @Test
    public void theChatModelDecidesOnlyOnce()
    {
        PreferenceInitializer.takeOverResponseFormat( store, ToolResponseFormat.PLAIN );
        PreferenceInitializer.takeOverResponseFormat( store, ToolResponseFormat.JSON );
        assertEquals( ToolResponseFormat.PLAIN, format(), "a model chosen later must not change the servers" );

        store.setValue( McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT, ToolResponseFormat.BOTH.name() );
        PreferenceInitializer.takeOverResponseFormat( store, ToolResponseFormat.JSON );
        assertEquals( ToolResponseFormat.BOTH, format(), "nor may the user's own choice be lost" );
    }
}
