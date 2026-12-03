package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.Arrays;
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
     * <p>
     * Only as many bytes as {@code maxChars} characters can need are decoded, and a gzip
     * body is unzipped only that far into memory: a small compressed response can unzip to
     * gigabytes, and the monitor captures whatever the server sends. The rest of the body
     * is still unzipped, without being kept, to count its size.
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

        int window = decodeWindow( maxChars );
        Unzipped unzipped = gunzipHead( content, window );
        boolean decompressed = unzipped != null;
        byte[] body = decompressed ? unzipped.head() : content;
        int bodyBytes = decompressed ? unzipped.totalBytes() : content.length;
        int decoded = Math.min( body.length, window );

        String text = BASE64.equals( encoding )
                ? Base64.getEncoder().encodeToString( Arrays.copyOf( body, decoded ) )
                : new String( body, 0, decoded, Charset.forName( encoding ) );
        boolean truncated = text.length() > maxChars || decoded < bodyBytes;
        return new Payload( headerText, text.length() > maxChars ? text.substring( 0, maxChars ) : text, encoding,
                decompressed, bodyBytes, truncated );
    }

    /**
     * How many bytes are enough for {@code maxChars} characters in any charset a caller is
     * likely to name: none spends more than four bytes on a character, and Base64 spends
     * fewer than one. A character cut in half at the end of the window lands past
     * {@code maxChars} and is cut off with the rest.
     */
    static int decodeWindow( int maxChars )
    {
        return (int) Math.min( 4L * maxChars + 4, Integer.MAX_VALUE - 8 );
    }

    /**
     * The first bytes of an unzipped body, and the size of all of it.
     *
     * @param totalBytes the unzipped size, at most {@link Integer#MAX_VALUE}
     */
    record Unzipped( byte[] head, int totalBytes )
    {
    }

    /**
     * The first {@code keepBytes} unzipped bytes and the unzipped size, when {@code bytes}
     * is a gzip stream; otherwise null. Only the kept bytes are held in memory.
     * <p>
     * Decided by the gzip magic number rather than by trying, so a body that merely fails
     * to unzip part-way is shown as captured instead of half-decoded.
     */
    static Unzipped gunzipHead( byte[] bytes, int keepBytes )
    {
        if ( !isGzip( bytes ) )
        {
            return null;
        }
        try ( GZIPInputStream in = new GZIPInputStream( new ByteArrayInputStream( bytes ) ) )
        {
            byte[] head = in.readNBytes( keepBytes );
            long total = head.length;
            byte[] discard = new byte[8192];
            for ( int n; total < Integer.MAX_VALUE && ( n = in.read( discard ) ) != -1; )
            {
                total += n;
            }
            return new Unzipped( head, (int) Math.min( total, Integer.MAX_VALUE ) );
        }
        catch ( IOException e )
        {
            return null;
        }
    }

    /** Inflates at most maxBytes so a search can stop once it knows the body is oversized. */
    static byte[] gunzip( byte[] bytes, int maxBytes )
    {
        if ( !isGzip( bytes ) )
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

    private static boolean isGzip( byte[] bytes )
    {
        return bytes.length >= 2 && ( bytes[0] & 0xff ) == 0x1f && ( bytes[1] & 0xff ) == 0x8b;
    }
}
