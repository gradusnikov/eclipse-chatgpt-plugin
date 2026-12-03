package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.nio.charset.Charset;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.e4.ui.di.UISynchronize;

import com.github.gradusnikov.eclipse.assistai.mcp.results.Diagnostic;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSearchResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSummary;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorViewResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorViewState;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpViewerListResponse;

import jakarta.inject.Inject;

/**
 * Manages the WST TCP/IP monitors, reads what they captured, and drives the TCP/IP
 * Monitor view.
 * <p>
 * The TCP/IP Monitor plug-ins are an optional dependency. This class names no WST type,
 * so it loads without them; every call first checks they are wired in and answers
 * {@link DiagnosticCode#TCPIP_MONITOR_UNAVAILABLE} when they are not. The WST calls
 * themselves live in {@link TcpIpMonitorBridge}.
 */
@Creatable
public class TcpIpMonitorService
{
    /** A class from each optional bundle, loaded to prove that bundle is wired to this one. */
    private static final String CORE_PROBE = "org.eclipse.wst.internet.monitor.core.internal.provisional.MonitorCore";
    private static final String UI_PROBE = "org.eclipse.wst.internet.monitor.ui.internal.provisional.MonitorUICore";

    public static final int DEFAULT_MESSAGE_LIMIT = 50;
    public static final int DEFAULT_MAX_CHARS = 20_000;

    /** How long one search may run before it stops and reports what it found so far. */
    static final Duration SEARCH_BUDGET = Duration.ofSeconds( 20 );

    /**
     * Monitor settings for a create or an update. A null field keeps the current value on
     * an update, and the monitor's default on a create.
     */
    public record MonitorSettings(
        Integer localPort,
        String remoteHost,
        Integer remotePort,
        String protocol,
        Integer timeoutMs,
        Boolean autoStart
    )
    {
    }

    /** The order {@link #listMessages} returns messages in. */
    public enum MessageOrder
    {
        /** Capture order - the order the view lists them in unsorted. */
        TIME,

        /** Response time - the order of the view's "sort by response time". */
        RESPONSE_TIME
    }

    /** Which sides of a message {@link #getMessage} decodes. */
    public enum MessagePart
    {
        REQUEST,
        RESPONSE,
        BOTH
    }

    @Inject
    UISynchronize sync;

    // --- monitors ---

    public TcpIpMonitorListResponse listMonitors()
    {
        return unavailable()
                .map( TcpIpMonitorListResponse::failed )
                .orElseGet( () -> new TcpIpMonitorListResponse( TcpIpMonitorBridge.listMonitors(),
                        TcpIpMonitorBridge.listProtocols(), viewState(), List.of() ) );
    }

    /**
     * @param startNow whether to start listening once the monitor is saved
     */
    public TcpIpMonitorResponse createMonitor( MonitorSettings settings, boolean startNow )
    {
        return monitorCall( () -> TcpIpMonitorBridge.createMonitor( settings, startNow ) );
    }

    public TcpIpMonitorResponse updateMonitor( String monitorRef, MonitorSettings settings )
    {
        return monitorCall( () -> TcpIpMonitorBridge.updateMonitor( monitorRef, settings ) );
    }

    public TcpIpMonitorResponse deleteMonitor( String monitorRef )
    {
        return monitorCall( () -> TcpIpMonitorBridge.deleteMonitor( monitorRef ) );
    }

    public TcpIpMonitorResponse startMonitor( String monitorRef )
    {
        return monitorCall( () -> TcpIpMonitorBridge.startMonitor( monitorRef ) );
    }

    public TcpIpMonitorResponse stopMonitor( String monitorRef )
    {
        return monitorCall( () -> TcpIpMonitorBridge.stopMonitor( monitorRef ) );
    }

    // --- messages ---

