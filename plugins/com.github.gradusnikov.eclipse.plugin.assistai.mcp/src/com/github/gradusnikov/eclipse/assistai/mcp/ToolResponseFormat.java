package com.github.gradusnikov.eclipse.assistai.mcp;

/**
 * Selects how an MCP tool represents a structured result. Tools that return prose or
 * images are not affected.
 * <ul>
 * <li>Plain sends text and the structured content.</li>
 * <li>JSON sends the structured content without the text.</li>
 * <li>Both sends the same as Plain, and the tool also advertises an output schema.</li>
 * </ul>
 * In the chat, the setting of the model also selects which of the two enters the
 * conversation, and there Plain does mean the text only.
 */
public enum ToolResponseFormat
{
    PLAIN( "Plain" ),
    JSON( "JSON" ),
    BOTH( "Both" );

    private final String displayName;

    /**
     * Creates a response format with the label displayed in the model preferences.
     *
     * @param displayName The label shown in the user interface
     */
    ToolResponseFormat( String displayName )
    {
        this.displayName = displayName;
    }

    /**
     * Returns the label displayed in the model preferences.
     *
     * @return The user-facing label
     */
    public String displayName()
    {
        return displayName;
    }

    /**
     * Resolves a response format from its user-facing label.
     *
     * @param displayName The label to resolve
     *
     * @return The matching response format, or {@link #PLAIN} if the label is unknown
     */
    public static ToolResponseFormat fromDisplayName( String displayName )
    {
        for ( ToolResponseFormat format : values() )
        {
            if ( format.displayName.equals( displayName ) )
            {
                return format;
            }
        }
        return PLAIN;
    }

    /**
     * Reads a stored preference value.
     *
     * @param name the name of a constant
     * @return the constant, or {@link #PLAIN} for anything else
     */
    public static ToolResponseFormat parse( String name )
    {
        for ( ToolResponseFormat format : values() )
        {
            if ( format.name().equals( name ) )
            {
                return format;
            }
        }
        return PLAIN;
    }
}
