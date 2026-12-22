package com.github.gradusnikov.eclipse.assistai.mcp;

import java.util.Objects;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;

/**
 * Restarts MCP servers in the background, after their settings changed.
 * <p>
 * A restart rebuilds every server and takes seconds. Doing it on the UI thread for every
 * ticked tool froze the preference dialog, so a restart waits a moment for further changes
 * and then serves all of them at once. Restarts of one restarter never overlap.
 */
public final class McpServerRestarter
{
    public static final long DELAY_MILLIS = 1000;

    private final long delayMillis;
    private final Job  job;
    /** Guarded by this. */
    private boolean    disposed;

    /**
     * @param name        shown in the Progress view while restarting
     * @param restart     rebuilds the servers
     * @param delayMillis how long to wait for further changes
     */
    public McpServerRestarter( String name, Runnable restart, long delayMillis, ILog logger )
    {
        Objects.requireNonNull( restart );
        Objects.requireNonNull( logger );
        this.delayMillis = delayMillis;
        this.job = Job.create( name, monitor -> {
            try
            {
                restart.run();
            }
            catch ( RuntimeException e )
            {
                logger.error( name + " failed: " + e.getMessage(), e );
            }
            return Status.OK_STATUS;
        } );
    }

    /** Asks for a restart. Returns at once. */
    public void restart()
    {
        schedule( delayMillis );
    }

    /** Asks for a restart that does not wait for further changes, for the first start. Returns at once. */
    public void restartNow()
    {
        schedule( 0 );
    }

    /** Drops a restart that is still waiting, and ignores all further ones. */
    public synchronized void dispose()
    {
        disposed = true;
        job.cancel();
    }

    private synchronized void schedule( long delay )
    {
        if ( disposed )
        {
            return;
        }
        // Pushes back a restart that is still waiting. One that is already running is left
        // to finish, and the job then runs again for the new request.
        if ( job.getState() != Job.RUNNING )
        {
            job.cancel();
        }
        job.schedule( delay );
    }
}
