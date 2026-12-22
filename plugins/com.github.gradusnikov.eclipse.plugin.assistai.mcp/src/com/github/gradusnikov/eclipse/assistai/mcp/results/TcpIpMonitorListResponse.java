package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * Every TCP/IP monitor defined in the workbench, the protocols a monitor can use, and
 * the state of the TCP/IP Monitor view.
 *
 * @param monitors the defined monitors, running or not
 * @param protocols the protocol adapter ids a monitor can be created with
 * @param view the state of the TCP/IP Monitor view; null when it could not be read
 */
public record TcpIpMonitorListResponse(
    List<TcpIpMonitorInfo> monitors,
    List<String> protocols,
    TcpIpMonitorViewState view,
    List<Diagnostic> diagnostics
)
{
    /** Nothing could be listed. */
    public static TcpIpMonitorListResponse failed( Diagnostic diagnostic )
    {
        return new TcpIpMonitorListResponse( List.of(), List.of(), null, List.of( diagnostic ) );
    }
}
