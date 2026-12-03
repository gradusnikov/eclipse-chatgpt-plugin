package com.github.gradusnikov.eclipse.assistai.mcp.servers;

import java.util.Locale;

import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSearchResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMonitorViewResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpViewerListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TcpIpMonitorService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TcpIpMonitorService.MessageOrder;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TcpIpMonitorService.MessagePart;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TcpIpMonitorService.MonitorSettings;

import jakarta.inject.Inject;

/**
 * The Eclipse TCP/IP Monitor: monitors that sit between a client and a server, forward
 * the traffic, and record each request and response.
 */
@Creatable
@McpServer( name = "eclipse-tcpip-monitor" )
public class TcpIpMonitorMcpServer
{
    private static final String MONITOR_PARAM_DESCRIPTION = "The monitor's handle from listMonitors: its local port, "
            + "or localPort:remoteHost:remotePort when monitors share the port";

    @Inject
    private TcpIpMonitorService service;

    // --- monitors ---

    @Tool( name = "listMonitors",
           description = "Lists every TCP/IP monitor with its local port, remote host and port, protocol, timeout, "
               + "auto-start and running status; the protocols a monitor can use; and the state of the TCP/IP "
               + "Monitor view (open, pinned, sorted by response time, captured message count).",
           type = "object", outputType = TcpIpMonitorListResponse.class )
    public TcpIpMonitorListResponse listMonitors()
    {
        return service.listMonitors();
    }

    @Tool( name = "createMonitor",
           description = "Creates a TCP/IP monitor that listens on localPort and forwards to remoteHost:remotePort, "
               + "recording each request and response. Point a client at http://localhost:<localPort> to capture "
               + "its traffic. Starts it unless start=false. outcome FAILED with a monitor means it was created "
               + "but could not start - usually the local port is in use.",
           type = "object", outputType = TcpIpMonitorResponse.class )
    public TcpIpMonitorResponse createMonitor(
            @ToolParam( name = "localPort", type = "integer", description = "The port to listen on" ) String localPort,
            @ToolParam( name = "remoteHost", description = "The host to forward to" ) String remoteHost,
            @ToolParam( name = "remotePort", type = "integer", description = "The port to forward to" ) String remotePort,
            @ToolParam( name = "protocol", required = false,
                        description = "A protocol from listMonitors, such as HTTP or TCP/IP. Default: HTTP" ) String protocol,
            @ToolParam( name = "timeoutMs", type = "integer", required = false,
                        description = "Connection timeout in milliseconds; 0 for none. Default: the monitor default" ) String timeoutMs,
            @ToolParam( name = "autoStart", type = "boolean", required = false,
                        description = "Whether the monitor starts with Eclipse. Default: false" ) String autoStart,
            @ToolParam( name = "start", type = "boolean", required = false,
                        description = "Whether to start listening now. Default: true" ) String start )
    {
        MonitorSettings settings = new MonitorSettings(
                parseRequiredInt( "localPort", localPort ),
                requireText( "remoteHost", remoteHost ),
                parseRequiredInt( "remotePort", remotePort ),
                blankToNull( protocol ),
                parseOptionalInt( "timeoutMs", timeoutMs ),
                parseOptionalBoolean( "autoStart", autoStart ) );
        Boolean startNow = parseOptionalBoolean( "start", start );
        return service.createMonitor( settings, startNow == null || startNow );
    }

    @Tool( name = "updateMonitor",
           description = "Changes a TCP/IP monitor's settings. Only the arguments given change. A running monitor is "
               + "stopped, saved and started again.",
           type = "object", outputType = TcpIpMonitorResponse.class )
    public TcpIpMonitorResponse updateMonitor(
            @ToolParam( name = "monitor", description = MONITOR_PARAM_DESCRIPTION ) String monitor,
            @ToolParam( name = "localPort", type = "integer", required = false, description = "New port to listen on" ) String localPort,
            @ToolParam( name = "remoteHost", required = false, description = "New host to forward to" ) String remoteHost,
            @ToolParam( name = "remotePort", type = "integer", required = false, description = "New port to forward to" ) String remotePort,
            @ToolParam( name = "protocol", required = false, description = "New protocol from listMonitors" ) String protocol,
            @ToolParam( name = "timeoutMs", type = "integer", required = false,
                        description = "New connection timeout in milliseconds; 0 for none" ) String timeoutMs,
            @ToolParam( name = "autoStart", type = "boolean", required = false,
                        description = "Whether the monitor starts with Eclipse" ) String autoStart )
    {
        MonitorSettings settings = new MonitorSettings(
                parseOptionalInt( "localPort", localPort ),
                blankToNull( remoteHost ),
                parseOptionalInt( "remotePort", remotePort ),
                blankToNull( protocol ),
                parseOptionalInt( "timeoutMs", timeoutMs ),
                parseOptionalBoolean( "autoStart", autoStart ) );
        return service.updateMonitor( requireText( "monitor", monitor ), settings );
    }

