package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.commons.lang3.exception.ExceptionUtils;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;

/**
 * Asks through a legacy (initialize/session) MCP exchange: the server sends
 * {@code elicitation/create} to the client in the middle of the {@code tools/call} and
 * waits for the answer.
 * <p>
 * The wait is bounded by the deadline given for this one call - the confirmation timeout
 * in force when it was asked - not by the server's request timeout, which is fixed when
 * the server is built. {@link com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory}
 * sets that request timeout to the {@link ConfirmationGate#maxTimeout() ceiling} so it
 * never cuts a confirmation short; a timeout preference change therefore applies to the
 * next confirmation without rebuilding anything. A timeout, a dropped connection or a
 * client error all end up as something other than {@link Decision#ACCEPTED}, so the
 * tool never runs on any of them.
 */
public final class ExchangeUserPrompter implements UserPrompter
{
    /**
     * Runs the blocking SDK call, so this thread can stop waiting at the deadline. The
     * number of threads is bounded by the gate's limit on pending confirmations.
     */
    private static final ExecutorService ASKER = Executors.newCachedThreadPool( new java.util.concurrent.ThreadFactory()
    {
        private final AtomicLong counter = new AtomicLong();

        @Override
        public Thread newThread( Runnable runnable )
        {
            Thread thread = new Thread( runnable, "assistai-mcp-confirm-" + counter.incrementAndGet() );
            thread.setDaemon( true );
            return thread;
        }
    } );

    private final McpSyncServerExchange exchange;
    private final Duration              deadline;

    /**
     * @param exchange the exchange of the tool call being confirmed; may be {@code null},
     *                 in which case nothing can be asked
     * @param deadline how long to wait for the answer
     */
    public ExchangeUserPrompter( McpSyncServerExchange exchange, Duration deadline )
    {
        this.exchange = exchange;
        this.deadline = Objects.requireNonNull( deadline );
    }

    /**
     * Whether the client declared form elicitation. An empty {@code elicitation} object
     * means form only; a client that declared only {@code url} cannot be asked.
     */
    @Override
    public boolean canPrompt()
    {
        if ( exchange == null )
        {
            return false;
        }
        McpSchema.ClientCapabilities capabilities = exchange.getClientCapabilities();
        if ( capabilities == null || capabilities.elicitation() == null )
        {
            return false;
        }
        McpSchema.ClientCapabilities.Elicitation elicitation = capabilities.elicitation();
        return elicitation.form() != null || elicitation.url() == null;
    }

    @Override
    public Decision confirm( String message )
    {
        if ( !canPrompt() )
        {
            return Decision.UNSUPPORTED;
        }
        // One deadline for the whole confirmation, fixed now and sent along: a client in
        // this process closes its dialog at the very instant this side stops waiting.
        // The wall-clock value travels in _meta; this side measures its own wait on the
        // monotonic clock, so a wall-clock step cannot stretch or cut it short.
        long started = System.nanoTime();
        long until = System.currentTimeMillis() + deadline.toMillis();
        var request = new McpSchema.ElicitFormRequest( message, ConfirmationForm.requestedSchema(), Map.of( ConfirmationForm.DEADLINE_META, until ) );
        Future<McpSchema.ElicitResult> answer = ASKER.submit( () -> exchange.createElicitation( request ) );
        try
        {
            long remaining = Math.max( 0, deadline.toNanos() - ( System.nanoTime() - started ) );
            McpSchema.ElicitResult result = answer.get( remaining, TimeUnit.NANOSECONDS );
            if ( result == null || result.action() == null )
            {
                return Decision.CANCELLED;
            }
            return ConfirmationForm.decide( result.action().name(), result.content() );
        }
        catch ( TimeoutException e )
        {
            // Interrupting the asking thread makes the SDK's block() give up and frees the
            // thread; a late answer from the client then finds nobody listening.
            answer.cancel( true );
            return Decision.TIMED_OUT;
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
            answer.cancel( true );
            return Decision.CANCELLED;
        }
        catch ( ExecutionException e )
        {
            boolean timedOut = ExceptionUtils.getThrowableList( e ).stream().anyMatch( TimeoutException.class::isInstance );
            return timedOut ? Decision.TIMED_OUT : Decision.CANCELLED;
        }
    }
}
