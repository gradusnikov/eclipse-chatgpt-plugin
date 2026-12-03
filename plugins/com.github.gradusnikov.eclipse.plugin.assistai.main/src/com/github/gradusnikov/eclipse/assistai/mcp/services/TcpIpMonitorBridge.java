package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IConfigurationElement;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.IContributionItem;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.wst.internet.monitor.core.internal.MonitorPlugin;
import org.eclipse.wst.internet.monitor.core.internal.ProtocolAdapter;
import org.eclipse.wst.internet.monitor.core.internal.http.HTTPRequest;
import org.eclipse.wst.internet.monitor.core.internal.provisional.IMonitor;
import org.eclipse.wst.internet.monitor.core.internal.provisional.IMonitorWorkingCopy;
import org.eclipse.wst.internet.monitor.core.internal.provisional.MonitorCore;
import org.eclipse.wst.internet.monitor.core.internal.provisional.Request;
import org.eclipse.wst.internet.monitor.ui.internal.Messages;
import org.eclipse.wst.internet.monitor.ui.internal.MonitorUIPlugin;
import org.eclipse.wst.internet.monitor.ui.internal.provisional.MonitorUICore;
import org.eclipse.wst.internet.monitor.ui.internal.view.MonitorView;

import com.github.gradusnikov.eclipse.assistai.mcp.results.Diagnostic;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSummary;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorInfo;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorResponse.Outcome;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorViewState;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpViewerListResponse;

/**
 * Everything that touches the WST TCP/IP Monitor plug-ins.
 * <p>
 * The plug-ins are an optional dependency. Keeping every WST type in this one class lets
 * {@link TcpIpMonitorService} load, and report them missing, in an Eclipse that does not
 * have them. Nothing outside this class may name a WST type.
 * <p>
 * The monitor API is all {@code internal.provisional} or {@code internal}: WST never
 * published a public one. What this class relies on was read from the installed bundles.
 * <p>
 * Methods marked "UI thread" must be called on it; the others may be called from any thread.
 */
@SuppressWarnings( "restriction" )
final class TcpIpMonitorBridge
{
    static final String VIEW_ID = "org.eclipse.wst.internet.monitor.view";

    private static final String UI_BUNDLE = "org.eclipse.wst.internet.monitor.ui";
    private static final String VIEWERS_EXTENSION_POINT = "viewers";

    /** The Request properties the view reads to pick a message's viewers when it is selected. */
    private static final String REQUEST_VIEWER_PROPERTY = "request-viewer";
    private static final String RESPONSE_VIEWER_PROPERTY = "response-viewer";

    private TcpIpMonitorBridge()
    {
    }

    // --- monitors ---

    static List<TcpIpMonitorInfo> listMonitors()
    {
        return monitors().stream().map( TcpIpMonitorBridge::toInfo ).toList();
    }

    static List<String> listProtocols()
    {
        return Arrays.stream( MonitorPlugin.getInstance().getProtocolAdapters() )
                .map( ProtocolAdapter::getId )
                .sorted()
                .toList();
    }

    static TcpIpMonitorResponse createMonitor( TcpIpMonitorService.MonitorSettings settings, boolean startNow )
    {
        IMonitorWorkingCopy copy = MonitorCore.createMonitor();
        copy.setProtocol( settings.protocol() != null ? settings.protocol() : MonitorPlugin.getInstance().getDefaultType() );
        apply( copy, settings );

        Optional<Diagnostic> invalid = validate( copy, settings.protocol(), null );
        if ( invalid.isPresent() )
        {
            return TcpIpMonitorResponse.failed( null, invalid.get() );
        }

        IMonitor monitor;
        try
        {
            monitor = copy.save();
        }
        catch ( CoreException e )
        {
            return TcpIpMonitorResponse.failed( null, Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "The monitor could not be saved: " + e.getMessage() ) );
        }

