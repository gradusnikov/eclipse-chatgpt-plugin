package com.github.gradusnikov.eclipse.assistai.mcp.operations;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;

import com.github.gradusnikov.eclipse.assistai.mcp.McpJson;
import com.github.gradusnikov.eclipse.assistai.mcp.McpPlainText;
import com.github.gradusnikov.eclipse.assistai.mcp.StructuredToolResult;

/**
 * A single execution of a tool declared with
 * {@code @Tool( longExecution = true )}.
 * <p>
 * The tool body itself stays synchronous. This object is what lets its execution
 * outlive the MCP call that started it: it holds the running future, the output
 * produced so far, a progress line, and the hooks needed to abort the underlying
 * work. Callers reach it by id through {@code getOperationStatus} and
 * {@code cancelOperation}.
 */
public class Operation
{
    private final String id;

    private final String toolName;

    private final String label;

    private final long startedNanos = System.nanoTime();

    private final long startedWallMillis = System.currentTimeMillis();

    private final OperationOutputBuffer output = new OperationOutputBuffer();

    private final List<Runnable> cancelHooks = new CopyOnWriteArrayList<>();

    private final List<Runnable> completionHooks = new CopyOnWriteArrayList<>();

    private final IProgressMonitor monitor = new OperationMonitor();

    private volatile CompletableFuture<Object> future;

    private volatile OperationState state = OperationState.RUNNING;

    private volatile String progress;

    private volatile String consoleHint;

    /**
     * Typed incremental results produced while the operation is running.
     * <p>
     * A {@code LinkedHashMap} from a caller-defined type key (e.g. {@code "summary"},
     * {@code "results"}) to a human-readable snapshot of that result type. Tools
     * update individual keys as work progresses; callers may request specific keys
     * or all keys via {@code getOperationStatus(includeResults=...)}. {@code null}
     * means no domain results have been published yet.
     * <p>
     * Access is guarded by the map's own monitor.
     */
    private final Map<String, String> intermediateResults = new LinkedHashMap<>();

    /**
     * Auto-backoff poll sequence index used when the caller omits {@code waitSeconds}.
     * Increments on each poll; capped at the end of the backoff table.
     */
    private final AtomicInteger pollCount = new AtomicInteger( 0 );

    /** Backoff wait seconds: 2, 3, 5, 10, 15, 15, 15, … */
    private static final int[] POLL_BACKOFF_SECONDS = { 2, 3, 5, 10, 15 };

    private volatile Object result;

    private volatile Throwable failure;

    private volatile long finishedNanos;

    private volatile boolean cancelRequested;

    /** Who cancelled, as a phrase ("by cancelOperation"), or null when not known. */
    private volatile String cancelOrigin;

    private volatile Thread workerThread;

    /**
     * Guards interrupting {@link #workerThread} against its detach: once the tool body
     * has detached and cleared its interrupt flag, a late cancel must not interrupt the
     * pooled thread, which by then may be running something else.
     */
    private final Object workerLock = new Object();

    /** Monitor of the Eclipse job running this operation, while it runs. */
    private volatile IProgressMonitor jobMonitor;

    Operation( String id, String toolName, String label )
    {
        this.id = id;
        this.toolName = toolName;
        this.label = label;
    }

    public String getId()
    {
        return id;
    }

    public String getToolName()
    {
        return toolName;
    }

    /** Human readable description of what this operation is working on, may be null. */
    public String getLabel()
    {
        return label;
    }

    public OperationState getState()
    {
        return state;
    }

    public boolean isTerminal()
    {
        return state.isTerminal();
    }

    public OperationOutputBuffer output()
    {
        return output;
    }

    /**
     * A progress monitor tied to this operation's cancellation. Long running code
     * must pass this instead of a {@link NullProgressMonitor}, which can never be
     * cancelled: that is the difference between an operation that can be aborted
     * and one that parks a thread forever. Task names reported through it become
     * this operation's progress line.
     */
    public IProgressMonitor monitor()
    {
        return monitor;
    }

    public String getProgress()
    {
        return progress;
    }

    public void setProgress( String progress )
    {
        this.progress = progress;
    }

    /** Name of an Eclipse console carrying this operation's output, if any. */
    public String getConsoleHint()
    {
        return consoleHint;
    }

    public void setConsoleHint( String consoleHint )
    {
        this.consoleHint = consoleHint;
    }

    /**
     * Returns an unmodifiable snapshot of all typed intermediate results published
     * so far, keyed by result type (e.g. {@code "summary"}, {@code "results"}).
     * Returns an empty map when no results have been published yet.
     */
    public Map<String, String> getIntermediateResults()
    {
        synchronized ( intermediateResults )
        {
            return Collections.unmodifiableMap( new LinkedHashMap<>( intermediateResults ) );
        }
    }

