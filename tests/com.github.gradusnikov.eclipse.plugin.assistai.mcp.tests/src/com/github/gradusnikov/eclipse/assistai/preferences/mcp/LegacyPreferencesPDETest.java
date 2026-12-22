package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import static com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;

import org.eclipse.core.runtime.preferences.InstanceScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.osgi.service.prefs.BackingStoreException;
import org.osgi.service.prefs.Preferences;

class LegacyPreferencesPDETest
{
    private final Preferences root = InstanceScope.INSTANCE.getNode( "assistai.migration.test." + UUID.randomUUID() );
    private final Preferences old = root.node( "old" );
    private final Preferences target = root.node( "new" );

    @AfterEach
    void cleanUp() throws BackingStoreException
    {
        root.removeNode();
    }

    @Test
    void importsOnlyServerSettingsAndOnlyOnce()
    {
        old.put( ASSISTAI_DEFINED_MCP_SERVERS, "[{\"name\":\"custom\"}]" );
        old.put( ASSISTAI_MCP_HTTP_AUTH_TOKEN, "" );
        old.putBoolean( ASSISTAI_MCP_HTTP_AUTH_TOKEN_INITIALIZED, true );
        old.putInt( ASSISTAI_MCP_HTTP_PORT, 9876 );
        old.putBoolean( ASSISTAI_MCP_HTTP_ENABLED, true );
        old.put( ASSISTAI_GLOBAL_EXCLUDE_PATTERNS, "one\ntwo" );
        old.put( ASSISTAI_MEMORY_STORE_PROJECT, "/path/to/store" );
        old.put( "AssistAIDefinedModels", "[{\"apiKey\":\"secret\"}]" );
        LegacyPreferences.migrate( old, target );

        assertEquals( old.get( ASSISTAI_DEFINED_MCP_SERVERS, null ), target.get( ASSISTAI_DEFINED_MCP_SERVERS, null ) );
        assertEquals( "", target.get( ASSISTAI_MCP_HTTP_AUTH_TOKEN, null ) );
        assertTrue( target.getBoolean( ASSISTAI_MCP_HTTP_AUTH_TOKEN_INITIALIZED, false ) );
        assertTrue( target.getBoolean( ASSISTAI_MCP_HTTP_ENABLED, false ) );
        assertEquals( 9876, target.getInt( ASSISTAI_MCP_HTTP_PORT, 0 ) );
        assertEquals( "one\ntwo", target.get( ASSISTAI_GLOBAL_EXCLUDE_PATTERNS, null ) );
        assertEquals( "/path/to/store", target.get( ASSISTAI_MEMORY_STORE_PROJECT, null ) );
        assertNull( target.get( "AssistAIDefinedModels", null ) );
        assertEquals( "PLAIN", target.get( ASSISTAI_MCP_RESPONSE_FORMAT, null ) );

        target.remove( ASSISTAI_MCP_HTTP_PORT );
        target.put( ASSISTAI_MCP_HTTP_AUTH_TOKEN, "new" );
        LegacyPreferences.migrate( old, target );
        assertNull( target.get( ASSISTAI_MCP_HTTP_PORT, null ) );
        assertEquals( "new", target.get( ASSISTAI_MCP_HTTP_AUTH_TOKEN, null ) );
    }

    @Test
    void importsEditorAndProgressPreferences()
    {
        old.put( ASSISTAI_MCP_EDITOR_POLICY, "KEEP_AT_MOST_N" );
        old.putInt( ASSISTAI_MCP_EDITOR_KEEP_MAX, 4 );
        old.putBoolean( ASSISTAI_MCP_EDITOR_BRING_TO_FRONT, false );
        old.putBoolean( ASSISTAI_MCP_PROGRESS_VIEW_JOBS, true );

        LegacyPreferences.migrate( old, target );

        assertEquals( "KEEP_AT_MOST_N", target.get( ASSISTAI_MCP_EDITOR_POLICY, null ) );
        assertEquals( 4, target.getInt( ASSISTAI_MCP_EDITOR_KEEP_MAX, 0 ) );
        assertFalse( target.getBoolean( ASSISTAI_MCP_EDITOR_BRING_TO_FRONT, true ) );
        assertTrue( target.getBoolean( ASSISTAI_MCP_PROGRESS_VIEW_JOBS, false ) );
    }

    @Test
    void explicitFormatAndExistingSettingsWin()
    {
        old.put( "AssistAIDefinedModels", "[{\"uid\":\"first\",\"toolResponseFormat\":\"JSON\"}]" );
        old.putBoolean( ASSISTAI_MCP_RESPONSE_FORMAT_INITIALIZED, true );
        old.put( ASSISTAI_MCP_HTTP_AUTH_TOKEN, "original" );
        target.put( ASSISTAI_MCP_HTTP_AUTH_TOKEN, "updated" );
        LegacyPreferences.migrate( old, target );
        assertEquals( "PLAIN", target.get( ASSISTAI_MCP_RESPONSE_FORMAT, "PLAIN" ) );
        assertEquals( "updated", target.get( ASSISTAI_MCP_HTTP_AUTH_TOKEN, null ) );
    }

    @Test
    void missingSelectionFallsBackToFirstDescriptor()
    {
        old.put( "AssistAIDefinedModels", "[{\"uid\":\"first\",\"toolResponseFormat\":\"BOTH\"}]" );
        old.put( "AssistaAISelectedModel", "removed" );
        LegacyPreferences.migrate( old, target );
        assertEquals( "BOTH", target.get( ASSISTAI_MCP_RESPONSE_FORMAT, null ) );
    }
}
