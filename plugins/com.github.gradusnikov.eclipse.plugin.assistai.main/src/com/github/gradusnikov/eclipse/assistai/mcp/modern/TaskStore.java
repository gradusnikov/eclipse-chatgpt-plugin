package com.github.gradusnikov.eclipse.assistai.mcp.modern;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import com.github.gradusnikov.eclipse.assistai.mcp.operations.Operation;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.modern.JsonRpc.JSONRPCResponse.JSONRPCError;
import io.modelcontextprotocol.modern.McpSchema;

/**
 * The tasks one 2026-07-28 server has handed out, adapted from the
 * {@link com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry}
 * operations doing the work.
 * <p>
 * The registry is not a task store: its ids are global and sequential (guessable), and
 * it keeps only the last few finished operations. So each task gets its own random id,
 * belongs to the server that created it, and keeps its final result here, converted
 * once, for {@link #RETENTION} after it ends - however many operations finish in the
 * meantime. A task that is still working is never expired.
 * <p>
 * The task id starts with the operation's id ({@code op-12-<random>}), and every view
 * of the task names that operation, so a client that shows only the task still leads
 * to {@code getOperationStatus} - for progress, intermediate results and output paging
 * - and to {@code cancelOperation}. The random part keeps the task id unguessable.
 * <p>
 * Status follows the extension's rules: a tool result - even one with
 * {@code isError: true} - is {@code completed}; {@code failed} is reserved for a
 * protocol-level error (here: a result that could not be produced at all); a task
 * whose operation was cancelled is {@code cancelled}. Cancelling is cooperative and
 * races with completion: whichever terminal state the operation reaches first stands.
 * Tasks never ask for input - confirmation happens before a task is created - so
 * {@code input_required} does not occur.
 */
public final class TaskStore
{
    /** How long a finished task's result stays retrievable. */
    public static final Duration RETENTION = Duration.ofHours( 1 );

    /** The polling interval suggested to clients. */
    public static final long POLL_INTERVAL_MS = 2_000L;

    /** Task statuses as they appear on the wire. */
    public static final String WORKING   = "working";
    public static final String COMPLETED = "completed";
    public static final String FAILED    = "failed";
    public static final String CANCELLED = "cancelled";

    private static final TypeRef<Map<String, Object>> MAP = new TypeRef<>()
    {
    };

    /**
     * A snapshot of a task.
     *
     * @param taskId        its id
     * @param operationId   the id of the operation doing the work
     * @param status        one of the status constants
     * @param statusMessage a human-readable progress line, or {@code null}
     * @param createdAt     when it was created
     * @param lastUpdatedAt when its status last changed
     * @param result        the final tool result, for {@code completed}
     * @param error         the protocol error, for {@code failed}
     */
    public record TaskView( String taskId, String operationId, String status, String statusMessage, Instant createdAt, Instant lastUpdatedAt,
            Map<String, Object> result, JSONRPCError error )
    {
    }

    private static final class Entry
    {
        final String    taskId;
        final String    server;
        final Operation operation;
        final Instant   createdAt;

        /** Set once, when the task ends; never changed afterwards. Guarded by this. */
        TaskView        terminal;
        /** Whether a client cancelled before the task ended. Guarded by this. */
        boolean         cancelRequested;

        Entry( String taskId, String server, Operation operation, Instant createdAt )
        {
            this.taskId = taskId;
            this.server = server;
            this.operation = operation;
            this.createdAt = createdAt;
        }

        synchronized TaskView terminal()
        {
            return terminal;
        }
    }

    private final Map<String, Entry> tasks = new ConcurrentHashMap<>();
    private final McpJsonMapper      mapper;
    private final Clock              clock;
    private final BiConsumer<Duration, Runnable> scheduler;

    /**
     * @param mapper converts results to their wire form
     * @param clock  the time source
     */
    public TaskStore( McpJsonMapper mapper, Clock clock )
    {
        this( mapper, clock, ( delay, task ) -> CompletableFuture.delayedExecutor( delay.toMillis(), TimeUnit.MILLISECONDS ).execute( task ) );
    }

    /**
     * @param mapper    converts results to their wire form
     * @param clock     the time source
     * @param scheduler runs a task after a delay - the purge that lets a finished task's
     *                  result go even if nobody polls the store again
     */
    TaskStore( McpJsonMapper mapper, Clock clock, BiConsumer<Duration, Runnable> scheduler )
    {
        this.mapper = Objects.requireNonNull( mapper );
        this.clock = Objects.requireNonNull( clock );
        this.scheduler = Objects.requireNonNull( scheduler );
    }

    /**
     * @return how many tasks are kept, expired or not - without purging
     */
    int size()
    {
        return tasks.size();
    }

