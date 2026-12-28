package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * Where the Eclipse Error Log stood when {@code markErrorLog} was called.
 * <p>
 * The mark is kept in memory for the current Eclipse session; a later
 * {@code getErrorLog} with {@code sinceMark=true} uses it. It is discarded by
 * {@code clearErrorLog} and by any read ({@code getErrorLog} whatever its arguments,
 * or {@code getErrorLogStatus}) that finds the log shrank below the marked size or
 * lost entries below the marked count. {@link #mark()} is null only when the call
 * failed, in which case {@link #diagnostics()} says why and any earlier mark is left
 * untouched.
 */
public record ErrorLogMarkResponse(
    ErrorLogMark mark,
    List<Diagnostic> diagnostics
)
{
    public static ErrorLogMarkResponse of( ErrorLogMark mark )
    {
        return new ErrorLogMarkResponse( mark, Diagnostic.none() );
    }

    public static ErrorLogMarkResponse failed( Diagnostic diagnostic )
    {
        return new ErrorLogMarkResponse( null, List.of( diagnostic ) );
    }
}
