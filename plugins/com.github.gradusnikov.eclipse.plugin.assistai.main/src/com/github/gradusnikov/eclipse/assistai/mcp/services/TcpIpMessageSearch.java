package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSearchResponse.Hit;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSearchResponse.Part;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSearchResponse.Side;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSummary;

/**
 * Matches captured TCP/IP monitor messages against header and body patterns.
 * <p>
 * Names no WST type, so it can be tested without the TCP/IP Monitor plug-ins.
 */
final class TcpIpMessageSearch
{
    /** Bodies larger than this, after any unzip, are not searched by default. */
    static final int DEFAULT_MAX_BODY_BYTES = 1024 * 1024;

    private static final int SNIPPET_CONTEXT = 60;
    private static final int MAX_SNIPPET = 240;

    private TcpIpMessageSearch()
    {
    }

    /**
     * The bytes of one message. A side's header is null for protocols without headers,
     * and its body is then the whole capture.
     */
    record Capture(
        TcpIpMessageSummary summary,
        byte[] requestHeader,
        byte[] requestBody,
        byte[] responseHeader,
        byte[] responseBody
    )
    {
    }

    /**
     * What to look for. Every non-null pattern must match somewhere in the sides searched;
     * when both header patterns are given they must match the same header line.
     */
    record Criteria(
        Pattern headerName,
        Pattern headerValue,
        Pattern body,
        boolean searchRequest,
        boolean searchResponse,
        Charset charset,
        int maxBodyBytes
    )
    {
        boolean wantsHeader()
        {
            return headerName != null || headerValue != null;
        }
    }

    /**
     * @param matched whether every pattern matched
     * @param hits where they matched; empty when not matched
     * @param skippedBodies how many bodies were too large to search
     */
    record Result( boolean matched, List<Hit> hits, int skippedBodies )
    {
    }

    /** Thrown out of a regex match when the search's time budget is spent. */
    static final class TimedOut extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        TimedOut()
        {
            super( null, null, false, false );
        }
    }

    /**
     * A time budget a regex match can be held to. A pattern with catastrophic backtracking
     * never returns on its own; reading the text through {@link #guard(CharSequence)}
     * makes it throw {@link TimedOut} once the budget is spent.
     */
    static final class Deadline
    {
        private final long deadlineNanos;

        Deadline( Duration budget )
        {
            this.deadlineNanos = System.nanoTime() + budget.toNanos();
        }

        void check()
        {
            if ( System.nanoTime() - deadlineNanos > 0 )
            {
                throw new TimedOut();
            }
        }

        CharSequence guard( CharSequence text )
        {
            return new Guarded( text, this );
        }
    }

    /** Checks the deadline every 1024 character reads - often enough, cheap enough. */
    private static final class Guarded implements CharSequence
    {
        private final CharSequence text;
        private final Deadline deadline;
        private int reads;

        Guarded( CharSequence text, Deadline deadline )
        {
            this.text = text;
            this.deadline = deadline;
        }

        @Override
        public char charAt( int index )
        {
            if ( ( ++reads & 0x3FF ) == 0 )
            {
                deadline.check();
            }
            return text.charAt( index );
        }

        @Override
        public int length()
        {
            return text.length();
        }

        @Override
        public CharSequence subSequence( int start, int end )
        {
            return new Guarded( text.subSequence( start, end ), deadline );
        }

        @Override
        public String toString()
        {
            return text.toString();
        }
    }

    /**
     * @throws TimedOut when {@code deadline} passes during the match
     */
    static Result match( Capture capture, Criteria criteria, Deadline deadline )
    {
        deadline.check();
        List<Hit> headerHits = new ArrayList<>();
        List<Hit> bodyHits = new ArrayList<>();
        int skipped = 0;

        if ( criteria.searchRequest() )
        {
            skipped += searchSide( Side.REQUEST, capture.requestHeader(), capture.requestBody(), criteria, deadline,
                    headerHits, bodyHits );
        }
        if ( criteria.searchResponse() )
        {
            skipped += searchSide( Side.RESPONSE, capture.responseHeader(), capture.responseBody(), criteria, deadline,
                    headerHits, bodyHits );
        }

        boolean matched = ( !criteria.wantsHeader() || !headerHits.isEmpty() )
                && ( criteria.body() == null || !bodyHits.isEmpty() );
        List<Hit> hits = new ArrayList<>();
        if ( matched )
        {
            hits.addAll( headerHits );
            hits.addAll( bodyHits );
        }
        return new Result( matched, hits, skipped );
    }

    /** @return 1 when this side's body was too large to search, otherwise 0 */
    private static int searchSide( Side side, byte[] header, byte[] body, Criteria criteria, Deadline deadline,
            List<Hit> headerHits, List<Hit> bodyHits )
    {
        if ( criteria.wantsHeader() )
        {
            String line = headerLine( header, criteria, deadline );
            if ( line != null )
            {
                headerHits.add( new Hit( side, Part.HEADER, abbreviate( line ) ) );
            }
        }
        if ( criteria.body() == null || body == null )
        {
            return 0;
        }
        int limit = criteria.maxBodyBytes();
        byte[] unzipped = TcpIpPayloads.gunzip( body, limit == Integer.MAX_VALUE ? limit : limit + 1 );
        byte[] bytes = unzipped != null ? unzipped : body;
        if ( bytes.length > limit )
        {
            return 1;
        }
        String text = new String( bytes, criteria.charset() );
        Matcher matcher = criteria.body().matcher( deadline.guard( text ) );
        if ( matcher.find() )
        {
            bodyHits.add( new Hit( side, Part.BODY, snippet( text, matcher.start(), matcher.end() ) ) );
        }
        return 0;
    }

    /**
     * The first header line both header patterns match, or null. Line 0 is the request or
     * status line, not a header, so it is skipped.
     */
    static String headerLine( byte[] header, Criteria criteria, Deadline deadline )
    {
        if ( header == null )
        {
            return null;
        }
        String[] lines = new String( header, StandardCharsets.ISO_8859_1 ).split( "\r?\n" );
        for ( int i = 1; i < lines.length; i++ )
        {
            deadline.check();
            String line = lines[i];
            int colon = line.indexOf( ':' );
            if ( colon > 0
                    && found( criteria.headerName(), line.substring( 0, colon ).trim(), deadline )
                    && found( criteria.headerValue(), line.substring( colon + 1 ).trim(), deadline ) )
            {
                return line;
            }
        }
        return null;
    }

    private static boolean found( Pattern pattern, String text, Deadline deadline )
    {
        return pattern == null || pattern.matcher( deadline.guard( text ) ).find();
    }

    /** The text around a match, on one line, with {@code …} where it was cut. */
    static String snippet( String text, int start, int end )
    {
        int from = Math.max( 0, start - SNIPPET_CONTEXT );
        int to = Math.min( text.length(), Math.max( end, start ) + SNIPPET_CONTEXT );
        String window = text.substring( from, to ).replace( "\r", "" ).replace( "\n", "\\n" );
        return ( from > 0 ? "…" : "" ) + abbreviate( window ) + ( to < text.length() ? "…" : "" );
    }

    private static String abbreviate( String text )
    {
        return text.length() > MAX_SNIPPET ? text.substring( 0, MAX_SNIPPET ) + "…" : text;
    }
}
