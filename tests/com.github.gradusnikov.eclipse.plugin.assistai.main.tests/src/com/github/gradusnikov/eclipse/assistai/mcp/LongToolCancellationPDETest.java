package com.github.gradusnikov.eclipse.assistai.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.eclipse.core.runtime.jobs.Job;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory.ToolBinding;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory.ToolCallOutcome;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.Operation;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationContext;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.models.ToolResponseFormat;

import io.modelcontextprotocol.spec.McpSchema;

/**
 * A long tool cancelled while its caller is still in the inline wait used to answer
 * {@code "Error: CancellationException: "}: an exception class name and nothing else.
 * The caller must instead learn which tool and operation were cancelled, and how.
 */
public class LongToolCancellationPDETest
{
    private final OperationRegistry registry = new OperationRegistry();

    private final McpServerFactory factory = new McpServerFactory( null, registry, ToolResponseFormat.PLAIN );

    @McpServer( name = "cancellation-test-server" )
    public static class CancellableTools
    {
        final CountDownLatch started = new CountDownLatch( 1 );

        final CountDownLatch release = new CountDownLatch( 1 );

        @Tool( name = "waitingTool", description = "Blocks until released or interrupted.", longExecution = true )
        public String waitingTool()
        {
            OperationContext.current().ifPresent( operation -> operation.setProgress( "waiting" ) );
            started.countDown();
            try
            {
                release.await();
            }
            catch ( InterruptedException e )
            {
                Thread.currentThread().interrupt();
                // What many tools do: report the interrupt as an ordinary return value.
                return "interrupted";
            }
            return "released";
        }
    }

    @AfterEach
    public void restorePreference()
    {
        ToolExecutor.setProgressViewJobs( null );
    }

    @Test
    public void cancelOperationDuringTheInlineWait()
    {
        String text = callAndCancel( false, operation -> registry.cancelOperation( operation.getId() ) );
        assertEquals( "Error: waitingTool was cancelled (op-1) by cancelOperation.", text );
    }

    @Test
    public void cancelOperationDuringTheInlineWaitOfATaskCapableCall()
    {
        String text = callAndCancel( true, operation -> registry.cancelOperation( operation.getId() ) );
        assertEquals( "Error: waitingTool was cancelled (op-1) by cancelOperation.", text );
    }

    @Test
    public void cancelFromTheProgressViewDuringTheInlineWait()
    {
        ToolExecutor.setProgressViewJobs( () -> true );
        String text = callAndCancel( false, operation -> progressViewJob().cancel() );
        assertEquals( "Error: waitingTool was cancelled (op-1) from the Eclipse Progress view.", text );
    }

    @Test
    public void cancelFromTheProgressViewDuringTheInlineWaitOfATaskCapableCall()
    {
        ToolExecutor.setProgressViewJobs( () -> true );
        String text = callAndCancel( true, operation -> progressViewJob().cancel() );
        assertEquals( "Error: waitingTool was cancelled (op-1) from the Eclipse Progress view.", text );
    }

    @Test
    public void thePollOfACancelledOperationSaysTheSame()
    {
        callAndCancel( false, operation -> registry.cancelOperation( operation.getId() ) );
        String status = registry.getOperationStatus( "op-1", 0, 0, 0 );
        assertTrue( status.contains( "waitingTool was cancelled (op-1) by cancelOperation." ), status );
    }

    @Test
    public void aMessagelessCancellationIsNotReportedAsABareClassName()
    {
        String cancelled = text( factory.createErrorResult( new CompletionException( new CancellationException() ) ) );
        assertEquals( "Error: the tool call was cancelled.", cancelled );
        String interrupted = text( factory.createErrorResult( new RuntimeException( new InterruptedException() ) ) );
        assertEquals( "Error: the tool call was interrupted.", interrupted );
    }

    /**
     * Calls the tool as a client would, cancels it once it is running, and returns the
     * text of the result the client receives.
     */
    private String callAndCancel( boolean taskCapable, Consumer<Operation> cancel )
    {
        CancellableTools tools = new CancellableTools();
        ToolBinding binding = new ToolBinding( null, "waitingTool", new ToolExecutor( tools ), ToolResponseFormat.PLAIN );
        try
        {
            CompletableFuture<ToolCallOutcome> call = CompletableFuture
                    .supplyAsync( () -> factory.callTool( binding, null, Map.of(), taskCapable ) );
            assertTrue( tools.started.await( 10, TimeUnit.SECONDS ) );
            Operation operation = registry.find( "op-1" ).orElseThrow();

            cancel.accept( operation );

            ToolCallOutcome outcome = call.get( 20, TimeUnit.SECONDS );
            McpSchema.CallToolResult result = assertInstanceOf( ToolCallOutcome.Completed.class, outcome,
                    "the cancel ends the inline wait" ).result();
            assertTrue( result.isError(), "a cancelled call is still an error" );
            String text = text( result );
            assertFalse( text.contains( "CancellationException" ), text );
            assertFalse( text.contains( "interrupted" ), "the tool's own return value is not the answer: " + text );
            waitFor( operation::isTerminal );
            return text;
        }
        catch ( Exception e )
        {
            throw new AssertionError( e );
        }
        finally
        {
            tools.release.countDown();
        }
    }

    private static Job progressViewJob()
    {
        Job job = Arrays.stream( Job.getJobManager().find( ToolExecutor.JOB_FAMILY ) )
                .filter( candidate -> candidate.getName().startsWith( "waitingTool" ) )
                .findFirst()
                .orElse( null );
        assertNotNull( job, "the operation runs as a job" );
        return job;
    }

    private static String text( McpSchema.CallToolResult result )
    {
        return ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
    }

    private static void waitFor( BooleanSupplier condition ) throws InterruptedException
    {
        long deadline = System.currentTimeMillis() + 10_000;
        while ( System.currentTimeMillis() < deadline )
        {
            if ( condition.getAsBoolean() )
            {
                return;
            }
            Thread.sleep( 20 );
        }
        throw new AssertionError( "Condition not met within 10s" );
    }
}
