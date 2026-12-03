package com.github.gradusnikov.eclipse.assistai.mcp.results;

/**
 * The state of the TCP/IP Monitor view and of the messages it shows.
 *
 * @param viewOpen whether the TCP/IP Monitor view is open in the workbench
 * @param pinned whether the view is pinned: a pinned view does not jump to each new
 *            message as it arrives
 * @param sortedByResponseTime whether the view sorts messages by response time; null
 *            when the view is not open, because the sort belongs to the open view
 * @param messageCount how many messages the monitors have captured since the last clear
 */
public record TcpIpMonitorViewState(
    boolean viewOpen,
    boolean pinned,
    Boolean sortedByResponseTime,
    int messageCount
)
{
}
