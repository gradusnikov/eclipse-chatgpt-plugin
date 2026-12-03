package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.Base64;
import java.util.zip.GZIPInputStream;

import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageResponse.Payload;

/**
 * Turns the bytes a TCP/IP monitor captured into text a caller can read.
 * <p>
 * Names no WST type, so it can be tested and loaded without the TCP/IP Monitor plug-ins.
 */
final class TcpIpPayloads
{
    /** The pseudo-encoding that returns the body as Base64 - for images and other binaries. */
    static final String BASE64 = "base64";

    /** What a body is decoded with when the caller names no encoding. */
    static final String DEFAULT_ENCODING = "UTF-8";

    private TcpIpPayloads()
    {
    }

    /**
     * The canonical name of {@code encoding}, or {@value #DEFAULT_ENCODING} when it is
     * null or blank.
     *
     * @throws IllegalArgumentException when the JVM has no charset of that name
     */
    static String resolveEncoding( String encoding )
    {
        if ( encoding == null || encoding.isBlank() )
        {
            return DEFAULT_ENCODING;
        }
        String trimmed = encoding.trim();
        if ( BASE64.equalsIgnoreCase( trimmed ) )
        {
            return BASE64;
        }
        try
        {
            return Charset.forName( trimmed ).name();
        }
        catch ( IllegalCharsetNameException | UnsupportedCharsetException e )
        {
            throw new IllegalArgumentException( "Invalid 'encoding': '" + encoding
                    + "' is not a charset this JVM supports, and not '" + BASE64 + "'." );
        }
    }

    /**
     * One side of a message as text.
     *
     * @param header the header bytes, or null when there is no header to show
     * @param content the body bytes, or null when nothing was captured
     * @param encoding a value {@link #resolveEncoding(String)} returned
     * @param maxChars the most characters of body to return
     */
    static Payload decode( byte[] header, byte[] content, String encoding, int maxChars )
    {
        String headerText = header == null ? null : new String( header, StandardCharsets.ISO_8859_1 );
        if ( content == null )
        {
            return new Payload( headerText, null, encoding, false, 0, false );
        }

        byte[] unzipped = gunzip( content );
        boolean decompressed = unzipped != null;
        byte[] body = decompressed ? unzipped : content;

        String text = BASE64.equals( encoding )
                ? Base64.getEncoder().encodeToString( body )
                : new String( body, Charset.forName( encoding ) );
        boolean truncated = text.length() > maxChars;
        return new Payload( headerText, truncated ? text.substring( 0, maxChars ) : text, encoding,
                decompressed, body.length, truncated );
    }

    /**
     * The unzipped bytes when {@code bytes} is a gzip stream, otherwise null.
     * <p>
     * Decided by the gzip magic number rather than by trying, so a body that merely fails
     * to unzip part-way is shown as captured instead of half-decoded.
     */
    static byte[] gunzip( byte[] bytes )
    {
        return gunzip( bytes, Integer.MAX_VALUE );
    }

    /** Inflates at most maxBytes so a search can stop once it knows the body is oversized. */
    static byte[] gunzip( byte[] bytes, int maxBytes )
    {
        if ( bytes.length < 2 || ( bytes[0] & 0xff ) != 0x1f || ( bytes[1] & 0xff ) != 0x8b )
        {
            return null;
        }
        try ( GZIPInputStream in = new GZIPInputStream( new ByteArrayInputStream( bytes ) ) )
        {
            return in.readNBytes( maxBytes );
        }
        catch ( IOException e )
        {
            return null;
        }
    }
}
