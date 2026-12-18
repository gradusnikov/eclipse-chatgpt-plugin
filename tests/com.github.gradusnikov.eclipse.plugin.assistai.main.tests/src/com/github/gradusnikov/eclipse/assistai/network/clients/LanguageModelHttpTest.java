package com.github.gradusnikov.eclipse.assistai.network.clients;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

public class LanguageModelHttpTest
{
    private final ILog          logger   = (ILog) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { ILog.class }, ( p, m, a ) -> null );
    private final AtomicInteger requests = new AtomicInteger();
    private int                 failures;
    private int                 failureStatus;
    private HttpServer          server;

    @BeforeEach
    public void start() throws Exception
    {
        server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        server.createContext( "/", exchange -> {
            boolean fail = requests.incrementAndGet() <= failures;
            byte[] body = ( fail ? "busy" : "answer" ).getBytes();
            exchange.sendResponseHeaders( fail ? failureStatus : 200, body.length );
            exchange.getResponseBody().write( body );
            exchange.close();
        } );
        server.start();
    }

    @AfterEach
    public void stop()
    {
        server.stop( 0 );
    }

    private HttpResponse<InputStream> send( int failures, int status, boolean cancelled ) throws Exception
    {
        this.failures = failures;
        this.failureStatus = status;
        var request = HttpRequest.newBuilder( URI.create( "http://" + InetAddress.getLoopbackAddress().getHostAddress() + ":" + server.getAddress().getPort() + "/" ) )
                .POST( HttpRequest.BodyPublishers.ofString( "{}" ) ).build();
        return LanguageModelHttp.send( HttpClient.newHttpClient(), request, HttpResponse.BodyHandlers.ofInputStream(), () -> cancelled, logger, 10 );
    }

    @Test
    public void aPassingServerFailureIsRetried() throws Exception
    {
        var response = send( 2, 502, false );

        assertEquals( 200, response.statusCode() );
        assertEquals( "answer", new String( response.body().readAllBytes() ) );
        assertEquals( 3, requests.get() );
    }

    @Test
    public void aLastingServerFailureIsReportedWithItsBody() throws Exception
    {
        var response = send( Integer.MAX_VALUE, 500, false );

        assertEquals( 500, response.statusCode() );
        assertEquals( "busy", new String( response.body().readAllBytes() ), "the error shown to the user needs the body" );
        assertEquals( 1 + LanguageModelHttp.MAX_RETRIES, requests.get() );
    }

    @Test
    public void aRequestTheServerRejectsIsNotRepeated() throws Exception
    {
        assertEquals( 400, send( Integer.MAX_VALUE, 400, false ).statusCode() );
        assertEquals( 1, requests.get() );
    }

    @Test
    public void cancellingStopsTheRetries()
    {
        assertThrows( CancellationException.class, () -> send( Integer.MAX_VALUE, 503, true ) );
        assertEquals( 1, requests.get() );
    }

    @Test
    public void azureTakesTheKeyInItsOwnHeader()
    {
        String[] azure = { "api-key", "k" };
        String[] bearer = { "Authorization", "Bearer k" };

        assertArrayEquals( azure, LanguageModelHttp.authorization(
                "https://Mine.openai.azure.com/openai/deployments/gpt/chat/completions?api-version=2024-10-21", "k" ) );
        assertArrayEquals( azure, LanguageModelHttp.authorization( "https://mine.services.ai.azure.com/openai/v1/responses", "k" ) );
        assertArrayEquals( bearer, LanguageModelHttp.authorization( "https://api.openai.com/v1/responses", "k" ) );
        assertArrayEquals( bearer, LanguageModelHttp.authorization( "http://localhost:11434/v1/chat/completions", "k" ) );
        assertArrayEquals( bearer, LanguageModelHttp.authorization( "https://openai.azure.com.example.org/v1/chat/completions", "k" ) );
    }
}