    /**
     * @param monitorRef a monitor id or local port to keep only its messages; null for all
     * @param descending whether to put the newest, or the slowest, first
     * @param limit the most messages to return
     */
    public TcpIpMessageListResponse listMessages( String monitorRef, MessageOrder order, boolean descending, int limit )
    {
        Optional<Diagnostic> unavailable = unavailable();
        if ( unavailable.isPresent() )
        {
            return TcpIpMessageListResponse.failed( unavailable.get() );
        }
        List<TcpIpMessageSummary> matching = TcpIpMonitorBridge.listMessages().stream()
                .filter( message -> matchesMonitor( message, monitorRef ) )
                .sorted( comparator( order, descending ) )
                .toList();
        boolean truncated = matching.size() > limit;
        return new TcpIpMessageListResponse( matching.size(),
                truncated ? matching.subList( 0, limit ) : matching, truncated, List.of() );
    }

    /**
     * @param encoding a charset name or {@code base64}; null for UTF-8
     * @throws IllegalArgumentException when {@code encoding} names no supported charset
     */
    public TcpIpMessageResponse getMessage( int messageIndex, MessagePart part, boolean includeHeaders,
            String encoding, int maxChars )
    {
        String resolvedEncoding = TcpIpPayloads.resolveEncoding( encoding );
        return unavailable()
                .map( TcpIpMessageResponse::failed )
                .orElseGet( () -> TcpIpMonitorBridge.getMessage( messageIndex, part != MessagePart.RESPONSE,
                        part != MessagePart.REQUEST, includeHeaders, resolvedEncoding, maxChars ) );
    }

    /**
     * Messages whose headers or body match the given patterns, in the order asked for.
     * <p>
     * The search stops after {@link #SEARCH_BUDGET} and reports what it found so far with
     * {@link DiagnosticCode#OPERATION_TIMED_OUT}, because a pattern with catastrophic
     * backtracking would otherwise never return.
     *
     * @param headerName a regex for a header's name; null for any
     * @param headerValue a regex for a header's value; with {@code headerName}, the same
     *            header line must match both
     * @param body a regex for the body, decoded as {@link #getMessage} decodes it
     * @param maxBodyBytes bodies larger than this, after any unzip, are skipped; null for
     *            {@value TcpIpMessageSearch#DEFAULT_MAX_BODY_BYTES}
     * @throws IllegalArgumentException when no pattern is given, a pattern does not
     *             compile, or {@code encoding} is base64 or no supported charset
     */
    public TcpIpMessageSearchResponse searchMessages( String monitorRef, String headerName, String headerValue,
            String body, MessagePart part, boolean caseInsensitive, String encoding, Integer maxBodyBytes,
            MessageOrder order, boolean descending, int limit )
    {
        if ( headerName == null && headerValue == null && body == null )
        {
            throw new IllegalArgumentException( "Give at least one of 'headerName', 'headerValue' or 'body'." );
        }
        String resolvedEncoding = TcpIpPayloads.resolveEncoding( encoding );
        if ( TcpIpPayloads.BASE64.equals( resolvedEncoding ) )
        {
            throw new IllegalArgumentException( "Invalid 'encoding': base64 cannot be searched; name a charset." );
        }
        int flags = caseInsensitive ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0;
        TcpIpMessageSearch.Criteria criteria = new TcpIpMessageSearch.Criteria(
                compile( "headerName", headerName, flags ),
                compile( "headerValue", headerValue, flags ),
                compile( "body", body, flags ),
                part != MessagePart.RESPONSE,
                part != MessagePart.REQUEST,
                Charset.forName( resolvedEncoding ),
                maxBodyBytes == null ? TcpIpMessageSearch.DEFAULT_MAX_BODY_BYTES : maxBodyBytes );

        Optional<Diagnostic> unavailable = unavailable();
        if ( unavailable.isPresent() )
        {
            return TcpIpMessageSearchResponse.failed( unavailable.get() );
        }

        List<TcpIpMessageSearch.Capture> candidates = TcpIpMonitorBridge.captures().stream()
                .filter( capture -> matchesMonitor( capture.summary(), monitorRef ) )
                .sorted( Comparator.comparing( TcpIpMessageSearch.Capture::summary, comparator( order, descending ) ) )
                .toList();
        return search( candidates, criteria, new TcpIpMessageSearch.Deadline( SEARCH_BUDGET ), limit );
    }

