package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * The Eclipse Error Log's location and current size, and the mark taken on it.
 * <p>
 * A missing log file is reported as zero bytes and zero entries rather than as a
 * failure - nothing has been logged yet. {@link #currentMark()} is null when
 * {@code markErrorLog} has not been called, {@code clearErrorLog} discarded it, or any
 * read - this status call included - found the log shrank below the mark or lost
 * entries below its count (an invalid mark is discarded, not kept).
 *
 * @param logFilePath the absolute path of the log file
 * @param sizeBytes the file's size in bytes, or 0 when it does not exist
 * @param entryCount how many entries the file holds
 * @param currentMark the mark currently in force, or null when none is set
 */
public record ErrorLogStatusResponse(
    String logFilePath,
    long sizeBytes,
    int entryCount,
    ErrorLogMark currentMark,
    List<Diagnostic> diagnostics
)
{
    public static ErrorLogStatusResponse of( String logFilePath, long sizeBytes, int entryCount,
            ErrorLogMark currentMark )
    {
        return new ErrorLogStatusResponse( logFilePath, sizeBytes, entryCount, currentMark, Diagnostic.none() );
    }

    public static ErrorLogStatusResponse failed( String logFilePath, Diagnostic diagnostic )
    {
        return new ErrorLogStatusResponse( logFilePath, 0, 0, null, List.of( diagnostic ) );
    }
}
