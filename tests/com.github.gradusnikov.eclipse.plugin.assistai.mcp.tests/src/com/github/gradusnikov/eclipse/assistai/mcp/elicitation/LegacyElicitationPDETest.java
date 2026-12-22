package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.testsupport.ConfirmTestTools;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.json.schema.jackson2.JacksonJsonSchemaValidatorSupplier;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;

/**
 * Confirmation over the legacy streamable-HTTP protocol, end to end: an SDK client with
 * an elicitation handler talks to a server built by {@link McpServerFactory} behind
 * embedded Tomcat, exactly as Claude Code talks to AssistAI.
 * <p>
 * A PDE test because the transport only shows its OSGi class-loading problems inside
 * Equinox (see {@code SdkHttpStreamingTest}). Every refusal is checked by the tool's
 * dispatch counter, not just by the result text: "the body never ran" is the property
 * that matters.
 */
@Timeout( 60 )
public class LegacyElicitationPDETest
{
    private static final String ENDPOINT = "/mcp/confirm-test";

    private Tomcat tomcat;
    private McpSyncServer server;
    private HttpServletStreamableServerTransportProvider transport;
    private final List<McpSyncClient> clients = new CopyOnWriteArrayList<>();
    private ConfirmTestTools tools;
    private OperationRegistry operations;
    private int port;

    @AfterEach
    public void tearDown() throws Exception
    {
        clients.forEach( McpSyncClient::closeGracefully );
        clients.clear();
        if ( server != null )
        {
            server.close();
            server = null;
        }
        if ( tomcat != null )
        {
            tomcat.stop();
            tomcat.destroy();
            tomcat = null;
        }
    }

    private void start( ConfirmationPolicy policy, Duration confirmationTimeout, int maxPending ) throws Exception
    {
        var gate = new ConfirmationGate( policy, confirmationTimeout, maxPending );
        tools = new ConfirmTestTools();
        operations = new OperationRegistry();
        var factory = new McpServerFactory( ILog.of( LegacyElicitationPDETest.class ), operations, ToolResponseFormat.PLAIN, gate );

        transport = HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper( new JacksonMcpJsonMapperSupplier().get() )
                .mcpEndpoint( ENDPOINT )
                .build();
        server = factory.createSyncServer( tools, transport );

        org.apache.catalina.webresources.TomcatURLStreamHandlerFactory.disable();
        tomcat = new Tomcat();
        tomcat.setPort( 0 ); // the system assigns a free port, read back after start
        tomcat.setHostname( "localhost" );
        String baseDir = System.getProperty( "java.io.tmpdir" );
        tomcat.setBaseDir( baseDir );
        Context context = tomcat.addContext( "", baseDir );
        var wrapper = context.createWrapper();
        wrapper.setName( "mcp" );
        wrapper.setServlet( transport );
        wrapper.setAsyncSupported( true );
        wrapper.setLoadOnStartup( 1 );
        context.addChild( wrapper );
        context.addServletMappingDecoded( ENDPOINT + "/*", "mcp" );
        tomcat.getConnector().setAsyncTimeout( 3000 ); // as HttpMcpServerRegistry does
        tomcat.start();
        port = tomcat.getConnector().getLocalPort();
    }

    private McpSyncClient client( McpSchema.ClientCapabilities capabilities, Function<McpSchema.ElicitFormRequest, ElicitResult> form,
            Function<McpSchema.ElicitUrlRequest, ElicitResult> url )
    {
        var clientTransport = HttpClientStreamableHttpTransport.builder( "http://localhost:" + port )
                .endpoint( ENDPOINT )
                .jsonMapper( new JacksonMcpJsonMapperSupplier().get() )
                .build();
        var spec = McpClient.sync( clientTransport )
                .requestTimeout( Duration.ofSeconds( 90 ) )
                .jsonSchemaValidator( schemaValidator() );
        if ( capabilities != null )
        {
            spec.capabilities( capabilities );
        }
        if ( form != null )
        {
            spec.elicitation( form );
        }
        if ( url != null )
        {
            spec.urlElicitation( url );
        }
        McpSyncClient client = spec.build();
        clients.add( client );
        client.initialize();
        return client;
    }

    private McpSyncClient formClient( Function<McpSchema.ElicitFormRequest, ElicitResult> handler )
    {
        return client( McpSchema.ClientCapabilities.builder().elicitation( true, false ).build(), handler, null );
    }

    private static McpSchema.CallToolResult call( McpSyncClient client, String tool, String target )
    {
        Map<String, Object> args = target == null ? Map.of() : Map.of( "target", target );
        return client.callTool( McpSchema.CallToolRequest.builder( tool ).arguments( args ).build() );
    }

