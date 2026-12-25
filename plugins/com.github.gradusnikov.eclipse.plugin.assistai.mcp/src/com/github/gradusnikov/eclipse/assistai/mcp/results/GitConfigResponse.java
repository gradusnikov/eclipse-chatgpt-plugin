package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.ArrayList;
import java.util.List;

/**
 * What a {@code gitConfig} call read from or wrote to the repository's Git configuration.
 * <p>
 * Only the requested key is reported - never the whole configuration, whose values can
 * carry credentials such as {@code remote.origin.url} or {@code http.extraHeader}.
 * {@link #value()} is the effective value Git uses here (local overriding user/global
 * overriding system), the last entry when the key is multi-valued, and null only when
 * the key is unset everywhere - an explicitly empty value is reported as the empty
 * string; {@link #values()} lists every effective value in order, empty when unset.
 * {@link #localValue()} is what the repository's own configuration says, the last local
 * value when multi-valued and null when not set locally, so a caller can see whether a
 * write changed it.
 * <p>
 * A write touches the repository's local configuration only: user/global and system
 * settings are never modified. {@link #changed()} says whether the local configuration
 * actually differed, so setting the same value again is false; reads always report false,
 * and a value supplied through a file included with {@code include.path} cannot be
 * removed from the local file by unset, so unsetting it also reports false.
 * A malformed key or {@code value} combined with {@code unset} is rejected with an
 * {@link IllegalArgumentException} before any configuration is touched, and
 * {@link #diagnostics()} carries the coded failure when the configuration could not be
 * read or saved.
 *
 * @param key the configuration key as requested, in section[.subsection].name form
 * @param value the effective single value, last when multi-valued, null when unset
 * @param values every effective value in order, empty when unset
 * @param localValue the repository's own value, null when not set locally
 * @param changed whether a write changed the repository's local configuration; false
 *            for reads
 * @param diagnostics coded problems, empty when the call succeeded
 */
public record GitConfigResponse(
    String key,
    String value,
    List<String> values,
    String localValue,
    boolean changed,
    List<Diagnostic> diagnostics
)
{
    public static GitConfigResponse of( String key, String value, List<String> values, String localValue,
            boolean changed )
    {
        List<String> effective = new ArrayList<>();
        if ( values != null )
        {
            for ( String entry : values )
            {
                effective.add( entry == null ? "" : entry );
            }
        }
        return new GitConfigResponse( key, value, List.copyOf( effective ), localValue, changed, List.of() );
    }

    public static GitConfigResponse failed( String key, Diagnostic diagnostic )
    {
        List<Diagnostic> problems = diagnostic == null ? List.of() : List.of( diagnostic );
        return new GitConfigResponse( key, null, List.of(), null, false, problems );
    }
}
