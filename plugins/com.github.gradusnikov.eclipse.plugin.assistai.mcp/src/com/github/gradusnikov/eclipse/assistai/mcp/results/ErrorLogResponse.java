package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * Entries read from the Eclipse Error Log, oldest first.
 * <p>
 * The listing is the newest portion of the log: the last {@code maxEntries} entries
 * that matched the severity filter and, when asked for, the mark, returned in the order
 * the log wrote them. {@link #totalEntries()} covers the whole file and
 * {@link #matchedEntries()} covers everything that passed the filters, both before
 * {@code maxEntries} cut the list, so a truncated reply still says how much there is.
 * <p>
 * A missing or empty log file is an empty result, not a failure: nothing has been
 * logged yet is an answer. {@link #diagnostics()} carries the coded failure when the
 * arguments were invalid or the file could not be read.
 * <p>
 * A mark that no longer matches the file - the file shrank below its size or lost
 * entries below its count - is discarded by any read of the log ({@code getErrorLog}
 * whatever its arguments, or {@code getErrorLogStatus}): the listing starts from the
 * beginning, the status reports no mark, and a later regrow does not revive the old
 * position.
 *
 * @param totalEntries every entry in the log file, before the severity filter, the mark
 *            and {@code maxEntries}
 * @param matchedEntries the entries that passed the severity filter and the mark,
 *            before {@code maxEntries}
 * @param truncated whether older matching entries exist that {@code maxEntries} left
 *            out
 * @param sinceMark whether the listing is limited to entries written after the mark;
 *            false when {@code sinceMark} was not asked for, no mark was set, or the
 *            mark was discarded because the file shrank or lost entries
 */
public record ErrorLogResponse(
    List<Entry> entries,
    int totalEntries,
    int matchedEntries,
    boolean truncated,
    boolean sinceMark,
    List<Diagnostic> diagnostics
)
{
    /**
     * One Error Log record.
     *
     * @param time the timestamp the entry's header carries, as the log wrote it; for a
     *            {@code !SUBENTRY} line with no date, the date of the nearest enclosing
     *            entry resolved by depth
     * @param severity the header's severity code mapped to a name
     * @param plugin the bundle id the header names
     * @param code the status code the header carries
     * @param message the {@code !MESSAGE} text, continuation lines included, separated
     *            by newlines; null when the entry has no message line
     * @param stack the {@code !STACK} trace with its continuation lines, or null when
     *            the entry has no stack or {@code includeStack} was false
     * @param stackTruncated whether the stack was cut at the character cap; false when
     *            no stack was included
     */
    public record Entry(
        String time,
        ErrorLogSeverity severity,
        String plugin,
        int code,
        String message,
        String stack,
        boolean stackTruncated
    )
    {
    }

    public static ErrorLogResponse of( List<Entry> entries, int totalEntries, int matchedEntries, boolean truncated,
            boolean sinceMark )
    {
        return new ErrorLogResponse( List.copyOf( entries ), totalEntries, matchedEntries, truncated, sinceMark,
                Diagnostic.none() );
    }

    public static ErrorLogResponse failed( Diagnostic diagnostic )
    {
        return new ErrorLogResponse( List.of(), 0, 0, false, false, List.of( diagnostic ) );
    }
}
