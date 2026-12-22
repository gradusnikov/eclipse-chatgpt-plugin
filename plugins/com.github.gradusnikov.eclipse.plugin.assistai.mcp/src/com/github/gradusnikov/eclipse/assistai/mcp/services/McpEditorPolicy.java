package com.github.gradusnikov.eclipse.assistai.mcp.services;

/**
 * What happens to the editor of a file that an MCP tool changed.
 * <p>
 * Every editing tool writes the file to disk before any editor is involved, so the
 * editor only shows the change: closing it, or never opening it, loses nothing.
 */
public enum McpEditorPolicy
{
    /** Open the edited file and leave it open, as earlier versions always did. */
    KEEP_OPEN( "Keep open" ),

    /**
     * Open the edited file, but keep at most a set number of the editors MCP opened:
     * the oldest of those are closed once there are more.
     */
    KEEP_AT_MOST_N( "Keep at most N open, closing the oldest" ),

    /** Never open an editor; refresh and reveal the change in one that is already open. */
    ONLY_IF_ALREADY_OPEN( "Only update editors that are already open" );

    private final String label;

    McpEditorPolicy( String label )
    {
        this.label = label;
    }

    /**
     * @return the text shown for this policy on the preference page
     */
    public String label()
    {
        return label;
    }

    /**
     * Reads a stored preference value, falling back to the default for anything it does
     * not recognise - a preference file edited by hand, or written by a later version.
     *
     * @param value the stored name
     * @return the matching policy, or {@link #defaultPolicy()}
     */
    public static McpEditorPolicy parse( String value )
    {
        if ( value == null || value.isBlank() )
        {
            return defaultPolicy();
        }
        try
        {
            return valueOf( value.trim() );
        }
        catch ( IllegalArgumentException e )
        {
            return defaultPolicy();
        }
    }

    /**
     * @return the policy used when nothing is configured: today's behaviour
     */
    public static McpEditorPolicy defaultPolicy()
    {
        return KEEP_OPEN;
    }
}