    @Tool( name = "deleteMonitor",
           description = "Stops and deletes a TCP/IP monitor. Messages it already captured stay in the list.",
           type = "object", outputType = TcpIpMonitorResponse.class,
           confirm = "Delete the TCP/IP monitor {monitor}?" )
    public TcpIpMonitorResponse deleteMonitor(
            @ToolParam( name = "monitor", description = MONITOR_PARAM_DESCRIPTION ) String monitor )
    {
        return service.deleteMonitor( requireText( "monitor", monitor ) );
    }

    @Tool( name = "startMonitor",
           description = "Starts a TCP/IP monitor listening on its local port. outcome ALREADY_RUNNING is not an error.",
           type = "object", outputType = TcpIpMonitorResponse.class )
    public TcpIpMonitorResponse startMonitor(
            @ToolParam( name = "monitor", description = MONITOR_PARAM_DESCRIPTION ) String monitor )
    {
        return service.startMonitor( requireText( "monitor", monitor ) );
    }

    @Tool( name = "stopMonitor",
           description = "Stops a TCP/IP monitor listening. outcome ALREADY_STOPPED is not an error.",
           type = "object", outputType = TcpIpMonitorResponse.class )
    public TcpIpMonitorResponse stopMonitor(
            @ToolParam( name = "monitor", description = MONITOR_PARAM_DESCRIPTION ) String monitor )
    {
        return service.stopMonitor( requireText( "monitor", monitor ) );
    }

    // --- messages ---

    @Tool( name = "listMessages",
           description = "Lists captured request/response pairs without their content: messageIndex, monitor, time, "
               + "response time, name (the HTTP request line), and sizes. Newest first by default. Use "
               + "getMessage with a messageIndex to read one. Messages are recorded only while the TCP/IP "
               + "Monitor UI plug-in is active; this call activates it.",
           type = "object", outputType = TcpIpMessageListResponse.class )
    public TcpIpMessageListResponse listMessages(
            @ToolParam( name = "monitor", required = false,
                        description = "Only messages of this monitor (its handle from listMonitors). Default: all" ) String monitor,
            @ToolParam( name = "sortBy", required = false,
                        description = "'time' (capture order) or 'responseTime'. Default: time" ) String sortBy,
            @ToolParam( name = "descending", type = "boolean", required = false,
                        description = "Newest or slowest first. Default: true" ) String descending,
            @ToolParam( name = "limit", type = "integer", required = false,
                        description = "Most messages to return. Default: 50" ) String limit )
    {
        Boolean descendingValue = parseOptionalBoolean( "descending", descending );
        Integer limitValue = parseOptionalInt( "limit", limit );
        if ( limitValue != null && limitValue < 1 )
        {
            throw new IllegalArgumentException( "Invalid 'limit': must be at least 1." );
        }
        return service.listMessages( blankToNull( monitor ), parseOrder( sortBy ),
                descendingValue == null || descendingValue,
                limitValue == null ? TcpIpMonitorService.DEFAULT_MESSAGE_LIMIT : limitValue );
    }

    @Tool( name = "getMessage",
           description = "Reads one captured message: the request, the response, or both, with HTTP headers and the "
               + "body decoded with the given encoding. A gzip-compressed body is unzipped first. Use encoding "
               + "'base64' for images and other binary bodies.",
           type = "object", outputType = TcpIpMessageResponse.class )
    public TcpIpMessageResponse getMessage(
            @ToolParam( name = "messageIndex", type = "integer", description = "The messageIndex from listMessages" ) String messageIndex,
            @ToolParam( name = "part", required = false,
                        description = "'request', 'response' or 'both'. Default: both" ) String part,
            @ToolParam( name = "includeHeaders", type = "boolean", required = false,
                        description = "Whether to include HTTP headers. Default: true" ) String includeHeaders,
            @ToolParam( name = "encoding", required = false,
                        description = "Charset to decode bodies with, such as UTF-8 or ISO-8859-1, or 'base64'. Default: UTF-8" ) String encoding,
            @ToolParam( name = "maxChars", type = "integer", required = false,
                        description = "Most characters of each body to return. Default: 20000" ) String maxChars )
    {
        Boolean headers = parseOptionalBoolean( "includeHeaders", includeHeaders );
        Integer max = parseOptionalInt( "maxChars", maxChars );
        if ( max != null && max < 1 )
        {
            throw new IllegalArgumentException( "Invalid 'maxChars': must be at least 1." );
        }
        return service.getMessage( parseRequiredInt( "messageIndex", messageIndex ), parsePart( part ),
                headers == null || headers, encoding, max == null ? TcpIpMonitorService.DEFAULT_MAX_CHARS : max );
    }

