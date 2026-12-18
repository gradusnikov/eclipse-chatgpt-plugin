package com.github.gradusnikov.eclipse.assistai.network.clients;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

import org.eclipse.core.runtime.ILog;

/** What the clients of the model APIs do alike when they send a request. */
public final class LanguageModelHttp
{
    static final int MAX_RETRIES = 3;

    /** Server side failures that usually pass: the model is overloaded or restarting. */
    private static final Set<Integer> TRANSIENT_STATUS = Set.of( 500, 502, 503, 504, 529 );

    private static final List<String> AZURE_HOSTS = List.of( ".openai.azure.com", ".cognitiveservices.azure.com", ".services.ai.azure.com" );

    private LanguageModelHttp()
    {
    }

    /**
     * The header that carries the API key to an OpenAI-compatible endpoint, as name and value.
     * Azure OpenAI takes the key in a header of its own and reads a bearer token as an Entra
     * ID login.
     */
    public static String[] authorization( String apiUrl, String apiKey )
    {
        String host = URI.create( apiUrl ).getHost();
        boolean azure = host != null && AZURE_HOSTS.stream().anyMatch( host.toLowerCase( Locale.ROOT )::endsWith );
        return azure ? new String[] { "api-key", apiKey } : new String[] { "Authorization", "Bearer " + apiKey };
    }

    /**
     * Sends a request, and sends it again when the server fails in a way that usually passes.
     *
     * @return the first response that is not such a failure, or the last one after
     *         {@link #MAX_RETRIES} retries
     * @throws CancellationException if the user stops the request while it waits to be retried
     */
    static <T> HttpResponse<T> send( HttpClient client, HttpRequest request, HttpResponse.BodyHandler<T> handler, Supplier<Boolean> cancelled,
            ILog logger ) throws IOException, InterruptedException
    {
        return send( client, request, handler, cancelled, logger, 1000 );
    }

    static <T> HttpResponse<T> send( HttpClient client, HttpRequest request, HttpResponse.BodyHandler<T> handler, Supplier<Boolean> cancelled,
            ILog logger, long firstDelayMillis ) throws IOException, InterruptedException
    {
        long delay = firstDelayMillis;
        for ( int retry = 1;; retry++ )
        {
            HttpResponse<T> response = client.send( request, handler );
            if ( !TRANSIENT_STATUS.contains( response.statusCode() ) || retry > MAX_RETRIES )
            {
                return response;
            }
            close( response.body() );
            logger.warn( "The model API answered with status " + response.statusCode() + ". Retry " + retry + " of " + MAX_RETRIES + " in " + delay
                    + " ms." );
            for ( long waited = 0; waited < delay; waited += 100 )
            {
                if ( Boolean.TRUE.equals( cancelled.get() ) )
                {
                    throw new CancellationException( "Cancelled while waiting to retry" );
                }
                Thread.sleep( Math.min( 100, delay - waited ) );
            }
            delay *= 2;
        }
    }

    /** Releases the connection of a response nobody will read. */
    private static void close( Object body ) throws IOException
    {
        if ( body instanceof AutoCloseable closeable )
        {
            try
            {
                closeable.close();
            }
            catch ( IOException e )
            {
                throw e;
            }
            catch ( Exception e )
            {
                throw new IOException( e );
            }
        }
    }
}
