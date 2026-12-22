package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * A completed invocation of Eclipse's workspace builders, not a Maven launch.
 *
 * @param scope {@code WORKSPACE}, or the names of the projects cleaned and built,
 *            comma-separated; problems then covers only those projects
 * @param buildCompleted true only when the workspace build returned normally; a later
 *            cancellation or diagnostic collection failure can still prevent SUCCESS
 * @param problems the post-build marker snapshot, or null if it could not be collected;
 *            counts cover all problem markers, even when details are truncated
 * @param phase the last phase reached, identifying where a failure or cancellation occurred
 * @param hotCodeReplace what became of the changed classes in each running debug session
 *            that had one of them loaded; empty when there was nothing to replace
 * @param diagnostics build/refresh exceptions, including nested Eclipse status messages
 */
public record WorkspaceBuildResponse(
    Status status,
    BuildKind buildKind,
    String scope,
    boolean refreshBeforeBuild,
    boolean buildCompleted,
    Phase phase,
    long durationMillis,
    CompilationProblemsResponse problems,
    List<HotCodeReplaceOutcome> hotCodeReplace,
    List<Diagnostic> diagnostics,
    String summaryText
)
{
    /**
     * Eclipse tells a person about a failed replace in a dialog. For a build started over
     * MCP the dialog is not shown, and this says the same thing to the caller.
     *
     * @param status SUCCEEDED, OBSOLETE_METHODS, FAILED, NOT_SUPPORTED or TIMED_OUT, as
     *            {@code hotCodeReplace} reports them
     * @param message why the VM refused the change, or null when it did not
     */
    public record HotCodeReplaceOutcome( String launchName, HotCodeReplaceResponse.Status status, String message )
    {
    }

    public enum Status
    {
        SUCCESS, COMPLETED_WITH_ERRORS, FAILED, CANCELLED
    }

    /**
     * FULL invokes FULL_BUILD, never CLEAN_BUILD. CLEAN, from cleanProjects, invokes
     * CLEAN_BUILD and then an incremental build, as Project &gt; Clean does.
     */
    public enum BuildKind
    {
        INCREMENTAL, FULL, CLEAN
    }

    public enum Phase
    {
        VALIDATION, WAITING, REFRESH, CLEAN, BUILD, DIAGNOSTICS, COMPLETED
    }
}
