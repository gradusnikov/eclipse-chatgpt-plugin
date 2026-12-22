package com.github.gradusnikov.eclipse.assistai.tools;

import org.eclipse.core.resources.IProject;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.TextUtilities;

import com.github.gradusnikov.eclipse.assistai.mcp.results.LineDelimiterPreference;

/**
 * Writes text with the line delimiter its destination uses.
 * <p>
 * Callers of the editing tools send {@code \n} whatever the file or the project uses, so
 * text written as sent leaves a CRLF file with mixed line endings, or turns it into an LF
 * one. An existing file's own delimiter comes first, and the configured one decides only
 * for text that has no file to follow.
 */
public final class LineDelimiters
{
    private LineDelimiters()
    {
    }

    /**
     * {@code text} with its line breaks written the way {@code content} writes them.
     * <p>
     * The first line break of {@code content} sets the rule. Content without one gives
     * none, and the text is then treated as that of a new file.
     *
     * @param content the current content of the file the text goes into
     * @param project the project of that file
     */
    public static String asIn( String content, IProject project, String text )
    {
        String delimiter = TextUtilities.determineLineDelimiter( content, null );
        return delimiter == null ? forNewFile( project, text ) : convert( text, delimiter );
    }

    /**
     * {@code text} with the line delimiter configured for new files in {@code project}.
     * <p>
     * Only a delimiter somebody chose, on the project or the workspace, is applied. With
     * none configured the text is kept as sent: the platform default would turn a shell
     * script written on Windows into CRLF without anybody having asked for it.
     */
    public static String forNewFile( IProject project, String text )
    {
        LineDelimiterPreference preference = LineDelimiterPreference.of( project );
        if ( preference.source() == LineDelimiterPreference.Source.DEFAULT
                || preference.name() == LineDelimiterPreference.DelimiterName.OTHER )
        {
            return text;
        }
        return convert( text, preference.delimiter() );
    }

    /**
     * Rewrites every line terminator as {@code delimiter}, preserving the text and
     * whether the file ends with a terminator at all.
     * <p>
     * The split is done by {@link IDocument}'s line tracker, which already knows
     * {@code \n}, {@code \r\n} and a lone {@code \r} and mixtures of them. A regex on
     * {@code \R} would also match a form feed and a few other Unicode separators, and
     * would silently turn them into line breaks.
     */
    public static String convert( String content, String delimiter )
    {
        IDocument document = new Document( content );
        StringBuilder out = new StringBuilder( content.length() );
        int lines = document.getNumberOfLines();

        for ( int line = 0; line < lines; line++ )
        {
            try
            {
                IRegion region = document.getLineInformation( line );
                out.append( document.get( region.getOffset(), region.getLength() ) );
                // Null for the last line when the file does not end with a terminator,
                // which is exactly when none should be added.
                if ( document.getLineDelimiter( line ) != null )
                {
                    out.append( delimiter );
                }
            }
            catch ( BadLocationException e )
            {
                // The tracker gave us the line count; asking it for those lines cannot
                // be out of range.
                throw new IllegalStateException( "Line " + line + " vanished from its own document", e );
            }
        }
        return out.toString();
    }
}
