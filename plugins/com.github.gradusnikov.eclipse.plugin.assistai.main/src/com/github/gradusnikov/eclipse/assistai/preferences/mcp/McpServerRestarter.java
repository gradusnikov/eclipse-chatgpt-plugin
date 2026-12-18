package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import java.util.Objects;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.http.HttpMcpServerRegistry;
import com.github.gradusnikov.eclipse.assistai.mcp.local.InMemoryMcpClientRetistry;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Restarts the MCP servers after a change on a preference page, in the background.
 * <p>
 * A restart rebuilds every server and takes seconds. Doing it on the UI thread for every
 * ticked tool froze the preference dialog, so a restart waits a moment for further changes
 * and then serves all of them at once. All restarts asked for here run in one job, so they
 * never overlap.
 */
@Creatable
@Singleton
public class McpServerRestarter
{
    static final long DELAY_MILLIS = 1000;

    private final ILog     logger;
    private final Runnable restartClients;
    private final Runnable restartHttp;
    private final long     delayMillis;
    private final Job      job;

    /** What the next run has to do. Guarded by this. */
    private boolean        clientsToo;
    private Runnable       whenDone;

    @Inject
    public McpServerRestarter( InMemoryMcpClientRetistry clientRegistry, HttpMcpServerRegistry httpRegistry, ILog logger )
    {
        this( clientRegistry::restart, httpRegistry::restart, DELAY_MILLIS, logger );
    }

    McpServerRestarter( Runnable restartClients, Runnable restartHttp, long delayMillis, ILog logger )
    {
        this.restartClients = Objects.requireNonNull( restartClients );
        this.restartHttp = Objects.requireNonNull( restartHttp );
        this.delayMillis = delayMillis;
        this.logger = Objects.requireNonNull( logger );
        this.job = Job.create( "Restarting AssistAI MCP servers", this::run );
    }

    /**
     * Restarts the servers of the built-in chat and the HTTP ones.
     *
     * @param done runs after the restart, on the job's thread; of several requests served
     *            by one restart only the last one's runs
     */
    public void restartAll( Runnable done )
    {
        synchronized ( this )
        {
            clientsToo = true;
            whenDone = done;
        }
        reschedule();
    }

    /** Restarts the HTTP servers only. */
    public void restartHttp()
    {
        reschedule();
    }

    private void reschedule()
    {
        // Pushes back a restart that is still waiting. One that is already running is left
        // to finish, and the job then runs again for the new request.
        if ( job.getState() != Job.RUNNING )
        {
            job.cancel();
        }
        job.schedule( delayMillis );
    }

    private IStatus run( IProgressMonitor monitor )
    {
        boolean clients;
        Runnable done;
        synchronized ( this )
        {
            clients = clientsToo;
            done = whenDone;
            clientsToo = false;
            whenDone = null;
        }
        try
        {
            if ( clients )
            {
                restartClients.run();
            }
            restartHttp.run();
        }
        catch ( RuntimeException e )
        {
            logger.error( "Restarting the MCP servers failed: " + e.getMessage(), e );
        }
        if ( done != null )
        {
            done.run();
        }
        return Status.OK_STATUS;
    }
}
