package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSearchResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSearchResponse.Hit;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSearchResponse.Part;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSearchResponse.Side;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSummary;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TcpIpMessageSearch.Capture;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TcpIpMessageSearch.Criteria;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TcpIpMessageSearch.Deadline;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TcpIpMessageSearch.Result;

/**
 * Plain JUnit for {@link TcpIpMessageSearch} and {@link TcpIpMonitorService#search}.
 */
public class TcpIpMessageSearchTest
{
    private static final String REQUEST_HEADER = "POST /app/login HTTP/1.1\r\n"
            + "Host: 127.0.0.1:8080\r\n"
            + "Cookie: JSESSIONID=6E20C1124E0C\r\n"
            + "X-Trace: JSESSIONID-lookalike\r\n";
    private static final String RESPONSE_HEADER = "HTTP/1.1 200 OK\r\nContent-Type: text/xml;charset=UTF-8\r\n";

    @Test
    public void headerNameAndValue_mustMatchTheSameLine()
    {
        Capture capture = capture( REQUEST_HEADER, "user=jon", RESPONSE_HEADER, "<ok/>" );

        Result cookie = match( capture, criteria( "^cookie$", "JSESSIONID=", null, true, true ) );
        assertTrue( cookie.matched() );
        assertEquals( List.of( new Hit( Side.REQUEST, Part.HEADER, "Cookie: JSESSIONID=6E20C1124E0C" ) ), cookie.hits() );

        assertFalse( match( capture, criteria( "^X-Trace$", "JSESSIONID=", null, true, true ) ).matched(),
                "the value is on another header line" );
    }

    @Test
    public void headerName_skipsTheRequestLine()
    {
        Capture capture = capture( REQUEST_HEADER, null, RESPONSE_HEADER, null );

        assertFalse( match( capture, criteria( "POST", null, null, true, true ) ).matched() );
    }

    @Test
    public void headerValueAlone_matchesAnyHeader()
    {
        Capture capture = capture( REQUEST_HEADER, null, RESPONSE_HEADER, null );

        Result result = match( capture, criteria( null, "text/xml", null, true, true ) );

        assertTrue( result.matched() );
        assertEquals( Side.RESPONSE, result.hits().get( 0 ).side() );
    }

    @Test
    public void body_matchesWithASnippet()
    {
        Capture capture = capture( REQUEST_HEADER, "user=jon&pin=1234", RESPONSE_HEADER, "<ok/>" );

        Result result = match( capture, criteria( null, null, "pin=\\d+", true, true ) );

        assertTrue( result.matched() );
        assertEquals( List.of( new Hit( Side.REQUEST, Part.BODY, "user=jon&pin=1234" ) ), result.hits() );
    }

    @Test
    public void body_isUnzippedBeforeMatching() throws IOException
    {
        Capture capture = new Capture( summary( 0 ), null, null, bytes( RESPONSE_HEADER ),
                gzip( "{\"status\":\"declined\"}" ) );

        assertTrue( match( capture, criteria( null, null, "declined", true, true ) ).matched() );
    }

    @Test
    public void compressedBodies_useTheInflatedSizeLimit() throws IOException
    {
        Criteria criteria = new Criteria( null, null, Pattern.compile( "x" ), true, true, StandardCharsets.UTF_8, 5 );
        Capture capture = new Capture( summary( 0 ), null, gzip( "xxxxx" ), null, gzip( "xxxxxx" ) );

        Result result = match( capture, criteria );

        assertTrue( result.matched() );
        assertEquals( 1, result.skippedBodies() );
        assertEquals( List.of( new Hit( Side.REQUEST, Part.BODY, "xxxxx" ) ), result.hits() );
    }

    @Test
    public void everyPatternMustMatch()
    {
        Capture capture = capture( REQUEST_HEADER, "user=jon", RESPONSE_HEADER, "<ok/>" );

        Result result = match( capture, criteria( "^Cookie$", null, "nowhere", true, true ) );

        assertFalse( result.matched() );
        assertTrue( result.hits().isEmpty() );
    }

    @Test
    public void part_limitsWhichSideIsSearched()
    {
        Capture capture = capture( REQUEST_HEADER, "user=jon", RESPONSE_HEADER, "<declined/>" );

        assertFalse( match( capture, criteria( null, null, "declined", true, false ) ).matched() );
        assertTrue( match( capture, criteria( null, null, "declined", false, true ) ).matched() );
    }

    @Test
    public void bodiesOverTheLimit_areSkippedAndCounted()
    {
        Capture capture = capture( REQUEST_HEADER, "0123456789", RESPONSE_HEADER, null );
        Criteria criteria = new Criteria( null, null, Pattern.compile( "5" ), true, true, StandardCharsets.UTF_8, 5 );

        Result result = TcpIpMessageSearch.match( capture, criteria, deadline() );

        assertFalse( result.matched() );
        assertEquals( 1, result.skippedBodies() );
    }

