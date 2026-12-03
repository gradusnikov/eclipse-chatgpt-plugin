package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * Messages captured by the TCP/IP monitors, in the order asked for.
 *
 * @param totalMessages how many messages matched before {@code limit} was applied
 * @param messages the matching messages, at most {@code limit} of them
 * @param truncated whether {@code limit} left matching messages out
 */
public record TcpIpMessageListResponse(
    int totalMessages,
    List<TcpIpMessageSummary> messages,
    boolean truncated,
    List<Diagnostic> diagnostics
)
{
    public static TcpIpMessageListResponse failed( Diagnostic diagnostic )
    {
        return new TcpIpMessageListResponse( 0, List.of(), false, List.of( diagnostic ) );
    }
}
