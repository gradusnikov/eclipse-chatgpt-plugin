package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * One captured message with its request and response decoded to text.
 *
 * @param message what the message list shows for it; null when no message was found
 * @param request the request; null when it was not asked for
 * @param response the response; null when it was not asked for
 */
public record TcpIpMessageResponse(
    TcpIpMessageSummary message,
    Payload request,
    Payload response,
    List<Diagnostic> diagnostics
)
{
    /**
     * One side of a message.
     *
     * @param header the HTTP header block, decoded as ISO-8859-1; null for protocols that
     *            have no header, and when headers were not asked for
     * @param content the body decoded with {@code encoding}; null when nothing was captured
     * @param encoding the charset the body was decoded with, or {@code base64}
     * @param decompressed whether the body was gzip-compressed and was unzipped before
     *            decoding
     * @param contentBytes the size of the body before decoding, after any unzip
     * @param truncated whether {@code content} was cut at {@code maxChars}
     */
    public record Payload(
        String header,
        String content,
        String encoding,
        boolean decompressed,
        int contentBytes,
        boolean truncated
    )
    {
    }

    public static TcpIpMessageResponse failed( Diagnostic diagnostic )
    {
        return new TcpIpMessageResponse( null, null, null, List.of( diagnostic ) );
    }
}