    @Test
    public void tcpIpCaptures_haveNoHeadersButSearchTheirBodies()
    {
        Capture capture = new Capture( summary( 0 ), null, bytes( "HELO example" ), null, bytes( "250 OK" ) );

        assertFalse( match( capture, criteria( "Host", null, null, true, true ) ).matched() );
        assertTrue( match( capture, criteria( null, null, "^250", true, true ) ).matched() );
    }

    @Test
    public void snippet_cutsLongBodiesAndKeepsThemOnOneLine()
    {
        String text = "a".repeat( 100 ) + "\r\nneedle\n" + "b".repeat( 100 );
        int start = text.indexOf( "needle" );

        String snippet = TcpIpMessageSearch.snippet( text, start, start + 6 );

        assertTrue( snippet.startsWith( "…" ) );
        assertTrue( snippet.endsWith( "…" ) );
        assertTrue( snippet.contains( "\\nneedle\\n" ) );
        assertFalse( snippet.contains( "\r" ) );
    }

    @Test
    public void headerLine_isNullWithoutAHeader()
    {
        assertNull( TcpIpMessageSearch.headerLine( null, criteria( "Host", null, null, true, true ), deadline() ) );
    }

    /**
     * Driven by a spent budget rather than a slow pattern: the JDK's regex engine now
     * defuses the textbook catastrophic patterns, so none of them reliably runs long.
     */
    @Test
    public void guardedText_throwsMidMatchOnceTheBudgetIsSpent()
    {
        CharSequence guarded = spent().guard( "a".repeat( 5000 ) );

        assertThrows( TcpIpMessageSearch.TimedOut.class, () -> Pattern.compile( "b" ).matcher( guarded ).find() );
    }

    @Test
    public void search_reportsATimeoutAsARetryableDiagnostic()
    {
        Capture capture = capture( REQUEST_HEADER, "aaa", RESPONSE_HEADER, null );

        TcpIpMessageSearchResponse response = TcpIpMonitorService.search( List.of( capture, capture ),
                criteria( null, null, "a", true, true ), spent(), 50 );

        assertEquals( 0, response.scannedMessages() );
        assertEquals( DiagnosticCode.OPERATION_TIMED_OUT, response.diagnostics().get( 0 ).code() );
        assertTrue( response.diagnostics().get( 0 ).retryable() );
    }

    private static Deadline spent()
    {
        return new Deadline( Duration.ofSeconds( -1 ) );
    }

    @Test
    public void search_appliesTheLimit()
    {
        List<Capture> captures = List.of(
                capture( REQUEST_HEADER, "x", RESPONSE_HEADER, null ),
                capture( REQUEST_HEADER, "x", RESPONSE_HEADER, null ),
                capture( REQUEST_HEADER, "x", RESPONSE_HEADER, null ) );

        TcpIpMessageSearchResponse response = TcpIpMonitorService.search( captures,
                criteria( null, null, "x", true, true ), deadline(), 2 );

        assertEquals( 3, response.scannedMessages() );
        assertEquals( 3, response.totalMatches() );
        assertEquals( 2, response.matches().size() );
        assertTrue( response.truncated() );
        assertTrue( response.diagnostics().isEmpty() );
    }

    private static Result match( Capture capture, Criteria criteria )
    {
        return TcpIpMessageSearch.match( capture, criteria, deadline() );
    }

    private static Deadline deadline()
    {
        return new Deadline( Duration.ofSeconds( 10 ) );
    }

    private static Criteria criteria( String headerName, String headerValue, String body, boolean request,
            boolean response )
    {
        return new Criteria( compile( headerName ), compile( headerValue ), compile( body ), request, response,
                StandardCharsets.UTF_8, TcpIpMessageSearch.DEFAULT_MAX_BODY_BYTES );
    }

    private static Pattern compile( String regex )
    {
        return regex == null ? null : Pattern.compile( regex, Pattern.CASE_INSENSITIVE );
    }

    private static Capture capture( String requestHeader, String requestBody, String responseHeader,
            String responseBody )
    {
        return new Capture( summary( 0 ), bytes( requestHeader ), bytes( requestBody ), bytes( responseHeader ),
                bytes( responseBody ) );
    }

    private static byte[] bytes( String text )
    {
        return text == null ? null : text.getBytes( StandardCharsets.UTF_8 );
    }

    private static byte[] gzip( String text ) throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try ( GZIPOutputStream zip = new GZIPOutputStream( out ) )
        {
            zip.write( bytes( text ) );
        }
        return out.toByteArray();
    }

    private static TcpIpMessageSummary summary( int index )
    {
        return new TcpIpMessageSummary( index, null, "2026-12-02T00:00:00Z", 10, "HTTP", "POST /app/login", 8081,
                "127.0.0.1", 8080, 0, 0 );
    }
}
