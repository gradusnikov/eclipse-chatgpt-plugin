package com.github.gradusnikov.eclipse.assistai.mcp.results;

/**
 * The severity of an Eclipse Error Log entry, named the way its header codes it.
 * <p>
 * A {@code !ENTRY} header carries an {@code IStatus} severity number: 1 is INFO, 2 is
 * WARNING, 4 is ERROR and 8 is CANCEL. Any other number - 0 (OK) included - is
 * {@link #UNKNOWN}. {@code getErrorLog} filters on ERROR, WARNING and INFO; CANCEL and
 * UNKNOWN entries are listed only when no severity filter is given.
 */
public enum ErrorLogSeverity
{
    ERROR,
    WARNING,
    INFO,
    CANCEL,
    UNKNOWN;

    /**
     * @param code the numeric severity of a {@code !ENTRY} header
     * @return the name the log header's code maps to, or {@link #UNKNOWN}
     */
    public static ErrorLogSeverity fromCode( int code )
    {
        return switch ( code )
        {
            case 1 -> INFO;
            case 2 -> WARNING;
            case 4 -> ERROR;
            case 8 -> CANCEL;
            default -> UNKNOWN;
        };
    }
}