    /**
     * Returns the intermediate result for a specific type key, or {@code null} if
     * that key has not been published yet.
     */
    public String getIntermediateResult( String type )
    {
        synchronized ( intermediateResults )
        {
            return intermediateResults.get( type );
        }
    }

    /**
     * Publishes or updates a typed intermediate result snapshot.
     * <p>
     * Tools call this after each logical unit of work to surface structured
     * feedback while the operation is still running. Each call overwrites the
     * previous value for the given {@code type}.
     *
     * @param type  short label for the result type (e.g. {@code "summary"},
     *              {@code "results"})
     * @param value human-readable snapshot, or {@code null} to remove the key
     */
    public void setIntermediateResult( String type, String value )
    {
        synchronized ( intermediateResults )
        {
            if ( value == null )
            {
                intermediateResults.remove( type );
            }
            else
            {
                intermediateResults.put( type, value );
            }
        }
    }

    /**
     * Returns the wait time in seconds recommended for the next poll, based on an
     * auto-increasing backoff sequence (2 → 3 → 5 → 10 → 15, then capped at 15).
     * Each call advances the internal counter regardless of whether the operation
     * is still running, so callers should only invoke this once per poll cycle.
     */
    public int nextAutoPollWaitSeconds()
    {
        int idx = Math.min( pollCount.getAndIncrement(), POLL_BACKOFF_SECONDS.length - 1 );
        return POLL_BACKOFF_SECONDS[idx];
    }

    /**
     * Registers work to run when the operation is cancelled - terminating a launched
     * JVM, cancelling an Eclipse job. Interrupting the tool thread alone does not
     * stop a process that the tool merely started.
     */
    public void addCancelHook( Runnable hook )
    {
        cancelHooks.add( hook );
    }

    /**
     * Registers cleanup to run once the operation reaches a terminal state, however
     * it got there - detaching stream listeners, removing debug event listeners.
     */
    public void addCompletionHook( Runnable hook )
    {
        completionHooks.add( hook );
        if ( isTerminal() )
        {
            runQuietly( hook );
        }
    }

    /** Wall clock time this operation has been running, or ran for. */
    public double elapsedSeconds()
    {
        long end = finishedNanos > 0 ? finishedNanos : System.nanoTime();
        return ( end - startedNanos ) / 1_000_000_000.0;
    }

    /** Wall clock start, for callers that need to correlate with files on disk. */
    public long getStartedWallMillis()
    {
        return startedWallMillis;
    }

    /**
     * The result as a person should read it.
     * <p>
     * A structured result carries its own rendering, so it is unwrapped rather than
     * passed to {@code toString()} - which for a record would yield
     * {@code TestRunResponse[status=..., ...]} instead of the result.
     * <p>
     * A bare record is rendered exactly as {@code McpServerFactory.createCallToolResult}
     * renders it, for the reason given on {@link #getStructuredResult()}: a run must not
     * read differently depending on whether it was collected inline or polled for. These
     * are the results most worth rendering well - a tool runs long precisely when it has
     * a lot to say.
     */
    public String getResultText()
    {
        if ( result instanceof StructuredToolResult structured )
        {
            return structured.text();
        }
        if ( result instanceof Record payload )
        {
            return McpPlainText.render( McpJson.toMap( payload ) );
        }
        return Optional.ofNullable( result ).map( Object::toString ).orElse( "" );
    }

    /**
     * The payload a client branches on, or null when this operation produced only text.
     * <p>
     * A record is its own payload, by the same rule the immediate path applies in
     * {@code McpServerFactory.createCallToolResult}. Without that, a long running tool
     * returning a record bare - which is what every other tool does - reached a polling
     * caller with no structured content at all and its {@code toString()} as the text,
     * so the result of a run differed depending on whether it was collected inline or
     * through {@code getOperationStatus}. The alternative was making these tools alone
     * wrap their payload, which is a rule with no reason a tool author could infer.
     */
    public Object getStructuredResult()
    {
        if ( result instanceof StructuredToolResult structured )
        {
            return structured.data();
        }
        return result instanceof Record ? result : null;
    }

    public Throwable getFailure()
    {
        return failure;
    }

    public boolean isCancelRequested()
    {
        return cancelRequested;
    }

    /**
     * What a caller is told about a cancelled operation, e.g.
     * {@code "runJUnitPluginTests was cancelled (op-3) from the Eclipse Progress view."}
     * It names the tool and the operation, which an exception's class name does not.
     */
    public String cancelledMessage()
    {
        String origin = cancelOrigin;
        return toolName + " was cancelled (" + id + ")" + ( origin == null ? "" : " " + origin ) + ".";
    }

    public CompletableFuture<Object> getFuture()
    {
        return future;
    }

