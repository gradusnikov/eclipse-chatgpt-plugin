package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * The content viewers the TCP/IP Monitor view can show a request or response with -
 * the choices in its "Request viewer type" and "Response viewer type" lists.
 */
public record TcpIpViewerListResponse(
    List<Viewer> viewers,
    List<Diagnostic> diagnostics
)
{
    /**
     * @param id the id {@code showMessage} takes
     * @param label the name the view shows
     * @param request whether it can show requests
     * @param response whether it can show responses
     * @param encodings the encodings the viewer offers in its own Encoding list
     */
    public record Viewer(
        String id,
        String label,
        boolean request,
        boolean response,
        List<String> encodings
    )
    {
    }

    public static TcpIpViewerListResponse failed( Diagnostic diagnostic )
    {
        return new TcpIpViewerListResponse( List.of(), List.of( diagnostic ) );
    }
}
