package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import static com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants.*;

import java.io.IOException;
import java.util.List;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.osgi.service.prefs.BackingStoreException;
import org.osgi.service.prefs.Preferences;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;

/**
 * Imports the former single plug-in's persisted server settings before Eclipse reads any
 * defaults or generates a token. Read only the old instance data, even when the previous
 * bundle is absent. Leave that node intact for downgrades.
 */
public final class LegacyPreferences
{
    private static final String OLD_NODE = "com.github.gradusnikov.eclipse.plugin.assistai.main";
    private static final String MIGRATED = "AssistAIImportedServerSettings";

    private static final List<String> KEYS = List.of(
            ASSISTAI_DEFINED_MCP_SERVERS, ASSISTAI_MCP_HTTP_HOSTNAME, ASSISTAI_MCP_HTTP_PORT,
            ASSISTAI_MCP_HTTP_AUTH_TOKEN, ASSISTAI_MCP_HTTP_AUTH_TOKEN_INITIALIZED,
            ASSISTAI_MCP_HTTP_ENABLED, ASSISTAI_MCP_HTTP_TOOL_PREFIX, ASSISTAI_MCP_CONFIRMATION_POLICY,
            ASSISTAI_MCP_CONFIRMATION_TIMEOUT_SECONDS, ASSISTAI_MCP_RESPONSE_FORMAT,
            ASSISTAI_MCP_EDITOR_POLICY, ASSISTAI_MCP_EDITOR_KEEP_MAX, ASSISTAI_MCP_EDITOR_BRING_TO_FRONT,
            ASSISTAI_MCP_PROGRESS_VIEW_JOBS, ASSISTAI_MCP_RESPONSE_FORMAT_INITIALIZED,
            ASSISTAI_IGNORE_FILENAME,
            ASSISTAI_GLOBAL_EXCLUDE_PATTERNS, ASSISTAI_MEMORY_STORE_PROJECT );

    private LegacyPreferences()
    {
    }

    public static void migrate( String bundleId, ILog log )
    {
        Preferences target = InstanceScope.INSTANCE.getNode( bundleId );
        if ( target.getBoolean( MIGRATED, false ) )
        {
            return;
        }
        try
        {
            migrate( InstanceScope.INSTANCE.getNode( OLD_NODE ), target );
            target.flush();
        }
        catch ( BackingStoreException e )
        {
            log.error( "Could not persist the imported MCP settings", e );
        }
    }

    static void migrate( Preferences old, Preferences target )
    {
        if ( target.getBoolean( MIGRATED, false ) )
        {
            return;
        }
        for ( String key : KEYS )
        {
            String value = old.get( key, null );
            if ( value != null && target.get( key, null ) == null )
            {
                target.put( key, value );
            }
        }
        if ( !target.getBoolean( ASSISTAI_MCP_RESPONSE_FORMAT_INITIALIZED, false ) )
        {
            if ( target.get( ASSISTAI_MCP_RESPONSE_FORMAT, null ) == null )
            {
                target.put( ASSISTAI_MCP_RESPONSE_FORMAT, previousFormat( old ).name() );
            }
            target.putBoolean( ASSISTAI_MCP_RESPONSE_FORMAT_INITIALIZED, true );
        }
        target.putBoolean( MIGRATED, true );
    }

    /** Earlier releases stored the format only in the selected descriptor. These are legacy wire keys. */
    private static ToolResponseFormat previousFormat( Preferences old )
    {
        String selected = old.get( "AssistaAISelectedModel", "5e8d3a9f-c5e2-4c1d-9f3b-a7e6b4d2c1e0" );
        try
        {
            JsonNode models = new ObjectMapper().readTree( old.get( "AssistAIDefinedModels", "[]" ) );
            for ( JsonNode model : models )
            {
                if ( selected.equals( model.path( "uid" ).asText() ) )
                {
                    return ToolResponseFormat.parse( model.path( "toolResponseFormat" ).asText() );
                }
            }
            return ToolResponseFormat.parse( models.path( 0 ).path( "toolResponseFormat" ).asText() );
        }
        catch ( IOException e )
        {
            // Invalid legacy data must neither prevent startup nor put credentials in the log.
            return ToolResponseFormat.PLAIN;
        }
    }
}
