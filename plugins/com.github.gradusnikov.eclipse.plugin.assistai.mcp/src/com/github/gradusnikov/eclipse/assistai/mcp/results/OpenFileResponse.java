package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * The outcome of showing a workspace file in an editor.
 * <p>
 * Showing a file is what {@code openFile} is for, and this outcome is all it returns:
 * no content comes back, the file stays in the editor where the user can read and edit
 * it. {@link Status} separates the three things the call can do without failing:
 * {@link Status#OPENED} (no editor showed the file, and one was opened for it),
 * {@link Status#ALREADY_OPEN} (an editor already showed it, and the requested position,
 * if any, was revealed in it) and {@link Status#NOT_OPENED} (no editor shows the file,
 * because the MCP editor policy did not open one).
 * <p>
 * {@link #lineNumber()} and {@link #column()} echo the position the caller asked for,
 * and stay null when it gave none, so a caller need not remember what it passed.
 *
 * @param status what showing the file did
 * @param projectName the project the caller named, echoed back
 * @param filePath the project-relative path the caller named, echoed back
 * @param lineNumber the 1-based line the caller asked to reveal, or null when none was
 *            given
 * @param column the 1-based column the caller asked to place the caret at, or null
 *            when none was given
 * @param visible whether an editor shows the file now
 * @param diagnostics why the call failed; empty unless {@link Status#FAILED}
 */
public record OpenFileResponse(
    Status status,
    String projectName,
    String filePath,
    Integer lineNumber,
    Integer column,
    boolean visible,
    List<Diagnostic> diagnostics
)
{
    public enum Status
    {
        /** No editor showed the file, and one was opened for it. */
        OPENED,
        /** An editor already showed the file; the requested position, if any, was revealed in it. */
        ALREADY_OPEN,
        /** No editor shows the file: the editor policy did not open one. */
        NOT_OPENED,
        /** Nothing was shown - see diagnostics. */
        FAILED
    }

    public static OpenFileResponse of( Status status, String projectName, String filePath,
                                       Integer lineNumber, Integer column, boolean visible )
    {
        return new OpenFileResponse( status, projectName, filePath, lineNumber, column, visible, Diagnostic.none() );
    }

    /**
     * Nothing was shown.
     * <p>
     * {@code visible} is false: no editor shows the file - either it was not resolved at
     * all, or the editor could not be opened.
     */
    public static OpenFileResponse failed( String projectName, String filePath,
                                           Integer lineNumber, Integer column, Diagnostic diagnostic )
    {
        return new OpenFileResponse( Status.FAILED, projectName, filePath, lineNumber, column, false,
                List.of( diagnostic ) );
    }
}