    @Tool( name = "searchMessages",
           description = "Finds captured messages whose headers or body match Java regular expressions (find, not "
               + "full match). Every pattern given must match: headerName and headerValue together must match "
               + "the same header line; body matches the decoded body (gzip unzipped first). Each match comes "
               + "with snippets showing where it hit. Headers exist only for HTTP monitors. Bodies over "
               + "maxBodyBytes are skipped and counted. Stops after 20 s with OPERATION_TIMED_OUT and the "
               + "matches found so far.",
           type = "object", outputType = TcpIpMessageSearchResponse.class )
    public TcpIpMessageSearchResponse searchMessages(
            @ToolParam( name = "headerName", required = false,
                        description = "Regex for a header name, e.g. '^Content-Type$'" ) String headerName,
            @ToolParam( name = "headerValue", required = false,
                        description = "Regex for a header value, e.g. 'JSESSIONID=[0-9A-F]+'" ) String headerValue,
            @ToolParam( name = "body", required = false, description = "Regex for the body" ) String body,
            @ToolParam( name = "part", required = false,
                        description = "'request', 'response' or 'both'. Default: both" ) String part,
            @ToolParam( name = "caseInsensitive", type = "boolean", required = false,
                        description = "Default: true" ) String caseInsensitive,
            @ToolParam( name = "encoding", required = false,
                        description = "Charset to decode bodies with. Default: UTF-8" ) String encoding,
            @ToolParam( name = "maxBodyBytes", type = "integer", required = false,
                        description = "Skip bodies larger than this, after unzip. Default: 1048576" ) String maxBodyBytes,
            @ToolParam( name = "monitor", required = false,
                        description = "Only messages of this monitor (its handle from listMonitors). Default: all" ) String monitor,
            @ToolParam( name = "sortBy", required = false,
                        description = "'time' (capture order) or 'responseTime'. Default: time" ) String sortBy,
            @ToolParam( name = "descending", type = "boolean", required = false,
                        description = "Newest or slowest first. Default: true" ) String descending,
            @ToolParam( name = "limit", type = "integer", required = false,
                        description = "Most matches to return. Default: 50" ) String limit )
    {
        Boolean caseInsensitiveValue = parseOptionalBoolean( "caseInsensitive", caseInsensitive );
        Boolean descendingValue = parseOptionalBoolean( "descending", descending );
        Integer maxBodyBytesValue = parseOptionalInt( "maxBodyBytes", maxBodyBytes );
        if ( maxBodyBytesValue != null && maxBodyBytesValue < 1 )
        {
            throw new IllegalArgumentException( "Invalid 'maxBodyBytes': must be at least 1." );
        }
        Integer limitValue = parseOptionalInt( "limit", limit );
        if ( limitValue != null && limitValue < 1 )
        {
            throw new IllegalArgumentException( "Invalid 'limit': must be at least 1." );
        }
        return service.searchMessages( blankToNull( monitor ), emptyToNull( headerName ), emptyToNull( headerValue ),
                emptyToNull( body ), parsePart( part ), caseInsensitiveValue == null || caseInsensitiveValue, encoding,
                maxBodyBytesValue, parseOrder( sortBy ), descendingValue == null || descendingValue,
                limitValue == null ? TcpIpMonitorService.DEFAULT_MESSAGE_LIMIT : limitValue );
    }

    @Tool( name = "clearMessages",
           description = "Deletes every captured message, as the view's Clear button does. Message indexes restart at 0.",
           type = "object", outputType = TcpIpMonitorViewResponse.class,
           confirm = "Clear all captured TCP/IP monitor messages?" )
    public TcpIpMonitorViewResponse clearMessages()
    {
        return service.clearMessages();
    }

    // --- the view ---

    @Tool( name = "listViewers",
           description = "Lists the content viewers the TCP/IP Monitor view can show a request or response with "
               + "(byte, XML, image, web browser and any contributed ones), with the ids showMessage takes.",
           type = "object", outputType = TcpIpViewerListResponse.class )
    public TcpIpViewerListResponse listViewers()
    {
        return service.listViewers();
    }

