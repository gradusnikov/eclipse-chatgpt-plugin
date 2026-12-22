package com.github.gradusnikov.eclipse.assistai.mcp.services;

import org.eclipse.jface.preference.IPreferenceStore;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;

/**
 * The editor preferences for files changed by MCP tools, read together.
 *
 * @param policy       what happens to the editor of an edited file
 * @param keepMax      how many editors MCP opened stay open under
 *                     {@link McpEditorPolicy#KEEP_AT_MOST_N}
 * @param bringToFront whether showing an edit activates its editor
 */
public record McpEditorSettings( McpEditorPolicy policy, int keepMax, boolean bringToFront )
{
    public static final int DEFAULT_KEEP_MAX = 10;
    public static final int MIN_KEEP_MAX     = 1;
    public static final int MAX_KEEP_MAX     = 99;

    public McpEditorSettings
    {
        policy = policy == null ? McpEditorPolicy.defaultPolicy() : policy;
        keepMax = clampKeepMax( keepMax );
    }

    /**
     * @return the settings used when nothing is configured: today's behaviour
     */
    public static McpEditorSettings defaults()
    {
        return new McpEditorSettings( McpEditorPolicy.defaultPolicy(), DEFAULT_KEEP_MAX, true );
    }

    /**
     * Reads the settings from the plug-in's preference store, or the defaults when there
     * is none (the plug-in is not started, as in some tests).
     */
    public static McpEditorSettings fromPreferences()
    {
        Activator activator = Activator.getDefault();
        IPreferenceStore store = activator == null ? null : activator.getPreferenceStore();
        if ( store == null )
        {
            return defaults();
        }
        return new McpEditorSettings(
                McpEditorPolicy.parse( store.getString( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_POLICY ) ),
                store.getInt( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_KEEP_MAX ),
                store.getBoolean( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_BRING_TO_FRONT ) );
    }

    /**
     * @return the value within {@link #MIN_KEEP_MAX}..{@link #MAX_KEEP_MAX}; zero or less
     *         (an unset preference) is the default
     */
    public static int clampKeepMax( int value )
    {
        if ( value <= 0 )
        {
            return DEFAULT_KEEP_MAX;
        }
        return Math.min( Math.max( value, MIN_KEEP_MAX ), MAX_KEEP_MAX );
    }
}
