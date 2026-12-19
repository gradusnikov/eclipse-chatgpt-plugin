package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.eclipse.jdt.debug.core.IJavaHotCodeReplaceListener;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.results.HotCodeReplaceResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.WorkspaceBuildResponse.HotCodeReplaceOutcome;

/**
 * Hears what a build does to the running debug sessions, in place of the user.
 * <p>
 * JDT replaces changed classes after a build and reports a refusal in a dialog, which an
 * MCP caller cannot see. The dialog comes from a listener registered for all debug targets,
 * and JDT asks that one only about targets without a listener of their own. Giving every
 * target one for the length of the build therefore keeps the dialog away and brings the
 * outcome here.
 * <p>
 * The replace runs after the build has returned, also when the build failed or was
 * cancelled: JDT replaces whatever was compiled by then. So {@link #close()} does not stop
 * listening at once, but behind the replace in the queue both run in.
 */
final class HotCodeReplaceWatch implements AutoCloseable
{
    private static final long TIMEOUT_SECONDS = 30;

    private final List<Session> sessions;
    /** Whether {@link #await} handed the outcomes to a caller that reports them. */
    private volatile boolean    reported;

    private HotCodeReplaceWatch( List<Session> sessions )
    {
        this.sessions = sessions;
    }

    /** Starts listening to every Java debug session running now. */
    static HotCodeReplaceWatch start()
    {
        List<Session> sessions = Arrays.stream( DebugPlugin.getDefault().getLaunchManager().getDebugTargets() )
                .filter( target -> !target.isTerminated() && !target.isDisconnected() )
                .filter( IJavaDebugTarget.class::isInstance ).map( IJavaDebugTarget.class::cast )
                .map( Session::new ).toList();
        sessions.forEach( session -> session.target.addHotCodeReplaceListener( session ) );
        return new HotCodeReplaceWatch( sessions );
    }

    /**
     * Waits for the replace a finished build set off.
     * <p>
     * JDT queues it with {@link DebugPlugin#asyncExec} while the build is ending, and that
     * queue runs in order, so a task queued now runs once it is over - or at once when the
     * build changed no class.
     *
     * @return the outcome for each session that had something to replace
     */
    List<HotCodeReplaceOutcome> await( IProgressMonitor monitor )
    {
        if ( sessions.isEmpty() )
        {
            return List.of();
        }
        CountDownLatch done = new CountDownLatch( 1 );
        DebugPlugin.getDefault().asyncExec( done::countDown );
        boolean finished = false;
        try
        {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos( TIMEOUT_SECONDS );
            while ( !finished && !monitor.isCanceled() && System.nanoTime() < deadline )
            {
                finished = done.await( 200, TimeUnit.MILLISECONDS );
            }
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
        }
        reported = finished;
        List<HotCodeReplaceOutcome> outcomes = new ArrayList<>();
        for ( Session session : sessions )
        {
            HotCodeReplaceOutcome outcome = session.outcome( finished );
            if ( outcome != null )
            {
                outcomes.add( outcome );
            }
        }
        return List.copyOf( outcomes );
    }

    /**
     * Stops listening once a replace that is already queued is over. Returns immediately, so
     * it may be called on the UI thread. A refusal nobody was told about goes to the error log,
     * as the dialog that would have shown it was kept away.
     */
    @Override
    public void close()
    {
        if ( !sessions.isEmpty() )
        {
            DebugPlugin.getDefault().asyncExec( this::stopListening );
        }
    }

    private void stopListening()
    {
        for ( Session session : sessions )
        {
            session.target.removeHotCodeReplaceListener( session );
            HotCodeReplaceOutcome outcome = reported ? null : session.outcome( true );
            if ( outcome != null && outcome.status() != HotCodeReplaceResponse.Status.SUCCEEDED )
            {
                Activator.getDefault().getLog().warn( "Hot code replace in '" + outcome.launchName() + "': "
                        + outcome.status() + ". " + outcome.message() );
            }
        }
    }

    private static final class Session implements IJavaHotCodeReplaceListener
    {
        final IJavaDebugTarget target;
        private HotCodeReplaceResponse.Status status;
        private String message;

        Session( IJavaDebugTarget target )
        {
            this.target = target;
        }

        @Override
        public synchronized void hotCodeReplaceSucceeded( IJavaDebugTarget replaced )
        {
            // Obsolete methods are announced before the success they qualify.
            if ( status != HotCodeReplaceResponse.Status.OBSOLETE_METHODS )
            {
                status = HotCodeReplaceResponse.Status.SUCCEEDED;
            }
        }

        @Override
        public synchronized void hotCodeReplaceFailed( IJavaDebugTarget refused, DebugException exception )
        {
            // A null exception is JDT's way of saying the VM cannot hot swap at all.
            status = exception == null ? HotCodeReplaceResponse.Status.NOT_SUPPORTED : HotCodeReplaceResponse.Status.FAILED;
            message = exception == null ? "This VM cannot replace code. Restart the launch to run the new code."
                    : Objects.requireNonNullElse( exception.getMessage(), exception.toString() ) + " The running code is unchanged.";
        }

        @Override
        public synchronized void obsoleteMethods( IJavaDebugTarget mixed )
        {
            status = HotCodeReplaceResponse.Status.OBSOLETE_METHODS;
            message = "Methods already on the stack still run the old code until they return.";
        }

        /** @return what to report, or null when this session had nothing to replace */
        synchronized HotCodeReplaceOutcome outcome( boolean finished )
        {
            if ( status != null )
            {
                return new HotCodeReplaceOutcome( launchName(), status, message );
            }
            return finished ? null
                    : new HotCodeReplaceOutcome( launchName(), HotCodeReplaceResponse.Status.TIMED_OUT,
                            "The debugger did not report whether it replaced the changed classes." );
        }

        private String launchName()
        {
            ILaunchConfiguration configuration = target.getLaunch().getLaunchConfiguration();
            return configuration == null ? "unnamed launch" : configuration.getName();
        }
    }
}
