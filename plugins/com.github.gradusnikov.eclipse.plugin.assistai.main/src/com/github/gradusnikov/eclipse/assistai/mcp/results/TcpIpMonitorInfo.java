package com.github.gradusnikov.eclipse.assistai.mcp.results;

/**
 * One TCP/IP monitor as the TCP/IP Monitor preference page lists it.
 *
 * @param id the monitor's id; null for monitors made in the Eclipse UI, which never sets one
 * @param handle what the other monitor tools take to name this monitor: the local port,
 *            or {@code localPort:remoteHost:remotePort} when another monitor shares the port
 * @param localPort the port the monitor listens on
 * @param remoteHost the host traffic is forwarded to
 * @param remotePort the port traffic is forwarded to
 * @param protocol the protocol adapter id, such as {@code HTTP} or {@code TCP/IP}
 * @param timeoutMs the connection timeout in milliseconds; 0 means none
 * @param autoStart whether the monitor starts with the workbench
 * @param running whether the monitor is listening now
 */
public record TcpIpMonitorInfo(
    String id,
    String handle,
    int localPort,
    String remoteHost,
    int remotePort,
    String protocol,
    int timeoutMs,
    boolean autoStart,
    boolean running
)
{
}
