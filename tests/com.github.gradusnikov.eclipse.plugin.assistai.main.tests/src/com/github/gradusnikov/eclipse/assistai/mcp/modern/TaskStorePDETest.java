package com.github.gradusnikov.eclipse.assistai.mcp.modern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.TestClock;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.Operation;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;

import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.spec.McpSchema;

/**
 * The task adapter over operations: one immutable terminal state however cancellation
 * and completion interleave, and retention measured from the end.
 */
@Timeout( 60 )
public class TaskStorePDETest
{
    private final OperationRegistry registry = new OperationRegistry();

    private static McpSchema.CallToolResult ok( String text )
    {
        return McpSchema.CallToolResult.builder().addTextContent( text ).isError( false ).build();
    }

    /** A running operation whose work and whose result the test completes by hand. */
    private record Work( Operation operation, CompletableFuture<Object> work, CompletableFuture<McpSchema.CallToolResult> result )
    {
    }

    private Work start()
    {
        Operation operation = registry.register( "tool", "" );
        CompletableFuture<Object> work = new CompletableFuture<>();
        registry.attachFuture( operation, work );
        // As McpServerFactory derives it: the tool result once the work ends, an error
        // result if it was cancelled.
        CompletableFuture<McpSchema.CallToolResult> result = work.handle(
                ( value, error ) -> error == null ? ok( String.valueOf( value ) ) : McpSchema.CallToolResult.builder().addTextContent( "Error" ).isError( true ).build() );
        return new Work( operation, work, result );
    }

    private static TaskStore store( TestClock clock )
    {
        return new TaskStore( new JacksonMcpJsonMapperSupplier().get(), clock );
    }

    /**
     * A client may show only the task: its id and every status line still name the
     * operation, and the id stays unguessable.
     */
    @Test
    public void everyViewOfATaskNamesItsOperation()
    {
        var store = store( new TestClock() );
        var work = start();
        String opId = work.operation().getId();
        String id = store.create( "s", work.operation(), work.result() );
        String other = store.create( "s", work.operation(), work.result() );

        assertTrue( id.startsWith( opId + "-" ), id );
        assertNotEquals( id, other, "the random part keeps ids apart, even for one operation" );
        var running = store.get( "s", id ).orElseThrow();
        assertEquals( opId, running.operationId() );
        assertEquals( "Running as " + opId, running.statusMessage() );

        work.operation().setProgress( "Launching" );
        assertEquals( opId + ": Launching", store.get( "s", id ).orElseThrow().statusMessage() );

        work.work().complete( "done" );
        var ended = store.get( "s", id ).orElseThrow();
        assertEquals( TaskStore.COMPLETED, ended.status() );
        assertEquals( opId, ended.operationId() );
        assertTrue( ended.statusMessage().contains( opId ), ended.statusMessage() );
    }

    @Test
    public void aCompletedTaskStaysCompletedWhenCancelledAfterwards()
    {
        var store = store( new TestClock() );
        var work = start();
        String id = store.create( "s", work.operation(), work.result() );

        work.work().complete( "done" );
        assertEquals( TaskStore.COMPLETED, store.get( "s", id ).orElseThrow().status() );

        assertTrue( store.cancel( "s", id ) );
        assertEquals( TaskStore.COMPLETED, store.get( "s", id ).orElseThrow().status() );
        assertEquals( TaskStore.COMPLETED, store.get( "s", id ).orElseThrow().status() );
    }

    @Test
    public void aCancelledTaskStaysCancelledEvenIfItsWorkThenSucceeds()
    {
        var store = store( new TestClock() );
        Operation operation = registry.register( "tool", "" );
        registry.attachFuture( operation, new CompletableFuture<>() );
        // The tool result arrives through its own future, which cancelling the operation
        // does not cancel - so the work really can succeed after the cancellation.
        CompletableFuture<McpSchema.CallToolResult> result = new CompletableFuture<>();
        String id = store.create( "s", operation, result );

        assertTrue( store.cancel( "s", id ) );
        assertEquals( TaskStore.WORKING, store.get( "s", id ).orElseThrow().status(), "cancelling is cooperative" );
        assertTrue( result.complete( ok( "done anyway" ) ), "the work succeeded after the cancellation" );

        assertEquals( TaskStore.CANCELLED, store.get( "s", id ).orElseThrow().status() );
        assertEquals( TaskStore.CANCELLED, store.get( "s", id ).orElseThrow().status() );
    }

