package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

/**
 * What to do with a tool that declares a
 * {@link com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool#confirm()} message.
 */
public enum ConfirmationPolicy
{
    /** Never ask; run the tool as if it declared no confirmation. */
    ALWAYS_ALLOW( "Never ask (run destructive tools without confirmation)" ),

    /** Ask when the client can show a form elicitation, otherwise run the tool. */
    ASK_IF_SUPPORTED( "Ask when the client supports it, otherwise run" ),

    /** Ask when the client can show a form elicitation, otherwise refuse the call. */
    ASK_OR_DENY( "Ask when the client supports it, otherwise refuse" );

    private final String label;

    ConfirmationPolicy( String label )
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
    public static ConfirmationPolicy parse( String value )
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
     * @return the policy used when nothing is configured
     */
    public static ConfirmationPolicy defaultPolicy()
    {
        return ASK_IF_SUPPORTED;
    }
}
