package com.github.gradusnikov.eclipse.assistai.mcp.http;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Serves both MCP protocol generations on one URL, so a client keeps the endpoint it
 * was configured with whichever protocol it speaks.
 * <p>
 * Routing of a {@code POST} weighs every protocol signal the request carries:
 * <ul>
 * <li>modern: an {@code Mcp-Method} header, an {@code MCP-Protocol-Version} header naming
 * a per-request-metadata version (anything but the four initialize-based ones), or a
 * body whose {@code params._meta} names a protocol version;</li>
 * <li>legacy: an {@code Mcp-Session-Id} header, or an {@code MCP-Protocol-Version} header
 * naming an initialize-based version.</li>
 * </ul>
 * A request with signals of both kinds is a contradiction and is rejected with 400
 * rather than guessed at - otherwise, say, a session id plus a modern version header
 * would reach legacy execution. A request with modern signals only is modern; anything
 * else - {@code initialize}, a notification, or a response to a server request (legacy
 * elicitation answers carry no method) - is legacy. {@code GET} and {@code DELETE}
 * belong to the legacy session protocol.
 * The body is buffered (by default up to {@link #MAX_BODY_BYTES}, checked before and while
 * reading) and replayed to the chosen transport through both {@code getInputStream()}
 * and {@code getReader()}, because the two SDK transports read it differently. Async
 * processing is untouched: the wrapper delegates {@code startAsync} to the container
 * request.
 */
public class DualProtocolServlet extends HttpServlet
{
    private static final long serialVersionUID = 1L;

    /** Largest request body that is buffered for routing. */
    public static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    static final String SESSION_HEADER = "Mcp-Session-Id";
    static final String METHOD_HEADER  = "Mcp-Method";
    static final String VERSION_HEADER = "MCP-Protocol-Version";

    /** The protocol versions negotiated by {@code initialize}, i.e. the legacy protocol. */
    static final Set<String> LEGACY_VERSIONS = Set.of( "2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25" );
    static final String PROTOCOL_META  = "io.modelcontextprotocol/protocolVersion";

    private static final TypeRef<Map<String, Object>> MAP = new TypeRef<>()
    {
    };

    private final HttpServlet   legacy;
    private final HttpServlet   modern;
    private final McpJsonMapper jsonMapper;
    private final int           maxBodyBytes;

    /**
     * @param legacy     the initialize/session transport
     * @param modern     the 2026-07-28 transport
     * @param jsonMapper reads request bodies for routing
     */
    public DualProtocolServlet( HttpServlet legacy, HttpServlet modern, McpJsonMapper jsonMapper )
    {
        this( legacy, modern, jsonMapper, MAX_BODY_BYTES );
    }

    /**
     * @param legacy       the initialize/session transport
     * @param modern       the 2026-07-28 transport
     * @param jsonMapper   reads request bodies for routing
     * @param maxBodyBytes the largest body buffered for routing
     */
    public DualProtocolServlet( HttpServlet legacy, HttpServlet modern, McpJsonMapper jsonMapper, int maxBodyBytes )
    {
        this.legacy = Objects.requireNonNull( legacy );
        this.modern = Objects.requireNonNull( modern );
        this.jsonMapper = Objects.requireNonNull( jsonMapper );
        if ( maxBodyBytes < 1 )
        {
            throw new IllegalArgumentException( "maxBodyBytes must be positive" );
        }
        this.maxBodyBytes = maxBodyBytes;
    }

    @Override
    public void init( ServletConfig config ) throws ServletException
    {
        super.init( config );
        legacy.init( config );
        modern.init( config );
    }

    @Override
    public void destroy()
    {
        // Forwarded so both transports stop accepting and close their streams.
        legacy.destroy();
        modern.destroy();
        super.destroy();
    }

    /** Which transport a request goes to. */
    enum Route
    {
        LEGACY, MODERN, CONFLICT
    }

    @Override
    protected void service( HttpServletRequest request, HttpServletResponse response ) throws ServletException, IOException
    {
        if ( !"POST".equalsIgnoreCase( request.getMethod() ) )
        {
            legacy.service( (ServletRequest) request, (ServletResponse) response );
            return;
        }
        String version = request.getHeader( VERSION_HEADER );
        boolean modernHeaders = request.getHeader( METHOD_HEADER ) != null || ( version != null && !LEGACY_VERSIONS.contains( version.trim() ) );
        boolean legacyHeaders = request.getHeader( SESSION_HEADER ) != null || ( version != null && LEGACY_VERSIONS.contains( version.trim() ) );
        if ( modernHeaders && legacyHeaders )
        {
            response.sendError( HttpServletResponse.SC_BAD_REQUEST,
                    "A request cannot carry both legacy (Mcp-Session-Id, initialize-based MCP-Protocol-Version) and per-request protocol headers" );
            return;
        }
        if ( request.getContentLengthLong() > maxBodyBytes )
        {
            response.sendError( HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE );
            return;
        }
        byte[] body = readBody( request.getInputStream(), maxBodyBytes );
        if ( body == null )
        {
            response.sendError( HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE );
            return;
        }

        Route route = route( legacyHeaders, modernHeaders, body );
        HttpServletRequest replay = new BufferedRequest( request, body );
        switch ( route )
        {
            case MODERN -> modern.service( (ServletRequest) replay, (ServletResponse) response );
            case LEGACY -> legacy.service( (ServletRequest) replay, (ServletResponse) response );
            case CONFLICT -> response.sendError( HttpServletResponse.SC_BAD_REQUEST,
                    "A request cannot carry legacy protocol headers and a per-request protocol version in its body" );
        }
    }

    /**
     * Decides the transport for a {@code POST} whose headers do not contradict each other.
     */
    Route route( boolean legacyHeaders, boolean modernHeaders, byte[] body )
    {
        boolean modernBody = claimsModernVersion( body );
        if ( legacyHeaders )
        {
            return modernBody ? Route.CONFLICT : Route.LEGACY;
        }
        return modernHeaders || modernBody ? Route.MODERN : Route.LEGACY;
    }

    @SuppressWarnings( "unchecked" )
    private boolean claimsModernVersion( byte[] body )
    {
        Map<String, Object> message;
        try
        {
            message = jsonMapper.readValue( new String( body, StandardCharsets.UTF_8 ), MAP );
        }
        catch ( IOException | RuntimeException e )
        {
            return false; // not ours to judge - the legacy transport answers malformed JSON
        }
        if ( message == null || !( message.get( "params" ) instanceof Map<?, ?> params ) )
        {
            return false;
        }
        if ( !( ( (Map<String, Object>) params ).get( "_meta" ) instanceof Map<?, ?> meta ) )
        {
            return false;
        }
        return meta.get( PROTOCOL_META ) instanceof String version && !version.isBlank();
    }

    /**
     * Reads at most {@code maxBytes}.
     *
     * @return the body, or {@code null} if it is larger
     */
    static byte[] readBody( InputStream in, int maxBytes ) throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ( ( read = in.read( buffer ) ) != -1 )
        {
            total += read;
            if ( total > maxBytes )
            {
                return null;
            }
            out.write( buffer, 0, read );
        }
        return out.toByteArray();
    }

    /**
     * Replays a buffered body through both {@code getInputStream()} and
     * {@code getReader()}.
     */
    static final class BufferedRequest extends HttpServletRequestWrapper
    {
        private final byte[] body;

        BufferedRequest( HttpServletRequest request, byte[] body )
        {
            super( request );
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream()
        {
            ByteArrayInputStream in = new ByteArrayInputStream( body );
            return new ServletInputStream()
            {
                @Override
                public int read()
                {
                    return in.read();
                }

                @Override
                public int read( byte[] b, int off, int len )
                {
                    return in.read( b, off, len );
                }

                @Override
                public boolean isFinished()
                {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady()
                {
                    return true;
                }

                @Override
                public void setReadListener( ReadListener listener )
                {
                    throw new IllegalStateException( "The body was already read for routing" );
                }
            };
        }

        @Override
        public BufferedReader getReader()
        {
            String encoding = getCharacterEncoding();
            Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName( encoding );
            return new BufferedReader( new InputStreamReader( new ByteArrayInputStream( body ), charset ) );
        }

        @Override
        public int getContentLength()
        {
            return body.length;
        }

        @Override
        public long getContentLengthLong()
        {
            return body.length;
        }
    }
}