    void setFuture( CompletableFuture<Object> future )
    {
        this.future = future;
        if ( cancelRequested )
        {
            // Cancelled before the future was attached.
            future.cancel( true );
        }
        future.whenComplete( ( value, error ) -> complete( value, error ) );
    }

    /**
     * Aborts the operation: runs the cancel hooks (which stop the real work) and
     * interrupts the tool thread.
     */
    public void cancel()
    {
        cancel( null );
    }

    /**
     * Like {@link #cancel()}, recording who cancelled for {@link #cancelledMessage()}.
     * Only the first cancellation's origin is kept.
     *
     * @param origin a phrase completing "was cancelled", such as
     *               {@code "by cancelOperation"}, or null
     */
    public void cancel( String origin )
    {
        synchronized ( workerLock )
        {
            if ( !cancelRequested )
            {
                cancelOrigin = origin;
            }
        }
        cancelRequested = true;
        cancelHooks.forEach( this::runQuietly );

        // CompletableFuture.cancel( true ) does NOT interrupt the running thread - its
        // contract says interrupts are not used - so a tool blocked in await() or sleep()
        // would carry on as a zombie. Interrupting the worker ourselves is what actually
        // stops it.
        synchronized ( workerLock )
        {
            Thread worker = workerThread;
            if ( worker != null )
            {
                worker.interrupt();
            }
        }

        CompletableFuture<Object> current = future;
        if ( current != null )
        {
            current.cancel( true );
        }
    }

    /**
     * Binds the thread running the tool body, so cancellation can interrupt it.
     */
    public void attachWorkerThread( Thread thread )
    {
        synchronized ( workerLock )
        {
            this.workerThread = thread;
            if ( cancelRequested && thread != null )
            {
                thread.interrupt();
            }
        }
    }

    /**
     * Binds the progress monitor of the Eclipse job running this operation, or unbinds
     * it with {@code null}. While bound, what is reported through {@link #monitor()}
     * also reaches the job, so it shows in the Progress view, and cancelling the job
     * there is seen by {@link IProgressMonitor#isCanceled()}.
     */
    public void attachJobMonitor( IProgressMonitor monitor )
    {
        this.jobMonitor = monitor;
    }

    private void complete( Object value, Throwable error )
    {
        finishedNanos = System.nanoTime();
        output.flush();
        if ( cancelRequested )
        {
            state = OperationState.CANCELLED;
        }
        else if ( error != null )
        {
            failure = error;
            state = OperationState.FAILED;
        }
        else
        {
            result = value;
            state = OperationState.COMPLETED;
        }
        completionHooks.forEach( this::runQuietly );
    }

    /**
     * Hooks are best effort cleanup and must never derail the operation's own
     * bookkeeping, so a failing one is recorded in the output rather than thrown.
     */
    private void runQuietly( Runnable hook )
    {
        try
        {
            hook.run();
        }
        catch ( Exception e )
        {
            output.append( "operation hook failed: " + e, true );
        }
    }

    private void setProgressIfPresent( String name )
    {
        if ( name != null && !name.isBlank() )
        {
            progress = name;
        }
    }

    /**
     * Reports cancellation to code that polls {@link IProgressMonitor#isCanceled()},
     * which is how JDT searches, refactorings and builds become interruptible.
     */
    private final class OperationMonitor extends NullProgressMonitor
    {
        @Override
        public boolean isCanceled()
        {
            IProgressMonitor job = jobMonitor;
            return cancelRequested || Thread.currentThread().isInterrupted() || ( job != null && job.isCanceled() );
        }

        @Override
        public void setCanceled( boolean value )
        {
            if ( value )
            {
                cancelRequested = true;
            }
        }

        @Override
        public void beginTask( String name, int totalWork )
        {
            setProgressIfPresent( name );
            IProgressMonitor job = jobMonitor;
            if ( job != null )
            {
                job.beginTask( name, totalWork );
            }
        }

        @Override
        public void setTaskName( String name )
        {
            setProgressIfPresent( name );
            IProgressMonitor job = jobMonitor;
            if ( job != null )
            {
                job.setTaskName( name );
            }
        }

        @Override
        public void subTask( String name )
        {
            setProgressIfPresent( name );
            IProgressMonitor job = jobMonitor;
            if ( job != null )
            {
                job.subTask( name );
            }
        }

        @Override
        public void worked( int work )
        {
            IProgressMonitor job = jobMonitor;
            if ( job != null )
            {
                job.worked( work );
            }
        }

        @Override
        public void internalWorked( double work )
        {
            IProgressMonitor job = jobMonitor;
            if ( job != null )
            {
                job.internalWorked( work );
            }
        }

        @Override
        public void done()
        {
            IProgressMonitor job = jobMonitor;
            if ( job != null )
            {
                job.done();
            }
        }
    }
}
