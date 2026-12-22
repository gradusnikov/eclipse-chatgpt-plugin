package com.github.gradusnikov.eclipse.assistai.preferences;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.osgi.service.prefs.Preferences;
import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.chat.ChatPlugin;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.LegacyPreferences;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerPreferencesProvider;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptor;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptorRepository;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceInitializer;

/**
 * The first start after an update, with the plug-in's own preferences: the platform runs
 * the initializers of the chat and of the MCP server in an order that is not defined.
 */
public class ResponseFormatMigrationPDETest
{
    private static final List<String> KEYS = List.of( PreferenceConstants.ASSISTAI_DEFINED_MODELS, PreferenceConstants.ASSISTAI_CHAT_MODEL );
    private static final List<String> SERVER_KEYS = List.of( McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT,
            McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT_INITIALIZED, "AssistAIImportedServerSettings" );
    private static final ModelApiDescriptor FIRST    = model( "first", ToolResponseFormat.PLAIN );
    private static final ModelApiDescriptor SELECTED = model( "selected", ToolResponseFormat.JSON );

    private final IPreferenceStore store = ChatPlugin.getDefault().getPreferenceStore();
    private final String serverId = Activator.getDefault().getBundle().getSymbolicName();
    private final Preferences server = InstanceScope.INSTANCE.getNode( serverId );
    private final Preferences legacy = InstanceScope.INSTANCE.getNode( ChatPlugin.getDefault().getBundle().getSymbolicName() );
    private final Map<String, String> serverBefore = new LinkedHashMap<>();
    private final Map<String, String> legacyBefore = new LinkedHashMap<>();
    private final Map<String, String> before = new LinkedHashMap<>();

    private static ModelApiDescriptor model( String uid, ToolResponseFormat format )
    {
        return new ModelApiDescriptor( uid, uid, "http://localhost", "", 10, 30, uid, 7, false, true, format );
    }

    /** The settings of a user of an earlier version, which knew nothing of the servers' own format. */
    @BeforeEach
    public void settingsOfAnEarlierVersion()
    {
        KEYS.stream().filter( key -> !store.isDefault( key ) ).forEach( key -> before.put( key, store.getString( key ) ) );
        KEYS.forEach( store::setToDefault );
        for ( String key : SERVER_KEYS )
        {
            serverBefore.put( key, server.get( key, null ) );
            legacyBefore.put( key, legacy.get( key, null ) );
            server.remove( key );
            legacy.remove( key );
        }
        store.setValue( PreferenceConstants.ASSISTAI_DEFINED_MODELS, ModelApiDescriptorRepository.toJson( FIRST, SELECTED ) );
        store.setValue( PreferenceConstants.ASSISTAI_CHAT_MODEL, SELECTED.uid() );
    }

    @AfterEach
    public void restore()
    {
        restore( server, serverBefore );
        restore( legacy, legacyBefore );
        KEYS.forEach( store::setToDefault );
        before.forEach( store::setValue );
    }

    private static void restore( Preferences node, Map<String, String> saved )
    {
        saved.forEach( ( key, value ) -> {
            if ( value == null )
            {
                node.remove( key );
            }
            else
            {
                node.put( key, value );
            }
        } );
    }

    private void start( AbstractPreferenceInitializer... initializers )
    {
        for ( var initializer : initializers )
        {
            if ( initializer instanceof McpPreferenceInitializer )
            {
                LegacyPreferences.migrate( serverId, Activator.getDefault().getLog() );
            }
            initializer.initializeDefaultPreferences();
        }
    }

    private static ToolResponseFormat httpFormat()
    {
        return new HttpMcpServerPreferencesProvider().getResponseFormat();
    }

    @Test
    public void theFormatOfTheSelectedModelIsTakenOverWhenTheChatComesFirst()
    {
        start( new PreferenceInitializer(), new McpPreferenceInitializer() );

        assertEquals( ToolResponseFormat.JSON, httpFormat() );
        assertEquals( SELECTED.uid(), store.getString( PreferenceConstants.ASSISTAI_CHAT_MODEL ) );
    }

    @Test
    public void theFormatOfTheSelectedModelIsTakenOverWhenTheMcpServerComesFirst()
    {
        start( new McpPreferenceInitializer(), new PreferenceInitializer() );

        assertEquals( ToolResponseFormat.JSON, httpFormat() );
        assertEquals( SELECTED.uid(), store.getString( PreferenceConstants.ASSISTAI_CHAT_MODEL ) );
    }

    @Test
    public void laterStartsLeaveTheServersAlone()
    {
        start( new PreferenceInitializer(), new McpPreferenceInitializer() );

        store.setValue( PreferenceConstants.ASSISTAI_CHAT_MODEL, FIRST.uid() );
        start( new McpPreferenceInitializer(), new PreferenceInitializer() );
        assertEquals( ToolResponseFormat.JSON, httpFormat(), "another chat model is not another format for external agents" );

        new HttpMcpServerPreferencesProvider().setResponseFormat( ToolResponseFormat.PLAIN );
        store.setValue( PreferenceConstants.ASSISTAI_CHAT_MODEL, SELECTED.uid() );
        start( new PreferenceInitializer(), new McpPreferenceInitializer() );
        assertEquals( ToolResponseFormat.PLAIN, httpFormat(), "the default, chosen by the user, is a choice as well" );
    }
}
