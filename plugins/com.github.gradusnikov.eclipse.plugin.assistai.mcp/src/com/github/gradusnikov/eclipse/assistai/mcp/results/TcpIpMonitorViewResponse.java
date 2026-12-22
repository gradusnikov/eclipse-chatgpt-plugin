package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * The TCP/IP Monitor view after a change to it: a pin, a sort, a clear, or a message
 * shown with chosen viewers.
 *
 * @param view the view state read after the change was applied
 * @param messageIndex the message that was shown; null for changes that show none
 * @param requestViewer the request viewer id set on the shown message; null when not set
 * @param responseViewer the response viewer id set on the shown message; null when not set
 * @param selected whether the view was asked to select the message. False when the view
 *            is pinned: the viewers are stored on the message and apply the next time
 *            it is selected
 */
public record TcpIpMonitorViewResponse(
    TcpIpMonitorViewState view,
    Integer messageIndex,
    String requestViewer,
    String responseViewer,
    boolean selected,
    List<Diagnostic> diagnostics
)
{
    public static TcpIpMonitorViewResponse of( TcpIpMonitorViewState view )
    {
        return new TcpIpMonitorViewResponse( view, null, null, null, false, List.of() );
    }

    public static TcpIpMonitorViewResponse failed( TcpIpMonitorViewState view, Diagnostic diagnostic )
    {
        return new TcpIpMonitorViewResponse( view, null, null, null, false, List.of( diagnostic ) );
    }
}
