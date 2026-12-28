package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * The outcome of emptying the Eclipse Error Log.
 * <p>
 * The log file is truncated in place, so {@link #cleared()} is true when it held
 * content that was removed and false when the file was missing or already empty - the
 * log is empty either way, and only a failure carries a diagnostic. The in-memory mark
 * is discarded too; {@link #markCleared()} says whether there was one to discard.
 *
 * @param logFilePath the absolute path of the log file
 * @param cleared whether a non-empty log file was emptied
 * @param clearedEntries how many entries the file held before it was emptied
 * @param markCleared whether a mark was set and has been discarded
 */
public record ErrorLogClearResponse(
    String logFilePath,
    boolean cleared,
    int clearedEntries,
    boolean markCleared,
    List<Diagnostic> diagnostics
)
{
    public static ErrorLogClearResponse of( String logFilePath, boolean cleared, int clearedEntries,
            boolean markCleared )
    {
        return new ErrorLogClearResponse( logFilePath, cleared, clearedEntries, markCleared, Diagnostic.none() );
    }

    public static ErrorLogClearResponse failed( String logFilePath, Diagnostic diagnostic )
    {
        return new ErrorLogClearResponse( logFilePath, false, 0, false, List.of( diagnostic ) );
    }
}
