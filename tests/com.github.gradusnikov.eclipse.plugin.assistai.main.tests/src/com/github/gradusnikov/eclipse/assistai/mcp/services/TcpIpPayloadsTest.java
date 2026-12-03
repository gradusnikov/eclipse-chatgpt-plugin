package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageResponse.Payload;

/**
 * Plain JUnit for {@link TcpIpPayloads}: how captured TCP/IP monitor bytes become text.
 */
public class TcpIpPayloadsTest
{
    @Test
    public void resolveEncoding_defaultsToUtf8()
    {
        assertEquals( "UTF-8", TcpIpPayloads.resolveEncoding( null ) );
        assertEquals( "UTF-8", TcpIpPayloads.resolveEncoding( "  " ) );
    }

    @Test
    public void resolveEncoding_canonicalizesCharsetNamesAndKeepsBase64()
    {
        assertEquals( "ISO-8859-1", TcpIpPayloads.resolveEncoding( "latin1" ) );
        assertEquals( "base64", TcpIpPayloads.resolveEncoding( "BASE64" ) );
    }

    @Test
    public void resolveEncoding_rejectsUnknownCharsets()
    {
        IllegalArgumentException e = assertThrows( IllegalArgumentException.class,
                () -> TcpIpPayloads.resolveEncoding( "no-such-charset" ) );
        assertTrue( e.getMessage().contains( "no-such-charset" ) );
    }

    @Test
    public void decode_readsHeaderAsLatin1AndBodyWithTheEncoding()
    {
        byte[] header = "HTTP/1.1 200 OK\r\nX-Name: café\r\n".getBytes( StandardCharsets.ISO_8859_1 );
        byte[] body = "über".getBytes( StandardCharsets.UTF_8 );

        Payload payload = TcpIpPayloads.decode( header, body, "UTF-8", 100 );

        assertEquals( "HTTP/1.1 200 OK\r\nX-Name: café\r\n", payload.header() );
        assertEquals( "über", payload.content() );
        assertEquals( "UTF-8", payload.encoding() );
        assertFalse( payload.decompressed() );
        assertEquals( body.length, payload.contentBytes() );
        assertFalse( payload.truncated() );
    }

    @Test
    public void decode_unzipsGzipBodies() throws IOException
    {
        byte[] plain = "{\"ok\":true}".getBytes( StandardCharsets.UTF_8 );

        Payload payload = TcpIpPayloads.decode( null, gzip( plain ), "UTF-8", 100 );

        assertTrue( payload.decompressed() );
        assertEquals( "{\"ok\":true}", payload.content() );
        assertEquals( plain.length, payload.contentBytes() );
        assertNull( payload.header() );
    }

    @Test
    public void decode_returnsBase64ForBinaryBodies()
    {
        byte[] png = { (byte) 0x89, 'P', 'N', 'G' };

        Payload payload = TcpIpPayloads.decode( null, png, "base64", 100 );

        assertEquals( Base64.getEncoder().encodeToString( png ), payload.content() );
        assertEquals( "base64", payload.encoding() );
    }

    @Test
    public void decode_truncatesAtMaxChars()
    {
        Payload payload = TcpIpPayloads.decode( null, "abcdef".getBytes( StandardCharsets.UTF_8 ), "UTF-8", 4 );

        assertEquals( "abcd", payload.content() );
        assertTrue( payload.truncated() );
        assertEquals( 6, payload.contentBytes() );
    }

    @Test
    public void decode_reportsNoContentWhenNothingWasCaptured()
    {
        Payload payload = TcpIpPayloads.decode( null, null, "UTF-8", 100 );

        assertNull( payload.content() );
        assertEquals( 0, payload.contentBytes() );
    }

    @Test
    public void gunzip_ignoresBytesWithoutTheGzipMagicNumber()
    {
        assertNull( TcpIpPayloads.gunzip( "plain".getBytes( StandardCharsets.UTF_8 ) ) );
        assertNull( TcpIpPayloads.gunzip( new byte[0] ) );
    }

    @Test
    public void gunzip_returnsNullForACorruptStream()
    {
        assertNull( TcpIpPayloads.gunzip( new byte[] { 0x1f, (byte) 0x8b, 0, 0 } ) );
    }

    private static byte[] gzip( byte[] bytes ) throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try ( GZIPOutputStream zip = new GZIPOutputStream( out ) )
        {
            zip.write( bytes );
        }
        return out.toByteArray();
    }
}
