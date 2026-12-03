package com.github.gradusnikov.eclipse.assistai.mcp.results;

/**
 * One request/response pair captured by a TCP/IP monitor, without its content.
 *
 * @param messageIndex the message's position in capture order, starting at 0. It is the
 *            handle {@code getMessage} and {@code showMessage} take, and it stays valid
 *            until the messages are cleared
 * @param monitorId the id of the monitor that captured it; null when not known
 * @param time when the request arrived, ISO-8601
 * @param responseTimeMs how long the response took; -1 while no response has arrived
 * @param protocol the protocol the message was parsed with
 * @param name the request line or path for HTTP, otherwise {@code host:port}
 * @param localPort the port the client connected to
 * @param remoteHost the host the request was forwarded to
 * @param remotePort the port the request was forwarded to
 * @param requestBytes the size of the whole request as captured, headers included
 * @param responseBytes the size of the whole response as captured, headers included
 */
public record TcpIpMessageSummary(
    int messageIndex,
    String monitorId,
    String time,
    long responseTimeMs,
    String protocol,
    String name,
    int localPort,
    String remoteHost,
    int remotePort,
    int requestBytes,
    int responseBytes
)
{
}