    /**
     * Cancellation and completion race while a poller watches throughout, round after
     * round; the poller must never see a terminal state change into another one. The
     * racers are released together by a barrier and the poller runs during, not after,
     * the race.
     */
    @Test
    public void raceBetweenCancelAndCompletionPublishesOneTerminalState() throws Exception
    {
        var store = store( new TestClock() );
        int[] outcomes = new int[2];
        for ( int round = 0; round < 300; round++ )
        {
            Operation operation = registry.register( "tool", "" );
            registry.attachFuture( operation, new CompletableFuture<>() );
            CompletableFuture<McpSchema.CallToolResult> result = new CompletableFuture<>();
            String id = store.create( "s", operation, result );

            var barrier = new java.util.concurrent.CyclicBarrier( 3 );
            var stop = new java.util.concurrent.atomic.AtomicBoolean();
            var seen = new java.util.concurrent.ConcurrentLinkedQueue<String>();
            var poller = CompletableFuture.runAsync( () -> {
                awaitQuietly( barrier );
                String last = null;
                boolean finalPoll = false;
                while ( !finalPoll )
                {
                    finalPoll = stop.get();
                    String status = store.get( "s", id ).orElseThrow().status();
                    if ( !status.equals( last ) )
                    {
                        seen.add( status ); // every change of what a poller sees
                        last = status;
                    }
                }
            } );
            var canceller = CompletableFuture.runAsync( () -> {
                awaitQuietly( barrier );
                store.cancel( "s", id );
            } );
            var completer = CompletableFuture.runAsync( () -> {
                awaitQuietly( barrier );
                result.complete( ok( "done" ) );
            } );
            canceller.get( 10, TimeUnit.SECONDS );
            completer.get( 10, TimeUnit.SECONDS );
            stop.set( true );
            poller.get( 10, TimeUnit.SECONDS );

            String terminal = null;
            for ( String status : seen )
            {
                if ( terminal != null )
                {
                    assertEquals( terminal, status, "round " + round + ": a terminal state changed: " + seen );
                }
                else if ( !TaskStore.WORKING.equals( status ) )
                {
                    terminal = status;
                }
            }
            assertTrue( TaskStore.COMPLETED.equals( terminal ) || TaskStore.CANCELLED.equals( terminal ), "round " + round + ": " + seen );
            outcomes[TaskStore.COMPLETED.equals( terminal ) ? 0 : 1]++;
        }
        System.out.println( "[TaskStorePDETest] race outcomes: completed=" + outcomes[0] + " cancelled=" + outcomes[1] );
    }

    private static void awaitQuietly( java.util.concurrent.CyclicBarrier barrier )
    {
        try
        {
            barrier.await( 10, TimeUnit.SECONDS );
        }
        catch ( Exception e )
        {
            throw new IllegalStateException( e );
        }
    }

    /**
     * A finished task's result goes away even if nobody ever polls or creates again -
     * say its server was disabled: ending schedules a purge past the retention.
     */
    @Test
    public void aFinishedTaskIsPurgedWithoutAnotherPoll()
    {
        var clock = new TestClock();
        var scheduled = new java.util.concurrent.CopyOnWriteArrayList<java.util.Map.Entry<Duration, Runnable>>();
        var store = new TaskStore( new JacksonMcpJsonMapperSupplier().get(), clock, ( delay, task ) -> scheduled.add( java.util.Map.entry( delay, task ) ) );
        var finished = start();
        var running = start();
        store.create( "s", finished.operation(), finished.result() );
        store.create( "s", running.operation(), running.result() );
        assertTrue( scheduled.isEmpty(), "nothing is scheduled while tasks run" );

        finished.work().complete( "done" );
        assertEquals( 1, scheduled.size() );
        assertTrue( scheduled.get( 0 ).getKey().compareTo( TaskStore.RETENTION ) > 0, "scheduled past the retention" );

        clock.advance( scheduled.get( 0 ).getKey() );
        assertEquals( 2, store.size(), "nobody polled: still there" );
        scheduled.get( 0 ).getValue().run();
        assertEquals( 1, store.size(), "the finished task was purged; the running one stays" );
    }

    @Test
    public void finishedTasksAreRetainedForAnHourAfterTheyEndAndRunningOnesForever()
    {
        var clock = new TestClock();
        var store = store( clock );
        var finished = start();
        var running = start();
        String finishedId = store.create( "s", finished.operation(), finished.result() );
        String runningId = store.create( "s", running.operation(), running.result() );

        clock.advance( Duration.ofHours( 2 ) );
        finished.work().complete( "done" ); // ends now, two hours after it started

        clock.advance( TaskStore.RETENTION.minusMinutes( 1 ) );
        assertTrue( store.get( "s", finishedId ).isPresent(), "retention counts from the end" );
        clock.advance( Duration.ofMinutes( 2 ) );
        assertTrue( store.get( "s", finishedId ).isEmpty(), "expired an hour after it ended" );
        assertEquals( TaskStore.WORKING, store.get( "s", runningId ).orElseThrow().status(), "a working task never expires" );
        assertTrue( store.get( "other-server", runningId ).isEmpty(), "tasks belong to the server that created them" );
    }

}
