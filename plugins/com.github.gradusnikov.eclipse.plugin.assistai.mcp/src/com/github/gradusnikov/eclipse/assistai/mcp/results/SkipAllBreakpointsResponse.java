package com.github.gradusnikov.eclipse.assistai.mcp.results;

/**
 * Where Eclipse's Skip All Breakpoints switch stands after {@code setSkipAllBreakpoints}.
 *
 * @param skipAllBreakpoints the switch is on now: no breakpoint suspends anything
 * @param wasSkipping how it stood before the call, so a caller that changed it can put
 *            it back the way it found it
 * @param changed whether this call moved the switch
 */
public record SkipAllBreakpointsResponse(
    boolean skipAllBreakpoints,
    boolean wasSkipping,
    boolean changed,
    String summaryText
)
{
    public static SkipAllBreakpointsResponse of( boolean skipAllBreakpoints, boolean wasSkipping )
    {
        boolean changed = skipAllBreakpoints != wasSkipping;
        String state = skipAllBreakpoints
                ? "on: no breakpoint suspends anything"
                : "off: enabled breakpoints suspend again";
        return new SkipAllBreakpointsResponse( skipAllBreakpoints, wasSkipping, changed,
                ( changed ? "Skip All Breakpoints turned " : "Skip All Breakpoints was already " ) + state + "." );
    }
}