    @Tool( name = "showMessage",
           description = "Opens the TCP/IP Monitor view on a message, optionally setting its request and response "
               + "viewers. A pinned view does not change its selection: then selected is false, and the viewers "
               + "are stored on the message and apply when the user selects it.",
           type = "object", outputType = TcpIpMonitorViewResponse.class )
    public TcpIpMonitorViewResponse showMessage(
            @ToolParam( name = "messageIndex", type = "integer", description = "The messageIndex from listMessages" ) String messageIndex,
            @ToolParam( name = "requestViewer", required = false,
                        description = "A request viewer id from listViewers. Default: unchanged" ) String requestViewer,
            @ToolParam( name = "responseViewer", required = false,
                        description = "A response viewer id from listViewers. Default: unchanged" ) String responseViewer )
    {
        return service.showMessage( parseRequiredInt( "messageIndex", messageIndex ), blankToNull( requestViewer ),
                blankToNull( responseViewer ) );
    }

    @Tool( name = "setSortByResponseTime",
           description = "Turns the TCP/IP Monitor view's 'sort by response time' on or off, opening the view if it "
               + "is closed.",
           type = "object", outputType = TcpIpMonitorViewResponse.class )
    public TcpIpMonitorViewResponse setSortByResponseTime(
            @ToolParam( name = "enabled", type = "boolean", description = "true to sort by response time" ) String enabled )
    {
        return service.setSortedByResponseTime( parseRequiredBoolean( "enabled", enabled ) );
    }

    @Tool( name = "setPinned",
           description = "Pins or unpins the TCP/IP Monitor view. A pinned view keeps the selected message instead of "
               + "jumping to each new one as it arrives. This pins the view, not individual messages.",
           type = "object", outputType = TcpIpMonitorViewResponse.class )
    public TcpIpMonitorViewResponse setPinned(
            @ToolParam( name = "pinned", type = "boolean", description = "true to pin the view" ) String pinned )
    {
        return service.setPinned( parseRequiredBoolean( "pinned", pinned ) );
    }

    // --- argument parsing ---

    private static MessageOrder parseOrder( String sortBy )
    {
        if ( sortBy == null || sortBy.isBlank() )
        {
            return MessageOrder.TIME;
        }
        return switch ( sortBy.trim().toLowerCase( Locale.ROOT ) )
        {
            case "time" -> MessageOrder.TIME;
            case "responsetime", "response_time" -> MessageOrder.RESPONSE_TIME;
            default -> throw new IllegalArgumentException(
                    "Invalid 'sortBy': '" + sortBy + "'. Use 'time' or 'responseTime'." );
        };
    }

    private static MessagePart parsePart( String part )
    {
        if ( part == null || part.isBlank() )
        {
            return MessagePart.BOTH;
        }
        return switch ( part.trim().toLowerCase( Locale.ROOT ) )
        {
            case "request" -> MessagePart.REQUEST;
            case "response" -> MessagePart.RESPONSE;
            case "both" -> MessagePart.BOTH;
            default -> throw new IllegalArgumentException(
                    "Invalid 'part': '" + part + "'. Use 'request', 'response' or 'both'." );
        };
    }

    private static String requireText( String name, String value )
    {
        if ( value == null || value.isBlank() )
        {
            throw new IllegalArgumentException( "'" + name + "' is required." );
        }
        return value.trim();
    }

    private static String blankToNull( String value )
    {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** For regexes: whitespace can be the pattern, so only an empty string means "not given". */
    private static String emptyToNull( String value )
    {
        return value == null || value.isEmpty() ? null : value;
    }

    private static int parseRequiredInt( String name, String value )
    {
        return parseOptionalInt( name, requireText( name, value ) );
    }

    /**
     * Every tool parameter arrives as a String, so a bad value is reported here, naming
     * the parameter.
     *
     * @return null when the argument was not supplied
     */
    private static Integer parseOptionalInt( String name, String value )
    {
        if ( value == null || value.isBlank() )
        {
            return null;
        }
        try
        {
            return Integer.valueOf( value.trim() );
        }
        catch ( NumberFormatException e )
        {
            throw new IllegalArgumentException( "Invalid '" + name + "': '" + value + "' is not a whole number." );
        }
    }

    private static boolean parseRequiredBoolean( String name, String value )
    {
        return parseOptionalBoolean( name, requireText( name, value ) );
    }

    /**
     * Strict: {@link Boolean#parseBoolean} reads every typo as false, which would turn
     * "ture" into "do not start".
     *
     * @return null when the argument was not supplied
     */
    private static Boolean parseOptionalBoolean( String name, String value )
    {
        if ( value == null || value.isBlank() )
        {
            return null;
        }
        return switch ( value.trim().toLowerCase( Locale.ROOT ) )
        {
            case "true" -> Boolean.TRUE;
            case "false" -> Boolean.FALSE;
            default -> throw new IllegalArgumentException(
                    "Invalid '" + name + "': '" + value + "' is not true or false." );
        };
    }
}