        if ( !startNow )
        {
            return TcpIpMonitorResponse.of( Outcome.CREATED, toInfo( monitor ) );
        }
        return start( monitor )
                .map( failure -> TcpIpMonitorResponse.failed( toInfo( monitor ), failure ) )
                .orElseGet( () -> TcpIpMonitorResponse.of( Outcome.CREATED, toInfo( monitor ) ) );
    }

    /**
     * Saves the changed settings. A running monitor is stopped for the save and started
     * again afterwards, because its listening socket is bound to the old settings.
     */
    static TcpIpMonitorResponse updateMonitor( String monitorRef, TcpIpMonitorService.MonitorSettings settings )
    {
        Optional<IMonitor> found = findMonitor( monitorRef );
        if ( found.isEmpty() )
        {
            return TcpIpMonitorResponse.failed( null, notFound( monitorRef ) );
        }
        IMonitor monitor = found.get();

        IMonitorWorkingCopy copy = monitor.createWorkingCopy();
        if ( settings.protocol() != null )
        {
            copy.setProtocol( settings.protocol() );
        }
        apply( copy, settings );

        Optional<Diagnostic> invalid = validate( copy, settings.protocol(), monitor );
        if ( invalid.isPresent() )
        {
            return TcpIpMonitorResponse.failed( toInfo( monitor ), invalid.get() );
        }

        boolean wasRunning = monitor.isRunning();
        if ( wasRunning )
        {
            monitor.stop();
        }

        IMonitor saved;
        try
        {
            saved = copy.save();
        }
        catch ( CoreException e )
        {
            if ( wasRunning )
            {
                start( monitor );
            }
            return TcpIpMonitorResponse.failed( toInfo( monitor ), Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "The monitor could not be saved: " + e.getMessage() ) );
        }

        if ( !wasRunning )
        {
            return TcpIpMonitorResponse.of( Outcome.UPDATED, toInfo( saved ) );
        }
        return start( saved )
                .map( failure -> TcpIpMonitorResponse.failed( toInfo( saved ), failure ) )
                .orElseGet( () -> TcpIpMonitorResponse.of( Outcome.UPDATED, toInfo( saved ) ) );
    }

    static TcpIpMonitorResponse deleteMonitor( String monitorRef )
    {
        Optional<IMonitor> found = findMonitor( monitorRef );
        if ( found.isEmpty() )
        {
            return TcpIpMonitorResponse.failed( null, notFound( monitorRef ) );
        }
        IMonitor monitor = found.get();
        TcpIpMonitorInfo before = toInfo( monitor );
        if ( monitor.isRunning() )
        {
            monitor.stop();
        }
        monitor.delete();
        return TcpIpMonitorResponse.of( Outcome.DELETED, before );
    }

    static TcpIpMonitorResponse startMonitor( String monitorRef )
    {
        Optional<IMonitor> found = findMonitor( monitorRef );
        if ( found.isEmpty() )
        {
            return TcpIpMonitorResponse.failed( null, notFound( monitorRef ) );
        }
        IMonitor monitor = found.get();
        if ( monitor.isRunning() )
        {
            return TcpIpMonitorResponse.of( Outcome.ALREADY_RUNNING, toInfo( monitor ) );
        }
        return start( monitor )
                .map( failure -> TcpIpMonitorResponse.failed( toInfo( monitor ), failure ) )
                .orElseGet( () -> TcpIpMonitorResponse.of( Outcome.STARTED, toInfo( monitor ) ) );
    }

    static TcpIpMonitorResponse stopMonitor( String monitorRef )
    {
        Optional<IMonitor> found = findMonitor( monitorRef );
        if ( found.isEmpty() )
        {
            return TcpIpMonitorResponse.failed( null, notFound( monitorRef ) );
        }
        IMonitor monitor = found.get();
        if ( !monitor.isRunning() )
        {
            return TcpIpMonitorResponse.of( Outcome.ALREADY_STOPPED, toInfo( monitor ) );
        }
        monitor.stop();
        return TcpIpMonitorResponse.of( Outcome.STOPPED, toInfo( monitor ) );
    }

    // --- messages ---

    /**
     * Every captured message, in capture order. Reading them starts the monitor UI
     * plug-in if nothing has yet, and only a started UI plug-in records messages.
     */
    static List<TcpIpMessageSummary> listMessages()
    {
        Request[] requests = MonitorUICore.getRequests();
        List<TcpIpMessageSummary> summaries = new ArrayList<>( requests.length );
        for ( int i = 0; i < requests.length; i++ )
        {
            summaries.add( toSummary( i, requests[i] ) );
        }
        return summaries;
    }

    /**
     * Every captured message with its raw bytes, in capture order, for searching. The
     * arrays are the monitor's own; callers must not change them.
     */
    static List<TcpIpMessageSearch.Capture> captures()
    {
        Request[] requests = MonitorUICore.getRequests();
        List<TcpIpMessageSearch.Capture> captures = new ArrayList<>( requests.length );
        for ( int i = 0; i < requests.length; i++ )
        {
            Request request = requests[i];
            boolean http = request instanceof HTTPRequest;
            captures.add( new TcpIpMessageSearch.Capture(
                    toSummary( i, request ),
                    http ? request.getRequest( Request.TRANSPORT ) : null,
                    request.getRequest( http ? Request.CONTENT : Request.ALL ),
                    http ? request.getResponse( Request.TRANSPORT ) : null,
                    request.getResponse( http ? Request.CONTENT : Request.ALL ) ) );
        }
        return captures;
    }

    /**
     * @param encoding a value {@link TcpIpPayloads#resolveEncoding(String)} returned
     */
    static TcpIpMessageResponse getMessage( int messageIndex, boolean includeRequest, boolean includeResponse,
            boolean includeHeaders, String encoding, int maxChars )
    {
        Request[] requests = MonitorUICore.getRequests();
        if ( messageIndex < 0 || messageIndex >= requests.length )
        {
            return TcpIpMessageResponse.failed( noMessage( messageIndex, requests.length ) );
        }
        Request request = requests[messageIndex];

        // Only an HTTP request splits into header and body; any other Request returns the
        // whole capture whatever part is asked for.
        boolean http = request instanceof HTTPRequest;
        TcpIpMessageResponse.Payload requestPayload = includeRequest
                ? TcpIpPayloads.decode(
                        http && includeHeaders ? request.getRequest( Request.TRANSPORT ) : null,
                        request.getRequest( http ? Request.CONTENT : Request.ALL ),
                        encoding, maxChars )
                : null;
        TcpIpMessageResponse.Payload responsePayload = includeResponse
                ? TcpIpPayloads.decode(
                        http && includeHeaders ? request.getResponse( Request.TRANSPORT ) : null,
                        request.getResponse( http ? Request.CONTENT : Request.ALL ),
                        encoding, maxChars )
                : null;
        return new TcpIpMessageResponse( toSummary( messageIndex, request ), requestPayload, responsePayload,
                List.of() );
    }

    /**
     * Stores the chosen viewers on the message and asks the view to select it. The view
     * applies a message's stored viewers when it is selected; a pinned view does not
     * select, and keeps the viewers for the next time the user selects it.
     */
    static Optional<Diagnostic> showMessage( int messageIndex, String requestViewer, String responseViewer )
    {
        Request[] requests = MonitorUICore.getRequests();
        if ( messageIndex < 0 || messageIndex >= requests.length )
        {
            return Optional.of( noMessage( messageIndex, requests.length ) );
        }
        Request request = requests[messageIndex];

        List<TcpIpViewerListResponse.Viewer> viewers = listViewers();
        Optional<Diagnostic> badViewer = checkViewer( viewers, requestViewer, true )
                .or( () -> checkViewer( viewers, responseViewer, false ) );
        if ( badViewer.isPresent() )
        {
            return badViewer;
        }
        if ( ( requestViewer != null || responseViewer != null ) && request.getMonitor() == null )
        {
            // Request.setProperty notifies its monitor unconditionally.
            return Optional.of( Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE,
                    "Message " + messageIndex + " belongs to no monitor, so its viewers cannot be set." ) );
        }

        if ( requestViewer != null )
        {
            request.setProperty( REQUEST_VIEWER_PROPERTY, requestViewer );
        }
        if ( responseViewer != null )
        {
            request.setProperty( RESPONSE_VIEWER_PROPERTY, responseViewer );
        }
        MonitorView.open( request );
        return Optional.empty();
    }

    static List<TcpIpViewerListResponse.Viewer> listViewers()
    {
        IConfigurationElement[] elements = Platform.getExtensionRegistry()
                .getConfigurationElementsFor( UI_BUNDLE, VIEWERS_EXTENSION_POINT );
        return Arrays.stream( elements ).map( TcpIpMonitorBridge::toViewer ).toList();
    }

    // --- the view ---

    /** UI thread. */
    static TcpIpMonitorViewState viewState()
    {
        MonitorView view = MonitorView.view;
        Boolean sorted = view == null
                ? null
                : findToolbarAction( view, Messages.actionSortByResponseTime ).map( IAction::isChecked ).orElse( null );
        return new TcpIpMonitorViewState( view != null, MonitorUIPlugin.getPinViewPreference(), sorted,
                MonitorUICore.getRequests().length );
    }

    /**
     * UI thread. Runs the view's own sort toggle when it is not already in the asked
     * state, opening the view first because the sort belongs to the open view. The toggle
     * finishes in a later UI runnable, so read the state back in a later one too.
     */
    static Optional<Diagnostic> setSortedByResponseTime( boolean sorted )
    {
        Optional<Diagnostic> notOpened = MonitorView.view == null ? openView() : Optional.empty();
        if ( notOpened.isPresent() )
        {
            return notOpened;
        }
        Optional<IAction> sortAction = Optional.ofNullable( MonitorView.view )
                .flatMap( view -> findToolbarAction( view, Messages.actionSortByResponseTime ) );
        if ( sortAction.isEmpty() )
        {
            return Optional.of( Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "The TCP/IP Monitor view has no 'sort by response time' action." ) );
        }
        if ( sortAction.get().isChecked() != sorted )
        {
            sortAction.get().run();
        }
        return Optional.empty();
    }

    /**
     * UI thread. Sets the pin preference directly rather than running the view's pin
     * action, which only flips it, and keeps the open view's pin button in step - the
     * view always creates that button unchecked, whatever the preference.
     */
    static void setPinned( boolean pinned )
    {
        MonitorUIPlugin.setPinViewPreference( pinned );
        Optional.ofNullable( MonitorView.view )
                .flatMap( view -> findToolbarAction( view, Messages.actionPin ) )
                .ifPresent( pin -> pin.setChecked( pinned ) );
    }

    /** UI thread. Runs the view's own clear action when the view is open, so its tree empties too. */
    static void clearMessages()
    {
        Optional<IAction> clearAction = Optional.ofNullable( MonitorView.view )
                .flatMap( view -> findToolbarAction( view, Messages.actionClearToolTip ) );
        if ( clearAction.isPresent() )
        {
            clearAction.get().run();
        }
        else
        {
            MonitorUIPlugin.getInstance().clearRequests();
        }
    }

    // --- helpers ---

    private static List<IMonitor> monitors()
    {
        IMonitor[] monitors = MonitorCore.getMonitors();
        return monitors == null ? List.of() : List.of( monitors );
    }

    /**
     * The one monitor {@code monitorRef} names - see {@link TcpIpMonitorHandles#matches}.
     * Empty when it names none, or more than one; {@link #notFound(String)} says which.
     */
    private static Optional<IMonitor> findMonitor( String monitorRef )
    {
        List<IMonitor> named = named( monitorRef );
        return named.size() == 1 ? Optional.of( named.get( 0 ) ) : Optional.empty();
    }

    private static List<IMonitor> named( String monitorRef )
    {
        return monitors().stream()
                .filter( m -> TcpIpMonitorHandles.matches( monitorRef, m.getId(), m.getLocalPort(), m.getRemoteHost(),
                        m.getRemotePort() ) )
                .toList();
    }

    private static void apply( IMonitorWorkingCopy copy, TcpIpMonitorService.MonitorSettings settings )
    {
        if ( settings.localPort() != null )
        {
            copy.setLocalPort( settings.localPort() );
        }
        if ( settings.remoteHost() != null )
        {
            copy.setRemoteHost( settings.remoteHost() );
        }
        if ( settings.remotePort() != null )
        {
            copy.setRemotePort( settings.remotePort() );
        }
        if ( settings.timeoutMs() != null )
        {
            copy.setTimeout( settings.timeoutMs() );
        }
        if ( settings.autoStart() != null )
        {
            copy.setAutoStart( settings.autoStart() );
        }
    }

    /**
     * The monitor's own validation, plus two checks it is not known to make: the protocol
     * must be one an adapter is installed for, and no other monitor may use the local port.
     *
     * @param self the monitor being edited, or null for a new one. Compared by identity:
     *            WST never assigns ids, so every monitor made in the Eclipse UI has a null id
     *            and ids cannot tell monitors apart
     */
    private static Optional<Diagnostic> validate( IMonitorWorkingCopy copy, String protocol, IMonitor self )
    {
        List<String> protocols = listProtocols();
        if ( protocol != null && !protocols.contains( protocol ) )
        {
            return Optional.of( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "Unknown protocol '" + protocol + "'. Installed protocols: " + String.join( ", ", protocols ) + "." ) );
        }
        Optional<IMonitor> clash = monitors().stream()
                .filter( m -> m != self )
                .filter( m -> m.getLocalPort() == copy.getLocalPort() )
                .findFirst();
        if ( clash.isPresent() )
        {
            return Optional.of( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "Local port " + copy.getLocalPort() + " is already used by the monitor forwarding to "
                            + clash.get().getRemoteHost() + ":" + clash.get().getRemotePort() + "." ) );
        }
        IStatus status = copy.validate();
        if ( status != null && !status.isOK() )
        {
            return Optional.of( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR, status.getMessage() ) );
        }
        return Optional.empty();
    }

    private static Optional<Diagnostic> start( IMonitor monitor )
    {
        try
        {
            monitor.start();
            return Optional.empty();
        }
        catch ( CoreException e )
        {
            return Optional.of( Diagnostic.retryable( DiagnosticCode.MONITOR_START_FAILED,
                    "The monitor on local port " + monitor.getLocalPort() + " could not start: " + e.getMessage() ) );
        }
    }

    /** UI thread. */
    private static Optional<Diagnostic> openView()
    {
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        IWorkbenchPage page = window == null ? null : window.getActivePage();
        if ( page == null )
        {
            return Optional.of( Diagnostic.retryable( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE,
                    "There is no active workbench page to open the TCP/IP Monitor view in." ) );
        }
        try
        {
            page.showView( VIEW_ID );
            return Optional.empty();
        }
        catch ( PartInitException e )
        {
            return Optional.of( Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "The TCP/IP Monitor view could not be opened: " + e.getMessage() ) );
        }
    }

    /**
     * One of the view's toolbar actions, found by its tooltip: the view keeps them in
     * local variables, so the toolbar is the only place they can be reached.
     */
    private static Optional<IAction> findToolbarAction( MonitorView view, String toolTipText )
    {
        IContributionItem[] items = view.getViewSite().getActionBars().getToolBarManager().getItems();
        return Arrays.stream( items )
                .filter( ActionContributionItem.class::isInstance )
                .map( item -> ( (ActionContributionItem) item ).getAction() )
                .filter( action -> Objects.equals( toolTipText, action.getToolTipText() ) )
                .findFirst();
    }

    private static Optional<Diagnostic> checkViewer( List<TcpIpViewerListResponse.Viewer> viewers, String viewerId,
            boolean forRequest )
    {
        if ( viewerId == null )
        {
            return Optional.empty();
        }
        List<String> valid = viewers.stream()
                .filter( v -> forRequest ? v.request() : v.response() )
                .map( TcpIpViewerListResponse.Viewer::id )
                .toList();
        if ( valid.contains( viewerId ) )
        {
            return Optional.empty();
        }
        return Optional.of( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                "'" + viewerId + "' is not a " + ( forRequest ? "request" : "response" ) + " viewer. Valid ids: "
                        + String.join( ", ", valid ) + "." ) );
    }

    private static TcpIpMonitorInfo toInfo( IMonitor monitor )
    {
        long onPort = monitors().stream().filter( m -> m.getLocalPort() == monitor.getLocalPort() ).count();
        return new TcpIpMonitorInfo( monitor.getId(),
                TcpIpMonitorHandles.handle( monitor.getLocalPort(), monitor.getRemoteHost(), monitor.getRemotePort(),
                        onPort ),
                monitor.getLocalPort(), monitor.getRemoteHost(), monitor.getRemotePort(), monitor.getProtocol(),
                monitor.getTimeout(), monitor.isAutoStart(), monitor.isRunning() );
    }

    private static TcpIpMessageSummary toSummary( int index, Request request )
    {
        IMonitor monitor = request.getMonitor();
        return new TcpIpMessageSummary(
                index,
                monitor == null ? null : monitor.getId(),
                request.getDate() == null ? null : request.getDate().toInstant().toString(),
                request.getResponseTime(),
                request.getProtocol(),
                request.getName(),
                request.getLocalPort(),
                request.getRemoteHost(),
                request.getRemotePort(),
                length( request.getRequest( Request.ALL ) ),
                length( request.getResponse( Request.ALL ) ) );
    }

    private static TcpIpViewerListResponse.Viewer toViewer( IConfigurationElement element )
    {
        String type = Objects.toString( element.getAttribute( "type" ), "" ).toLowerCase( Locale.ROOT );
        String encodings = element.getAttribute( "encodings" );
        return new TcpIpViewerListResponse.Viewer(
                element.getAttribute( "id" ),
                element.getAttribute( "label" ),
                type.contains( "request" ),
                type.contains( "response" ),
                encodings == null
                        ? List.of()
                        : Arrays.stream( encodings.split( "," ) ).map( String::trim ).filter( s -> !s.isEmpty() ).toList() );
    }

    private static int length( byte[] bytes )
    {
        return bytes == null ? 0 : bytes.length;
    }

    /** Why {@link #findMonitor(String)} came back empty: nothing matched, or too much did. */
    private static Diagnostic notFound( String monitorRef )
    {
        List<IMonitor> named = named( monitorRef );
        if ( named.size() > 1 )
        {
            List<String> handles = named.stream()
                    .map( m -> m.getLocalPort() + ":" + m.getRemoteHost() + ":" + m.getRemotePort() )
                    .distinct()
                    .toList();
            String identical = handles.size() < named.size()
                    ? " Some of them are identical, so no handle can tell them apart: delete the extras in "
                            + "Window > Preferences > Run/Debug > TCP/IP Monitor."
                    : "";
            return Diagnostic.fatal( DiagnosticCode.AMBIGUOUS_MATCH, "'" + monitorRef + "' names " + named.size()
                    + " monitors. Use one of: " + String.join( ", ", handles ) + "." + identical );
        }
        return Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_FOUND,
                "No monitor has the handle '" + monitorRef + "'. Use listMonitors to see each monitor's handle." );
    }

    private static Diagnostic noMessage( int messageIndex, int count )
    {
        String captured = count == 0
                ? "no messages are captured"
                : count + " messages are captured (indexes 0 to " + ( count - 1 ) + ")";
        return Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_FOUND, "There is no message " + messageIndex + "; "
                + captured + ". Messages are renumbered from 0 after a clear." );
    }
}
