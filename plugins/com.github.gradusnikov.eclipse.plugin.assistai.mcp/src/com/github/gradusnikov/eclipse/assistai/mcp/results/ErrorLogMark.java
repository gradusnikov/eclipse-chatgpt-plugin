package com.github.gradusnikov.eclipse.assistai.mcp.results;

/**
 * An in-memory position at the end of the Eclipse Error Log, taken by
 * {@code markErrorLog}.
 * <p>
 * The position is described by how many entries the file held and how many bytes it
 * was, so a later read can tell the log grew by whole entries and can recognise a log
 * that shrank or was replaced: a file smaller than {@link #sizeBytes()} or holding
 * fewer entries than {@link #entryCount()} no longer starts with what was there at the
 * mark.
 *
 * @param markedAt when the mark was taken, in ISO-8601 UTC
 * @param markedAtEpochMillis the same instant as epoch milliseconds
 * @param entryCount how many log entries the file held when the mark was taken
 * @param sizeBytes how many bytes the log file held when the mark was taken
 */
public record ErrorLogMark(
    String markedAt,
    long markedAtEpochMillis,
    int entryCount,
    long sizeBytes
)
{
}