    static TcpIpMessageSearchResponse search( List<TcpIpMessageSearch.Capture> candidates,
            TcpIpMessageSearch.Criteria criteria, TcpIpMessageSearch.Deadline deadline, int limit )
    {
        List<TcpIpMessageSearchResponse.Match> matches = new ArrayList<>();
        int totalMatches = 0;
        int scanned = 0;
        int skipped = 0;
        boolean timedOut = false;
        for ( TcpIpMessageSearch.Capture capture : candidates )
        {
            try
            {
                TcpIpMessageSearch.Result result = TcpIpMessageSearch.match( capture, criteria, deadline );
                scanned++;
                skipped += result.skippedBodies();
                if ( result.matched() )
                {
                    totalMatches++;
                    if ( matches.size() < limit )
                    {
                        matches.add( new TcpIpMessageSearchResponse.Match( capture.summary(), result.hits() ) );
                    }
                }
            }
            catch ( TcpIpMessageSearch.TimedOut e )
            {
                timedOut = true;
                break;
            }
        }
        List<Diagnostic> diagnostics = timedOut
                ? List.of( Diagnostic.retryable( DiagnosticCode.OPERATION_TIMED_OUT,
                        "The search ran out of time after searching " + scanned + " of " + candidates.size()
                                + " messages; the matches are from those. Narrow it with 'monitor', a simpler "
                                + "pattern, or a lower 'maxBodyBytes'." ) )
                : List.of();
        return new TcpIpMessageSearchResponse( scanned, totalMatches, matches, totalMatches > limit, skipped, diagnostics );
    }

    private static Pattern compile( String name, String regex, int flags )
    {
        if ( regex == null )
        {
            return null;
        }
        try
        {
            return Pattern.compile( regex, flags );
        }
        catch ( PatternSyntaxException e )
        {
            throw new IllegalArgumentException( "Invalid '" + name + "': " + e.getDescription() + " near index "
                    + e.getIndex() + " in '" + regex + "'." );
        }
    }

    public TcpIpViewerListResponse listViewers()
    {
        return unavailable()
                .map( TcpIpViewerListResponse::failed )
                .orElseGet( () -> new TcpIpViewerListResponse( TcpIpMonitorBridge.listViewers(), List.of() ) );
    }

    // --- the view ---

    /**
     * Shows a message in the TCP/IP Monitor view, optionally with chosen viewers.
     *
     * @param requestViewer a request viewer id from {@link #listViewers()}; null to keep the
     *            message's current one
     * @param responseViewer a response viewer id; null to keep the current one
     */
    public TcpIpMonitorViewResponse showMessage( int messageIndex, String requestViewer, String responseViewer )
    {
        Optional<Diagnostic> unavailable = unavailable();
        if ( unavailable.isPresent() )
        {
            return TcpIpMonitorViewResponse.failed( null, unavailable.get() );
        }
        Optional<Diagnostic> failure = TcpIpMonitorBridge.showMessage( messageIndex, requestViewer, responseViewer );
        // The view selects in a UI runnable of its own; reading the state in a later one
        // sees the view it opened.
        TcpIpMonitorViewState view = viewState();
        if ( failure.isPresent() )
        {
            return TcpIpMonitorViewResponse.failed( view, failure.get() );
        }
        return new TcpIpMonitorViewResponse( view, messageIndex, requestViewer, responseViewer, !view.pinned(),
                List.of() );
    }