    /**
     * Records a task for running work. The task exists - and can be polled - before this
     * returns, as the extension requires before the handle is sent.
     *
     * @param server    the server handing it out
     * @param operation the operation doing the work
     * @param result    completes with the legacy-schema tool result
     * @return the new task's id
     */
    public String create( String server, Operation operation, CompletableFuture<io.modelcontextprotocol.spec.McpSchema.CallToolResult> result )
    {
        purgeExpired();
        String taskId = operation.getId() + "-" + UUID.randomUUID();
        Entry entry = new Entry( taskId, server, operation, clock.instant() );
        tasks.put( taskId, entry );
        result.whenComplete( ( value, failure ) -> end( entry, value, failure ) );
        return taskId;
    }

    /**
     * Publishes the task's terminal state - once. Whatever a poll sees after this never
     * changes, however cancellation and completion interleave: a cancellation that came
     * first makes it {@code cancelled}, one that comes later finds it ended and does
     * nothing.
     */
    private void end( Entry entry, io.modelcontextprotocol.spec.McpSchema.CallToolResult value, Throwable failure )
    {
        Map<String, Object> converted = null;
        JSONRPCError error = null;
        if ( failure == null && value != null )
        {
            try
            {
                converted = mapper.convertValue( ModernMcpServerFactory.toModern( value, mapper ), MAP );
            }
            catch ( RuntimeException e )
            {
                error = new JSONRPCError( McpSchema.ErrorCodes.INTERNAL_ERROR, "The tool result could not be converted", null );
            }
        }
        else
        {
            error = new JSONRPCError( McpSchema.ErrorCodes.INTERNAL_ERROR, "The task ended without a result", null );
        }
        Instant ended = clock.instant();
        var work = entry.operation.getFuture();
        String operationId = entry.operation.getId();
        synchronized ( entry )
        {
            if ( entry.terminal != null )
            {
                return;
            }
            if ( entry.cancelRequested || ( work != null && work.isCancelled() ) )
            {
                entry.terminal = new TaskView( entry.taskId, operationId, CANCELLED, entry.operation.cancelledMessage(), entry.createdAt, ended,
                        null, null );
            }
            else if ( error != null )
            {
                entry.terminal = new TaskView( entry.taskId, operationId, FAILED, error.message() + " (" + operationId + ")", entry.createdAt,
                        ended, null, error );
            }
            else
            {
                entry.terminal = new TaskView( entry.taskId, operationId, COMPLETED, "Completed (" + operationId + ")", entry.createdAt, ended,
                        converted, null );
            }
        }
        // A store nobody polls any more - its server disabled, say - must still let go of
        // the result once it expires, so expiry does not wait for the next create or get.
        scheduler.accept( RETENTION.plusSeconds( 1 ), this::purgeExpired );
    }

    /**
     * @param server the server asking
     * @param taskId a task id
     * @return the task, if this server handed it out and it has not expired
     */
    public Optional<TaskView> get( String server, String taskId )
    {
        purgeExpired();
        return find( server, taskId ).map( this::view );
    }

    /**
     * Requests cancellation. Has no effect on a task that already ended.
     *
     * @param server the server asking
     * @param taskId a task id
     * @return whether the task exists
     */
    public boolean cancel( String server, String taskId )
    {
        Optional<Entry> found = find( server, taskId );
        if ( found.isEmpty() )
        {
            return false;
        }
        Entry entry = found.get();
        synchronized ( entry )
        {
            if ( entry.terminal != null || entry.cancelRequested )
            {
                return true; // already ended, or already being cancelled
            }
            entry.cancelRequested = true;
        }
        entry.operation.cancel( "by tasks/cancel" );
        return true;
    }

    /**
     * @param server the server asking
     * @param taskId a task id
     * @return whether the task exists for that server
     */
    public boolean exists( String server, String taskId )
    {
        return find( server, taskId ).isPresent();
    }

    private Optional<Entry> find( String server, String taskId )
    {
        Entry entry = taskId == null ? null : tasks.get( taskId );
        return entry != null && entry.server.equals( server ) ? Optional.of( entry ) : Optional.empty();
    }

    private TaskView view( Entry entry )
    {
        TaskView terminal = entry.terminal();
        if ( terminal != null )
        {
            return terminal;
        }
        return new TaskView( entry.taskId, entry.operation.getId(), WORKING, workingMessage( entry.operation ), entry.createdAt, entry.createdAt,
                null, null );
    }

    /**
     * @return the operation's id, and its progress line if it has one: a client that
     *         shows the task's status shows where to poll the operation
     */
    private static String workingMessage( Operation operation )
    {
        String progress = operation.getProgress();
        return progress == null || progress.isBlank() ? "Running as " + operation.getId() : operation.getId() + ": " + progress;
    }

    void purgeExpired()
    {
        Instant cutoff = clock.instant().minus( RETENTION );
        List<String> expired = new ArrayList<>();
        tasks.forEach( ( id, entry ) -> {
            TaskView terminal = entry.terminal();
            if ( terminal != null && terminal.lastUpdatedAt().isBefore( cutoff ) )
            {
                expired.add( id );
            }
        } );
        expired.forEach( tasks::remove );
    }
}
