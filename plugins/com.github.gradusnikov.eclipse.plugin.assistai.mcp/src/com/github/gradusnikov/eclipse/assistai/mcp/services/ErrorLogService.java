package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Platform;
import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.results.Diagnostic;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogClearResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogMark;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogMarkResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogResponse.Entry;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogSeverity;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogStatusResponse;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Reads, marks and empties the Eclipse Error Log.
 * <p>
 * The log file is the one {@link Platform#getLogFileLocation()} points at - the
 * {@code .log} in the workspace metadata. Its format is a sequence of records:
 *
 * <pre>
 * !ENTRY &lt;bundle&gt; &lt;severity&gt; &lt;code&gt; &lt;date&gt;
 * !MESSAGE &lt;text&gt;
 * !STACK &lt;n&gt;
 * &lt;stack lines&gt;
 * !SUBENTRY &lt;depth&gt; &lt;bundle&gt; &lt;severity&gt; &lt;code&gt; &lt;date&gt;
 * </pre>
 *
 * Each {@code !SUBENTRY} record - a child of a {@code MultiStatus} entry - is reported
 * as an entry of its own, with its own bundle, severity, code, message and stack; its
 * date is the one on its line, or the date of the nearest enclosing entry (by the
 * {@code !SUBENTRY} depth) when the line carries none. A following {@code !ENTRY}
 * closes the whole block. Lines that start with {@code !} but not with one of those
 * directives (the {@code !SESSION} header, anything unexpected) end the current
 * continuation block and are otherwise ignored; a malformed {@code !ENTRY} or
 * {@code !SUBENTRY} header closes the current entry and opens none, rather than
 * rejecting the whole file. A {@code !SUBENTRY} depth above
 * {@value #MAX_SUBENTRY_DEPTH} is malformed: the writer nests at most a handful of
 * levels, and refusing a corrupted depth keeps one line from forcing an unbounded
 * allocation.
 * <p>
 * The log writer puts an empty line before every root {@code !ENTRY}, so blank
 * continuation lines at the end of a message or stack are dropped when the entry is
 * finalised; blank lines inside a message or stack are kept. Severity codes follow
 * {@code IStatus}: 1 INFO, 2 WARNING, 4 ERROR, 8 CANCEL; anything else is
 * {@link ErrorLogSeverity#UNKNOWN}. A missing or empty log file is an empty log, not an
 * error.
 * <p>
 * The current mark is checked against every snapshot a read produces - {@link #getErrorLog}
 * whatever its arguments, and {@link #getErrorLogStatus} - and discarded when the file
 * shrank below the marked size or lost entries below the marked count, so a stale mark
 * cannot revive when the log regrows.
 */
@Creatable
@Singleton
public class ErrorLogService
{
    /** Entries returned when the caller does not ask for a count. */
    public static final int DEFAULT_MAX_ENTRIES = 50;

    /** Server-side upper bound on {@code maxEntries}; larger requests are clamped. */
    public static final int MAX_ENTRIES = 500;

    /** Character cap for one entry's stack trace; the head is kept. */
    public static final int MAX_STACK_CHARS = 4000;

    /** Deepest {@code !SUBENTRY} nesting accepted; a larger depth is malformed. */
    static final int MAX_SUBENTRY_DEPTH = 64;

    private static final String ENTRY = "!ENTRY";
    private static final String SUBENTRY = "!SUBENTRY";
    private static final String MESSAGE = "!MESSAGE";
    private static final String STACK = "!STACK";

    private enum Section
    {
        NONE, MESSAGE, STACK
    }

    private final Supplier<Path> logFile;

    private ErrorLogMark currentMark;

    /**
     * Reads the Eclipse workspace log at {@link Platform#getLogFileLocation()}.
     */
    @Inject
    public ErrorLogService()
    {
        this( ErrorLogService::platformLogFile );
    }

    /**
     * Reads the log at a specific file instead of the workspace log. For tests.
     *
     * @param logFile the log file; may be null to act like a platform with no log
     *            location
     */
    public ErrorLogService( Path logFile )
    {
        this( () -> logFile );
    }

    ErrorLogService( Supplier<Path> logFile )
    {
        this.logFile = Objects.requireNonNull( logFile, "logFile" );
    }

    private static Path platformLogFile()
    {
        IPath location = Platform.getLogFileLocation();
        return location == null ? null : location.toFile().toPath();
    }

    /**
     * Reads the newest entries of the Error Log, oldest first among the ones returned.
     *
     * @param maxEntries integer text; null or blank means {@value #DEFAULT_MAX_ENTRIES},
     *            larger than {@value #MAX_ENTRIES} is clamped, anything non-numeric or
     *            below 1 is a validation failure
     * @param severity ERROR, WARNING or INFO, case-insensitive; null or blank for all
     *            severities; any other value is a validation failure
     * @param includeStack true (default when null or blank) to include each stack,
     *            false to leave it out
     * @param sinceMark true to read only entries written after the current mark; with
     *            no mark, or a mark the log no longer matches (that mark is then
     *            discarded), all entries are read
     *            <p>
     *            The mark is checked against the snapshot on every call, whether or not
     *            {@code sinceMark} is true, and discarded when the file shrank below the
     *            marked size or lost entries below the marked count.
     */
    public synchronized ErrorLogResponse getErrorLog( String maxEntries, String severity, String includeStack,
            String sinceMark )
    {
        final int limit;
        final ErrorLogSeverity filterSeverity;
        final boolean withStack;
        final boolean useMark;
        try
        {
            limit = parseMaxEntries( maxEntries );
            filterSeverity = parseSeverity( severity );
            withStack = parseBoolean( "includeStack", includeStack, true );
            useMark = parseBoolean( "sinceMark", sinceMark, false );
        }
        catch ( IllegalArgumentException e )
        {
            return ErrorLogResponse.failed( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR, e.getMessage() ) );
        }

        final Path path = logFile.get();
        if ( path == null )
        {
            return ErrorLogResponse.failed( Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "The Eclipse Error Log location is not available." ) );
        }

        final LogSnapshot snapshot;
        try
        {
            snapshot = readLog( path, withStack );
        }
        catch ( IOException e )
        {
            return ErrorLogResponse.failed( Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "Could not read the Error Log at " + path.toAbsolutePath() + ": " + e.getMessage() ) );
        }

        discardInvalidMark( snapshot );

        boolean markApplied = false;
        List<Entry> candidates = snapshot.entries();
        if ( useMark && currentMark != null )
        {
            final ErrorLogMark mark = currentMark;
            candidates = snapshot.entries().subList( mark.entryCount(), snapshot.entries().size() );
            markApplied = true;
        }

        final List<Entry> matched = new ArrayList<>();
        for ( Entry entry : candidates )
        {
            if ( filterSeverity == null || entry.severity() == filterSeverity )
            {
                matched.add( entry );
            }
        }
        final int matchedEntries = matched.size();
        final boolean truncated = matchedEntries > limit;
        final List<Entry> selected = truncated ? matched.subList( matchedEntries - limit, matchedEntries ) : matched;
        return ErrorLogResponse.of( selected, snapshot.entries().size(), matchedEntries, truncated, markApplied );
    }

    /**
     * Marks the current end of the Error Log: how many entries and bytes it held and
     * when that was observed. The previous mark, if any, is replaced only when the log
     * could be read.
     */
    public synchronized ErrorLogMarkResponse markErrorLog()
    {
        final Path path = logFile.get();
        if ( path == null )
        {
            return ErrorLogMarkResponse.failed( Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "The Eclipse Error Log location is not available." ) );
        }
        try
        {
            final LogSnapshot snapshot = readLog( path, false );
            final long now = System.currentTimeMillis();
            currentMark = new ErrorLogMark( Instant.ofEpochMilli( now ).toString(), now, snapshot.entries().size(),
                    snapshot.sizeBytes() );
            return ErrorLogMarkResponse.of( currentMark );
        }
        catch ( IOException e )
        {
            return ErrorLogMarkResponse.failed( Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "Could not read the Error Log at " + path.toAbsolutePath() + ": " + e.getMessage() ) );
        }
    }

    /**
     * Reports the Error Log's absolute path, byte size, entry count and current mark
     * (null when none is set, or when this or an earlier read found the log no longer
     * matches it and discarded it).
     */
    public synchronized ErrorLogStatusResponse getErrorLogStatus()
    {
        final Path path = logFile.get();
        if ( path == null )
        {
            return ErrorLogStatusResponse.failed( null, Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "The Eclipse Error Log location is not available." ) );
        }
        final String absolutePath = path.toAbsolutePath().normalize().toString();
        try
        {
            final LogSnapshot snapshot = readLog( path, false );
            discardInvalidMark( snapshot );
            return ErrorLogStatusResponse.of( absolutePath, snapshot.sizeBytes(), snapshot.entries().size(),
                    currentMark );
        }
        catch ( IOException e )
        {
            return ErrorLogStatusResponse.failed( absolutePath, Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "Could not read the Error Log at " + absolutePath + ": " + e.getMessage() ) );
        }
    }

    /**
     * Empties the Error Log file in place and discards the in-memory mark. A missing or
     * already empty file is a successful result with {@code cleared=false}.
     */
    public synchronized ErrorLogClearResponse clearErrorLog()
    {
        final Path path = logFile.get();
        if ( path == null )
        {
            return ErrorLogClearResponse.failed( null, Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "The Eclipse Error Log location is not available." ) );
        }
        final String absolutePath = path.toAbsolutePath().normalize().toString();
        try
        {
            final LogSnapshot snapshot = readLog( path, false );
            final boolean cleared = snapshot.sizeBytes() > 0;
            if ( cleared )
            {
                Files.write( path, new byte[0] );
            }
            final boolean markCleared = currentMark != null;
            currentMark = null;
            return ErrorLogClearResponse.of( absolutePath, cleared, snapshot.entries().size(), markCleared );
        }
        catch ( IOException e )
        {
            return ErrorLogClearResponse.failed( absolutePath, Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "Could not clear the Error Log at " + absolutePath + ": " + e.getMessage() ) );
        }
    }

    /**
     * Drops the current mark when the snapshot no longer contains the position it was
     * taken at: the file shrank below the marked size or lost entries below the marked
     * count. Every read calls this on its snapshot, whatever arguments it was given, so
     * a stale mark cannot survive a plain read or a status call and revive on a regrow.
     */
    private void discardInvalidMark( LogSnapshot snapshot )
    {
        final ErrorLogMark mark = currentMark;
        if ( mark != null && ( snapshot.sizeBytes() < mark.sizeBytes()
                || snapshot.entries().size() < mark.entryCount() ) )
        {
            currentMark = null;
        }
    }

    /**
     * The entries of the log file, oldest first, and the byte length they were read
     * from. A missing file is an empty snapshot.
     */
    private static LogSnapshot readLog( Path path, boolean includeStack ) throws IOException
    {
        if ( !Files.exists( path ) )
        {
            return new LogSnapshot( List.of(), 0 );
        }
        final byte[] bytes = Files.readAllBytes( path );
        return new LogSnapshot( parseEntries( new String( bytes, StandardCharsets.UTF_8 ), includeStack ),
                bytes.length );
    }

    private static final class LogSnapshot
    {
        private final List<Entry> entries;
        private final long sizeBytes;

        LogSnapshot( List<Entry> entries, long sizeBytes )
        {
            this.entries = entries;
            this.sizeBytes = sizeBytes;
        }

        List<Entry> entries()
        {
            return entries;
        }

        long sizeBytes()
        {
            return sizeBytes;
        }
    }

    private static List<Entry> parseEntries( String text, boolean includeStack )
    {
        if ( text.isEmpty() )
        {
            return List.of();
        }
        final String[] lines = text.split( "\\r\\n|\\n|\\r", -1 );
        int lineCount = lines.length;
        if ( lineCount > 0 && lines[lineCount - 1].isEmpty() )
        {
            // The trailing newline does not begin another line.
            lineCount--;
        }

        final List<Entry> entries = new ArrayList<>();
        // Date of the open entry at each depth, index = depth: root is 0, a nested
        // SUBENTRY is one deeper than the record it belongs to.
        final List<String> ancestorTimes = new ArrayList<>();
        EntryBuilder current = null;
        int currentDepth = 0;
        Section section = Section.NONE;
        for ( int i = 0; i < lineCount; i++ )
        {
            final String line = lines[i];
            if ( isDirective( line, ENTRY ) )
            {
                if ( current != null )
                {
                    entries.add( current.build( includeStack ) );
                }
                current = parseEntryHeader( line );
                section = Section.NONE;
                ancestorTimes.clear();
                currentDepth = 0;
                if ( current != null )
                {
                    ancestorTimes.add( current.time );
                }
            }
            else if ( isDirective( line, SUBENTRY ) )
            {
                if ( current != null )
                {
                    entries.add( current.build( includeStack ) );
                }
                current = null;
                section = Section.NONE;
                final SubEntryHeader header = parseSubEntryHeader( line, currentDepth );
                if ( header != null )
                {
                    final int depth = header.depth;
                    while ( ancestorTimes.size() > depth )
                    {
                        ancestorTimes.remove( ancestorTimes.size() - 1 );
                    }
                    String inherited = null;
                    for ( int ancestorDepth = ancestorTimes.size() - 1;
                            ancestorDepth >= 0 && inherited == null; ancestorDepth-- )
                    {
                        inherited = ancestorTimes.get( ancestorDepth );
                    }
                    final String time = header.time != null ? header.time : inherited;
                    if ( time != null && !time.isEmpty() )
                    {
                        while ( ancestorTimes.size() < depth )
                        {
                            ancestorTimes.add( null );
                        }
                        ancestorTimes.add( time );
                        currentDepth = depth;
                        current = new EntryBuilder( time, ErrorLogSeverity.fromCode( header.severityCode ),
                                header.plugin, header.code );
                    }
                }
            }
            else if ( isDirective( line, MESSAGE ) )
            {
                if ( current != null )
                {
                    current.appendMessage( messageContent( line ) );
                }
                section = Section.MESSAGE;
            }
            else if ( isDirective( line, STACK ) )
            {
                if ( current != null )
                {
                    current.startStack();
                }
                section = Section.STACK;
            }
            else if ( line.startsWith( "!" ) )
            {
                section = Section.NONE;
            }
            else if ( current != null )
            {
                if ( section == Section.MESSAGE )
                {
                    current.appendMessage( line );
                }
                else if ( section == Section.STACK && includeStack )
                {
                    current.appendStack( line );
                }
            }
        }
        if ( current != null )
        {
            entries.add( current.build( includeStack ) );
        }
        return entries;
    }

    private static boolean isDirective( String line, String name )
    {
        return line.equals( name )
                || ( line.startsWith( name ) && line.length() > name.length()
                        && Character.isWhitespace( line.charAt( name.length() ) ) );
    }

    private static String messageContent( String line )
    {
        return line.length() > MESSAGE.length() ? line.substring( MESSAGE.length() + 1 ) : "";
    }

    /**
     * @return the builder for a well-formed header, or null when the line is malformed
     */
    private static EntryBuilder parseEntryHeader( String line )
    {
        final String rest = line.substring( ENTRY.length() ).trim();
        final String[] parts = rest.split( "\\s+", 4 );
        if ( parts.length < 4 )
        {
            return null;
        }
        try
        {
            final int severityCode = Integer.parseInt( parts[1] );
            final int code = Integer.parseInt( parts[2] );
            final String plugin = parts[0];
            final String time = parts[3].trim();
            if ( plugin.isEmpty() || time.isEmpty() )
            {
                return null;
            }
            return new EntryBuilder( time, ErrorLogSeverity.fromCode( severityCode ), plugin, code );
        }
        catch ( NumberFormatException e )
        {
            return null;
        }
    }

    /**
     * Parses a {@code !SUBENTRY} header. The writer puts the nesting depth before the
     * bundle id; a line without it is accepted too and takes the next depth below the
     * open entry. A depth above {@value #MAX_SUBENTRY_DEPTH} - the token on the line or
     * the next depth below the open entry - is malformed and this is the one place that
     * bound is enforced. A date on the line wins; without one the entry inherits the
     * date of the nearest enclosing entry, resolved by depth (a sibling's date is never
     * used).
     *
     * @param openDepth depth of the entry currently open before this line, used when
     *            the line carries no depth token
     * @return the parsed header, or null when the line is malformed
     */
    private static SubEntryHeader parseSubEntryHeader( String line, int openDepth )
    {
        final String rest = line.substring( SUBENTRY.length() ).trim();
        final String[] tokens = rest.split( "\\s+" );
        int bundleIndex = 0;
        int depth;
        try
        {
            if ( tokens.length > 0 && isDigits( tokens[0] ) )
            {
                depth = Integer.parseInt( tokens[0] );
                bundleIndex = 1;
            }
            else
            {
                depth = openDepth + 1;
            }
            if ( depth > MAX_SUBENTRY_DEPTH )
            {
                return null;
            }
            if ( tokens.length - bundleIndex < 3 )
            {
                return null;
            }
            final String plugin = tokens[bundleIndex];
            final int severityCode = Integer.parseInt( tokens[bundleIndex + 1] );
            final int code = Integer.parseInt( tokens[bundleIndex + 2] );
            final String time = tokens.length > bundleIndex + 3
                    ? joinTokens( tokens, bundleIndex + 3 )
                    : null;
            if ( plugin.isEmpty() )
            {
                return null;
            }
            return new SubEntryHeader( depth, plugin, severityCode, code, time );
        }
        catch ( NumberFormatException e )
        {
            return null;
        }
    }

    private static final class SubEntryHeader
    {
        private final int depth;
        private final String plugin;
        private final int severityCode;
        private final int code;
        private final String time;

        SubEntryHeader( int depth, String plugin, int severityCode, int code, String time )
        {
            this.depth = depth;
            this.plugin = plugin;
            this.severityCode = severityCode;
            this.code = code;
            this.time = time;
        }
    }

    private static boolean isDigits( String token )
    {
        if ( token.isEmpty() )
        {
            return false;
        }
        for ( int i = 0; i < token.length(); i++ )
        {
            if ( !Character.isDigit( token.charAt( i ) ) )
            {
                return false;
            }
        }
        return true;
    }

    private static String joinTokens( String[] tokens, int from )
    {
        final StringBuilder joined = new StringBuilder();
        for ( int i = from; i < tokens.length; i++ )
        {
            if ( i > from )
            {
                joined.append( ' ' );
            }
            joined.append( tokens[i] );
        }
        return joined.toString();
    }

    private static final class EntryBuilder
    {
        private final String time;
        private final ErrorLogSeverity severity;
        private final String plugin;
        private final int code;
        private final StringBuilder message = new StringBuilder();
        private boolean hasMessage;
        private final StringBuilder stack = new StringBuilder();
        private boolean stackStarted;
        private boolean stackHasLine;
        private boolean stackTruncated;

        EntryBuilder( String time, ErrorLogSeverity severity, String plugin, int code )
        {
            this.time = time;
            this.severity = severity;
            this.plugin = plugin;
            this.code = code;
        }

        void appendMessage( String text )
        {
            if ( hasMessage )
            {
                message.append( '\n' );
            }
            message.append( text );
            hasMessage = true;
        }

        void startStack()
        {
            stackStarted = true;
        }

        void appendStack( String line )
        {
            if ( stackTruncated )
            {
                return;
            }
            if ( stackHasLine )
            {
                if ( stack.length() >= MAX_STACK_CHARS )
                {
                    stackTruncated = true;
                    return;
                }
                stack.append( '\n' );
            }
            final int room = MAX_STACK_CHARS - stack.length();
            if ( line.length() <= room )
            {
                stack.append( line );
            }
            else
            {
                stack.append( line, 0, room );
                stackTruncated = true;
            }
            stackHasLine = true;
        }

        Entry build( boolean includeStack )
        {
            final String messageText = hasMessage ? withoutTrailingBlankLines( message ) : null;
            String stackText = null;
            boolean stackCut = false;
            if ( includeStack && stackStarted )
            {
                final String trimmed = withoutTrailingBlankLines( stack );
                if ( !trimmed.isEmpty() )
                {
                    stackText = trimmed;
                    stackCut = stackTruncated;
                }
            }
            return new Entry( time, severity, plugin, code, messageText, stackText, stackCut );
        }
    }

    /**
     * Drops blank lines at the end of a message or stack, keeping blank lines between
     * content lines. The log writer writes an empty line before every root entry, which
     * otherwise lands at the end of the preceding entry's continuation block.
     */
    private static String withoutTrailingBlankLines( CharSequence text )
    {
        int end = text.length();
        while ( end > 0 )
        {
            int lineStart = end;
            while ( lineStart > 0 && text.charAt( lineStart - 1 ) != '\n' )
            {
                lineStart--;
            }
            boolean blank = true;
            for ( int i = lineStart; i < end; i++ )
            {
                if ( !Character.isWhitespace( text.charAt( i ) ) )
                {
                    blank = false;
                    break;
                }
            }
            if ( !blank )
            {
                break;
            }
            end = lineStart == 0 ? 0 : lineStart - 1;
        }
        return text.subSequence( 0, end ).toString();
    }

    private static int parseMaxEntries( String value )
    {
        if ( value == null || value.isBlank() )
        {
            return DEFAULT_MAX_ENTRIES;
        }
        final int requested;
        try
        {
            requested = Integer.parseInt( value.trim() );
        }
        catch ( NumberFormatException e )
        {
            throw new IllegalArgumentException( "maxEntries must be an integer: '" + value + "'." );
        }
        if ( requested < 1 )
        {
            throw new IllegalArgumentException( "maxEntries must be at least 1: '" + value + "'." );
        }
        return Math.min( requested, MAX_ENTRIES );
    }

    private static ErrorLogSeverity parseSeverity( String value )
    {
        if ( value == null || value.isBlank() )
        {
            return null;
        }
        return switch ( value.trim().toUpperCase( Locale.ROOT ) )
        {
            case "ERROR" -> ErrorLogSeverity.ERROR;
            case "WARNING" -> ErrorLogSeverity.WARNING;
            case "INFO" -> ErrorLogSeverity.INFO;
            default -> throw new IllegalArgumentException( "severity must be ERROR, WARNING or INFO: '" + value + "'." );
        };
    }

    private static boolean parseBoolean( String name, String value, boolean defaultValue )
    {
        if ( value == null || value.isBlank() )
        {
            return defaultValue;
        }
        final String trimmed = value.trim();
        if ( "true".equalsIgnoreCase( trimmed ) )
        {
            return true;
        }
        if ( "false".equalsIgnoreCase( trimmed ) )
        {
            return false;
        }
        throw new IllegalArgumentException( name + " must be true or false: '" + value + "'." );
    }
}
