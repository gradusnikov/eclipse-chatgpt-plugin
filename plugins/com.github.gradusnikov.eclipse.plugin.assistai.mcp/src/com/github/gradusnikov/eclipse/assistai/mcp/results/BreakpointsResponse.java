package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * The breakpoints set in the workspace.
 * <p>
 * The old rendering was {@code com.example.Main:42 [disabled] condition: i > 100},
 * which a caller had to split on ':' - a separator that also occurs inside the
 * condition - and which named the type but never the file, so the one thing a caller
 * wants next, opening the line, was not possible without a further search. Each entry
 * now carries the project and project-relative path the reading and editing tools take.
 *
 * @param skipAllBreakpoints Eclipse's "Skip All Breakpoints" switch is on: no breakpoint
 *            suspends anything, whatever its own {@code enabled} says
 */
public record BreakpointsResponse(
    int totalBreakpoints,
    int enabledCount,
    boolean skipAllBreakpoints,
    List<BreakpointInfo> breakpoints,
    String summaryText
)
{
    /**
     * One breakpoint.
     *
     * @param projectName the Eclipse project the breakpoint's marker lives in, or null
     *            when it is not attached to one
     * @param filePath path relative to the project root, or null when the breakpoint's
     *            source file could not be resolved - a breakpoint created against a
     *            project rather than a file resolves through its type name, and a
     *            binary type has no file in the workspace at all
     * @param typeName the fully qualified type, for Java breakpoints
     * @param lineNumber 1-based, or -1 for a breakpoint that is not on a line
     * @param condition the Java expression that gates the breakpoint, null when there
     *            is none
     * @param hitCount how many hits are skipped before the breakpoint triggers, 0 when
     *            the hit count is disabled
     * @param modelIdentifier the debug model that owns the breakpoint, for example
     *            {@code org.eclipse.jdt.debug}, which is what says whether the Java
     *            fields above could be filled in
     * @param kind what the breakpoint watches, null when it is not a Java breakpoint
     * @param suspendPolicy what a hit suspends, null when it is not a Java breakpoint
     * @param conditionEnabled whether {@code condition} is checked; a condition can be
     *            kept on a breakpoint and switched off, and then the breakpoint suspends
     *            on every hit
     * @param conditionSuspendWhen when an enabled condition suspends, null when there is
     *            no condition
     */
    public record BreakpointInfo(
        String projectName,
        String filePath,
        String typeName,
        int lineNumber,
        boolean enabled,
        String condition,
        int hitCount,
        String modelIdentifier,
        Kind kind,
        SuspendPolicy suspendPolicy,
        boolean conditionEnabled,
        ConditionSuspendWhen conditionSuspendWhen
    )
    {
    }

    /** What a Java breakpoint watches. */
    public enum Kind
    {
        LINE,
        METHOD,
        WATCHPOINT,
        EXCEPTION,
        CLASS_PREPARE,
        /** A Java breakpoint of another kind, such as one from a stratum (JSP) or a plug-in. */
        OTHER
    }

    /** What a hit suspends. */
    public enum SuspendPolicy
    {
        /** Only the thread that hit it; the others keep running. */
        THREAD,
        /** The whole VM. */
        VM
    }

    /** When an enabled condition suspends. */
    public enum ConditionSuspendWhen
    {
        /** When the condition evaluates to true. */
        TRUE,
        /** When the condition's value differs from the previous hit. */
        VALUE_CHANGES
    }

    public static BreakpointsResponse of( List<BreakpointInfo> breakpoints )
    {
        return of( breakpoints, false );
    }

    public static BreakpointsResponse of( List<BreakpointInfo> breakpoints, boolean skipAllBreakpoints )
    {
        int enabled = (int) breakpoints.stream().filter( BreakpointInfo::enabled ).count();

        String summary = breakpoints.isEmpty()
                ? "No breakpoints set."
                : breakpoints.size() + ( breakpoints.size() == 1 ? " breakpoint, " : " breakpoints, " )
                        + enabled + " enabled.";
        if ( skipAllBreakpoints )
        {
            summary += " Skip All Breakpoints is on, so none of them suspends.";
        }

        return new BreakpointsResponse( breakpoints.size(), enabled, skipAllBreakpoints, List.copyOf( breakpoints ),
                summary );
    }
}