    public TcpIpMonitorViewResponse setSortedByResponseTime( boolean sorted )
    {
        Optional<Diagnostic> unavailable = unavailable();
        if ( unavailable.isPresent() )
        {
            return TcpIpMonitorViewResponse.failed( null, unavailable.get() );
        }
        Optional<Diagnostic> failure = onUiThread( () -> TcpIpMonitorBridge.setSortedByResponseTime( sorted ) );
        // The view's sort action applies the sort in a UI runnable it queues itself.
        TcpIpMonitorViewState view = viewState();
        return failure.map( d -> TcpIpMonitorViewResponse.failed( view, d ) )
                .orElseGet( () -> TcpIpMonitorViewResponse.of( view ) );
    }

    public TcpIpMonitorViewResponse setPinned( boolean pinned )
    {
        Optional<Diagnostic> unavailable = unavailable();
        if ( unavailable.isPresent() )
        {
            return TcpIpMonitorViewResponse.failed( null, unavailable.get() );
        }
        sync.syncExec( () -> TcpIpMonitorBridge.setPinned( pinned ) );
        return TcpIpMonitorViewResponse.of( viewState() );
    }

    public TcpIpMonitorViewResponse clearMessages()
    {
        Optional<Diagnostic> unavailable = unavailable();
        if ( unavailable.isPresent() )
        {
            return TcpIpMonitorViewResponse.failed( null, unavailable.get() );
        }
        sync.syncExec( TcpIpMonitorBridge::clearMessages );
        return TcpIpMonitorViewResponse.of( viewState() );
    }

    // --- helpers ---

    /**
     * Empty when the TCP/IP Monitor plug-ins are wired to this bundle. A bundle that is
     * installed but was not there when this one resolved is not wired, so the check loads
     * a class through this bundle rather than asking whether the bundle exists.
     */
    Optional<Diagnostic> unavailable()
    {
        ClassLoader loader = getClass().getClassLoader();
        try
        {
            Class.forName( CORE_PROBE, false, loader );
            Class.forName( UI_PROBE, false, loader );
            return Optional.empty();
        }
        catch ( ClassNotFoundException | LinkageError e )
        {
            return Optional.of( Diagnostic.fatal( DiagnosticCode.TCPIP_MONITOR_UNAVAILABLE,
                    "The TCP/IP Monitor plug-ins (org.eclipse.wst.internet.monitor.core and .ui) are not "
                            + "available to AssistAI. Install the Eclipse Web Tools Platform server tools, "
                            + "then restart Eclipse." ) );
        }
    }

    private TcpIpMonitorResponse monitorCall( Supplier<TcpIpMonitorResponse> call )
    {
        return unavailable()
                .map( d -> TcpIpMonitorResponse.failed( null, d ) )
                .orElseGet( call );
    }

    private TcpIpMonitorViewState viewState()
    {
        return onUiThread( TcpIpMonitorBridge::viewState );
    }

    private <T> T onUiThread( Supplier<T> supplier )
    {
        AtomicReference<T> result = new AtomicReference<>();
        sync.syncExec( () -> result.set( supplier.get() ) );
        return result.get();
    }

    /** Whether the message came through the monitor {@code monitorRef} names; null or blank matches all. */
    static boolean matchesMonitor( TcpIpMessageSummary message, String monitorRef )
    {
        return monitorRef == null || monitorRef.isBlank()
                || TcpIpMonitorHandles.matches( monitorRef, message.monitorId(), message.localPort(),
                        message.remoteHost(), message.remotePort() );
    }

    static Comparator<TcpIpMessageSummary> comparator( MessageOrder order, boolean descending )
    {
        Comparator<TcpIpMessageSummary> comparator = order == MessageOrder.RESPONSE_TIME
                ? Comparator.comparingLong( TcpIpMessageSummary::responseTimeMs )
                        .thenComparingInt( TcpIpMessageSummary::messageIndex )
                : Comparator.comparingInt( TcpIpMessageSummary::messageIndex );
        return descending ? comparator.reversed() : comparator;
    }
}
