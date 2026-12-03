package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * Captured messages whose headers or bodies matched a search, with where each matched.
 *
 * @param scannedMessages how many messages were searched - fewer than were captured when
 *            a monitor filter applied or the search ran out of time
 * @param totalMatches how many messages matched before {@code limit} was applied
 * @param matches the matching messages, at most {@code limit} of them
 * @param truncated whether {@code limit} left matching messages out
 * @param skippedBodies how many bodies were too large to search; their messages could
 *            still match on headers
 */
public record TcpIpMessageSearchResponse(
    int scannedMessages,
    int totalMatches,
    List<Match> matches,
    boolean truncated,
    int skippedBodies,
    List<Diagnostic> diagnostics
)
{
    /** Which half of a message a hit is in. */
    public enum Side
    {
        REQUEST,
        RESPONSE
    }

    /** Which part of that half a hit is in. */
    public enum Part
    {
        HEADER,
        BODY
    }

    /**
     * @param message what the message list shows for it
     * @param hits where each pattern matched: the first match per side and part
     */
    public record Match(
        TcpIpMessageSummary message,
        List<Hit> hits
    )
    {
    }

    /**
     * @param side the request or the response
     * @param part the header block or the body
     * @param snippet the whole matching header line, or the body text around the match
     */
    public record Hit(
        Side side,
        Part part,
        String snippet
    )
    {
    }

    public static TcpIpMessageSearchResponse failed( Diagnostic diagnostic )
    {
        return new TcpIpMessageSearchResponse( 0, 0, List.of(), false, 0, List.of( diagnostic ) );
    }
}