    private static String text( McpSchema.CallToolResult result )
    {
        return ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
    }

    private static ElicitResult accept( boolean confirm )
    {
        return new ElicitResult( ElicitResult.Action.ACCEPT, Map.of( ConfirmationForm.FIELD, confirm ) );
    }

    @Test
    public void anAcceptedConfirmationRunsTheToolOnceAndShowsTheRenderedQuestion() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 30 ), 4 );
        List<McpSchema.ElicitFormRequest> asked = new CopyOnWriteArrayList<>();
        var client = formClient( request -> {
            asked.add( request );
            return accept( true );
        } );

        var result = call( client, "destroy", "the/file.txt" );

        assertFalse( result.isError(), () -> text( result ) );
        assertEquals( "destroyed the/file.txt", text( result ) );
        assertEquals( 1, tools.destroyed.get() );
        assertEquals( 1, asked.size() );
        assertEquals( "Destroy the/file.txt?", asked.get( 0 ).message() );
        assertEquals( ConfirmationForm.requestedSchema(), asked.get( 0 ).requestedSchema() );
    }

    @Test
    public void aToolWithoutAConfirmationIsNeverAsked() throws Exception
    {
        start( ConfirmationPolicy.ASK_OR_DENY, Duration.ofSeconds( 30 ), 4 );
        AtomicInteger asked = new AtomicInteger();
        var client = formClient( request -> {
            asked.incrementAndGet();
            return accept( true );
        } );

        assertFalse( call( client, "harmless", null ).isError() );
        assertEquals( 1, tools.harmless.get() );
        assertEquals( 0, asked.get() );
    }

    @Test
    public void declineCancelAndAnUntickedConfirmationNeverDispatch() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 30 ), 4 );
        var answers = List.of(
                new ElicitResult( ElicitResult.Action.DECLINE, null ),
                new ElicitResult( ElicitResult.Action.CANCEL, null ),
                accept( false ),
                new ElicitResult( ElicitResult.Action.ACCEPT, Map.of( ConfirmationForm.FIELD, "true" ) ) );
        AtomicInteger next = new AtomicInteger();
        var client = formClient( request -> answers.get( next.getAndIncrement() ) );

        var declined = call( client, "destroy", "x" );
        assertTrue( declined.isError() );
        assertTrue( text( declined ).startsWith( "Declined by user" ), text( declined ) );

        var cancelled = call( client, "destroy", "x" );
        assertTrue( cancelled.isError() );
        assertTrue( text( cancelled ).startsWith( "Cancelled by user" ), text( cancelled ) );

        for ( int i = 0; i < 2; i++ )
        {
            var unconfirmed = call( client, "destroy", "x" );
            assertTrue( unconfirmed.isError() );
            assertTrue( text( unconfirmed ).startsWith( "Declined by user" ), text( unconfirmed ) );
        }

        assertEquals( answers.size(), next.get() );
        assertEquals( 0, tools.destroyed.get(), "the body must never run on a refusal" );
    }

    @Test
    public void acceptingTheFormWithNoFieldsRunsTheTool() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 30 ), 4 );
        // What Claude Code sends back for a form with no fields.
        var client = formClient( request -> new ElicitResult( ElicitResult.Action.ACCEPT, Map.of() ) );

        var result = call( client, "destroy", "x" );

        assertFalse( Boolean.TRUE.equals( result.isError() ), text( result ) );
        assertEquals( 1, tools.destroyed.get() );
    }

    @Test
    public void aDeclinedLongToolStartsNoOperation() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 30 ), 4 );
        var client = formClient( request -> new ElicitResult( ElicitResult.Action.DECLINE, null ) );

        var result = call( client, "slowDestroy", "x" );

        assertTrue( result.isError() );
        assertEquals( 0, tools.slowDestroyed.get() );
        assertEquals( "No operations have been started.", operations.listOperations() );
    }

    @Test
    public void anAcceptedLongToolRuns() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 30 ), 4 );
        var client = formClient( request -> accept( true ) );

        var result = call( client, "slowDestroy", "x" );

        assertFalse( result.isError(), () -> text( result ) );
        assertEquals( 1, tools.slowDestroyed.get() );
    }

    @Test
    public void aClientWithoutElicitationRunsOrIsRefusedByPolicy() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 30 ), 4 );
        var plain = client( null, null, null );
        assertFalse( call( plain, "destroy", "x" ).isError() );
        assertEquals( 1, tools.destroyed.get() );
        tearDown();

        start( ConfirmationPolicy.ASK_OR_DENY, Duration.ofSeconds( 30 ), 4 );
        var refusedClient = client( null, null, null );
        var refused = call( refusedClient, "destroy", "x" );
        assertTrue( refused.isError() );
        assertTrue( text( refused ).contains( "cannot ask" ), text( refused ) );
        assertEquals( 0, tools.destroyed.get() );
    }

    @Test
    public void aUrlOnlyClientCannotBeAskedAFormQuestion() throws Exception
    {
        start( ConfirmationPolicy.ASK_OR_DENY, Duration.ofSeconds( 30 ), 4 );
        AtomicInteger urlAsked = new AtomicInteger();
        var client = client( McpSchema.ClientCapabilities.builder().elicitation( false, true ).build(), null, request -> {
            urlAsked.incrementAndGet();
            return new ElicitResult( ElicitResult.Action.ACCEPT, null );
        } );

        var refused = call( client, "destroy", "x" );

        assertTrue( refused.isError() );
        assertEquals( 0, urlAsked.get() );
        assertEquals( 0, tools.destroyed.get() );
    }

    @Test
    public void alwaysAllowRunsWithoutAsking() throws Exception
    {
        start( ConfirmationPolicy.ALWAYS_ALLOW, Duration.ofSeconds( 30 ), 4 );
        AtomicInteger asked = new AtomicInteger();
        var client = formClient( request -> {
            asked.incrementAndGet();
            return new ElicitResult( ElicitResult.Action.DECLINE, null );
        } );

        assertFalse( call( client, "destroy", "x" ).isError() );
        assertEquals( 1, tools.destroyed.get() );
        assertEquals( 0, asked.get() );
    }

    /**
     * An answer after 21 s is past both SDK defaults - the sync server's 10 s request
     * timeout and the client's 20 s - and must still be honoured.
     */
    @Test
    @Timeout( 90 )
    public void anAnswerSlowerThanTheSdkDefaultTimeoutsIsStillHonoured() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 60 ), 4 );
        var client = formClient( request -> {
            sleep( 21_000 );
            return accept( true );
        } );

        var result = call( client, "destroy", "x" );

        assertFalse( result.isError(), () -> text( result ) );
        assertEquals( 1, tools.destroyed.get() );
    }

    @Test
    public void anAnswerAfterTheConfirmationTimeoutIsRefusedAndNeverDispatched() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 2 ), 4 );
        CountDownLatch answered = new CountDownLatch( 1 );
        var client = formClient( request -> {
            sleep( 4_000 );
            answered.countDown();
            return accept( true );
        } );

        var result = call( client, "destroy", "x" );

        assertTrue( result.isError() );
        assertTrue( text( result ).startsWith( "No confirmation from the user" ), text( result ) );
        // The late "yes" still reaches the server; it must not start anything.
        assertTrue( answered.await( 10, TimeUnit.SECONDS ) );
        sleep( 1_000 );
        assertEquals( 0, tools.destroyed.get() );
    }

    @Test
    public void confirmationsBeyondTheBoundAreRefusedWhileOthersWait() throws Exception
    {
        start( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 30 ), 1 );
        CountDownLatch firstAsked = new CountDownLatch( 1 );
        CountDownLatch release = new CountDownLatch( 1 );
        var client = formClient( request -> {
            firstAsked.countDown();
            await( release );
            return accept( true );
        } );
        var second = formClient( request -> accept( true ) );

        var first = CompletableFuture.supplyAsync( () -> call( client, "destroy", "first" ) );
        assertTrue( firstAsked.await( 20, TimeUnit.SECONDS ) );

        var refused = call( second, "destroy", "second" );
        assertTrue( refused.isError() );
        assertTrue( text( refused ).contains( "too many" ), text( refused ) );

        release.countDown();
        assertFalse( first.get( 20, TimeUnit.SECONDS ).isError() );
        assertEquals( 1, tools.destroyed.get() );
    }

    private static void sleep( long millis )
    {
        try
        {
            Thread.sleep( millis );
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
        }
    }

    private static void await( CountDownLatch latch )
    {
        try
        {
            latch.await( 30, TimeUnit.SECONDS );
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
        }
    }

    private static io.modelcontextprotocol.json.schema.JsonSchemaValidator schemaValidator()
    {
        var thread = Thread.currentThread();
        var original = thread.getContextClassLoader();
        thread.setContextClassLoader( com.networknt.schema.SchemaRegistry.class.getClassLoader() );
        try
        {
            return new JacksonJsonSchemaValidatorSupplier().get();
        }
        finally
        {
            thread.setContextClassLoader( original );
        }
    }

}
