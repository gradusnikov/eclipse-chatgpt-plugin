package com.github.gradusnikov.eclipse.assistai.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.IJobChangeListener;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.Operation;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationContext;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationState;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;

/**
 * A long execution tool runs as an Eclipse job, so the Progress view shows it with
 * its progress and can cancel it. These tests pin down that the job is there, that
 * progress and cancellation flow both ways, and that the caller's future behaves
 * exactly as it did when the tool ran on a plain executor thread.
 * <p>
 * Running as a job is opt-in. Most tests force it on; the ones at the end check that
 * the preference is off by default and that a long tool then runs as it always did.
 */
public class ToolExecutorJobPDETest
{
    private final OperationRegistry registry = new OperationRegistry();

    @BeforeEach
    public void runOperationsAsJobs()
    {
        ToolExecutor.setProgressViewJobs( () -> true );
    }

    @AfterEach
    public void restorePreference()
    {
        ToolExecutor.setProgressViewJobs( null );
        preferenceStore().setToDefault( McpPreferenceConstants.ASSISTAI_MCP_PROGRESS_VIEW_JOBS );
    }

    private static IPreferenceStore preferenceStore()
    {
        return Activator.getDefault().getPreferenceStore();
    }

    @McpServer( name = "job-test-server" )
    public static class JobTools
    {
        final CountDownLatch started = new CountDownLatch( 1 );

        final CountDownLatch release = new CountDownLatch( 1 );

        final AtomicBoolean invoked = new AtomicBoolean();

        final AtomicBoolean interrupted = new AtomicBoolean();

        final AtomicReference<Job> currentJob = new AtomicReference<>();

        @Tool( name = "blockingTool", description = "Blocks until released.", longExecution = true )
        public String blockingTool()
        {
            invoked.set( true );
            currentJob.set( Job.getJobManager().currentJob() );
            OperationContext.current().ifPresent( operation -> {
                IProgressMonitor monitor = operation.monitor();
                monitor.beginTask( "Blocking", 10 );
                monitor.worked( 3 );
                monitor.subTask( "waiting for release" );
            } );
            started.countDown();
            try
            {
                release.await();
            }
            catch ( InterruptedException e )
            {
                interrupted.set( true );
                Thread.currentThread().interrupt();
                return "cancelled";
            }
            return "released";
        }

        @Tool( name = "failingTool", description = "Always fails.", longExecution = true )
        public String failingTool()
        {
            throw new IllegalStateException( "kaboom" );
        }
    }

    private Operation start( JobTools tools, String toolName, String label )
    {
        Operation operation = registry.register( toolName, label );
        CompletableFuture<Object> future = new ToolExecutor( tools ).call( toolName, Map.of(), operation );
        registry.attachFuture( operation, future );
        return operation;
    }

    private static Job findJob( String namePrefix )
    {
        return Arrays.stream( Job.getJobManager().find( ToolExecutor.JOB_FAMILY ) )
                .filter( job -> job.getName().startsWith( namePrefix ) )
                .findFirst()
                .orElse( null );
    }

    @Test
    public void aLongToolShowsAsANonSystemJobNamedAfterTheTool() throws Exception
    {
        JobTools tools = new JobTools();
        Operation operation = start( tools, "blockingTool", "target=visible" );
        try
        {
            assertTrue( tools.started.await( 10, TimeUnit.SECONDS ) );
            Job job = findJob( "blockingTool: target=visible" );
            assertTrue( job != null, "no job in the tool family" );
            assertEquals( Job.RUNNING, job.getState() );
            assertFalse( job.isSystem(), "a system job is hidden from the Progress view by default" );
            assertFalse( job.isUser(), "a user job would open a modal progress dialog" );
            assertEquals( Job.LONG, job.getPriority() );
            assertNull( job.getRule(), "services take their own rules" );
            assertSame( job, tools.currentJob.get(), "the tool body runs inside the job" );
            assertEquals( "waiting for release", operation.getProgress() );
        }
        finally
        {
            tools.release.countDown();
        }
        assertEquals( "released", operation.getFuture().get( 10, TimeUnit.SECONDS ) );
        Job.getJobManager().join( ToolExecutor.JOB_FAMILY, new NullProgressMonitor() );
        assertNull( findJob( "blockingTool: target=visible" ) );
    }

    @Test
    public void aShortToolDoesNotRunAsAJob() throws Exception
    {
        JobTools tools = new JobTools();
        tools.release.countDown();
        Object result = new ToolExecutor( tools ).call( "blockingTool", Map.of() ).get( 10, TimeUnit.SECONDS );
        assertEquals( "released", result );
        assertNull( tools.currentJob.get() );
    }

    @Test
    public void progressReportedThroughTheOperationReachesTheJobMonitor()
    {
        Operation operation = registry.register( "progress", "label" );
        RecordingMonitor recording = new RecordingMonitor();
        operation.attachJobMonitor( recording );

        IProgressMonitor monitor = operation.monitor();
        monitor.beginTask( "Building", 100 );
        monitor.worked( 10 );
        monitor.internalWorked( 2.5 );
        monitor.setTaskName( "Building again" );
        monitor.subTask( "project a" );
        monitor.done();

        assertEquals( List.of( "beginTask Building 100", "worked 10", "internalWorked 2.5",
                "setTaskName Building again", "subTask project a", "done" ), recording.calls );
        assertEquals( "project a", operation.getProgress(), "the progress line is still kept" );

        assertFalse( monitor.isCanceled() );
        recording.setCanceled( true );
        assertTrue( monitor.isCanceled(), "a job cancelled in the Progress view is seen by the tool" );

        operation.attachJobMonitor( null );
        assertFalse( monitor.isCanceled() );
        monitor.worked( 5 );
        assertEquals( 6, recording.calls.size(), "nothing is forwarded once detached" );
    }

    @Test
    public void cancellingTheJobCancelsTheOperation() throws Exception
    {
        JobTools tools = new JobTools();
        Operation operation = start( tools, "blockingTool", "target=cancel-job" );
        assertTrue( tools.started.await( 10, TimeUnit.SECONDS ) );
        Job job = findJob( "blockingTool: target=cancel-job" );
        assertTrue( job != null );

        // What the Progress view's Cancel button does.
        job.cancel();

        waitFor( () -> operation.getState() == OperationState.CANCELLED );
        assertTrue( operation.isCancelRequested() );
        assertTrue( operation.getFuture().isCancelled() );
        waitFor( tools.interrupted::get );
        assertTrue( job.join( 10_000, null ) );
        assertEquals( IStatus.CANCEL, job.getResult().getSeverity() );
    }

    @Test
    public void cancelOperationEndsTheJob() throws Exception
    {
        JobTools tools = new JobTools();
        Operation operation = start( tools, "blockingTool", "target=cancel-operation" );
        assertTrue( tools.started.await( 10, TimeUnit.SECONDS ) );
        Job job = findJob( "blockingTool: target=cancel-operation" );
        assertTrue( job != null );

        String cancelled = registry.cancelOperation( operation.getId() );
        assertTrue( cancelled.contains( operation.getId() ), cancelled );

        assertTrue( job.join( 10_000, null ), "the job must end with the operation" );
        assertEquals( Job.NONE, job.getState() );
        assertEquals( IStatus.CANCEL, job.getResult().getSeverity() );
        waitFor( () -> operation.getState() == OperationState.CANCELLED );
        assertTrue( tools.interrupted.get() );
    }

    @Test
    public void aJobCancelledBeforeItRunsStillCompletesTheFuture() throws Exception
    {
        JobTools tools = new JobTools();
        String label = "target=cancel-before-run";
        IJobChangeListener cancelBeforeRun = new JobChangeAdapter()
        {
            @Override
            public void aboutToRun( IJobChangeEvent event )
            {
                Job job = event.getJob();
                if ( job.belongsTo( ToolExecutor.JOB_FAMILY ) && job.getName().contains( label ) )
                {
                    job.cancel();
                }
            }
        };
        Job.getJobManager().addJobChangeListener( cancelBeforeRun );
        AtomicReference<Operation> started = new AtomicReference<>();
        try
        {
            started.set( start( tools, "blockingTool", label ) );
            waitFor( () -> started.get().getFuture().isDone() );
        }
        finally
        {
            Job.getJobManager().removeJobChangeListener( cancelBeforeRun );
            tools.release.countDown();
        }
        Operation operation = started.get();
        assertTrue( operation.getFuture().isCancelled() );
        assertFalse( tools.invoked.get(), "the tool body never ran" );
        waitFor( () -> operation.getState() == OperationState.CANCELLED );
    }

    @Test
    public void resultsAndExceptionsFlowThroughTheFutureAsBefore() throws Exception
    {
        JobTools tools = new JobTools();
        tools.release.countDown();
        Operation succeeding = start( tools, "blockingTool", "target=result" );
        assertEquals( "released", succeeding.getFuture().get( 10, TimeUnit.SECONDS ) );

        ToolExecutor executor = new ToolExecutor( tools );
        Operation failing = registry.register( "failingTool", "target=failure" );
        CompletableFuture<Object> asJob = executor.call( "failingTool", Map.of(), failing );
        CompletableFuture<Object> onPool = executor.call( "failingTool", Map.of() );

        ExecutionException jobError = assertThrows( ExecutionException.class, () -> asJob.get( 10, TimeUnit.SECONDS ) );
        ExecutionException poolError = assertThrows( ExecutionException.class, () -> onPool.get( 10, TimeUnit.SECONDS ) );
        assertSame( poolError.getCause().getClass(), jobError.getCause().getClass() );
        assertEquals( poolError.getCause().getMessage(), jobError.getCause().getMessage() );
        assertTrue( rootCause( jobError ) instanceof IllegalStateException );
        assertEquals( "kaboom", rootCause( jobError ).getMessage() );

        // What whenComplete and handle see, which the registry and the task path use.
        Throwable seenByHandle = asJob.handle( ( value, error ) -> error ).get();
        assertInstanceOf( CompletionException.class, seenByHandle );
        assertSame( onPool.handle( ( value, error ) -> error ).get().getClass(), seenByHandle.getClass() );

        registry.attachFuture( failing, asJob );
        waitFor( () -> failing.getState() == OperationState.FAILED );
        Job.getJobManager().join( ToolExecutor.JOB_FAMILY, new NullProgressMonitor() );
    }

    @Test
    public void aFailedToolEndsItsJobWithoutAnErrorStatus() throws Exception
    {
        JobTools tools = new JobTools();
        AtomicReference<IStatus> result = new AtomicReference<>();
        IJobChangeListener listener = new JobChangeAdapter()
        {
            @Override
            public void done( IJobChangeEvent event )
            {
                if ( event.getJob().getName().contains( "target=no-error-dialog" ) )
                {
                    result.set( event.getResult() );
                }
            }
        };
        Job.getJobManager().addJobChangeListener( listener );
        try
        {
            Operation operation = registry.register( "failingTool", "target=no-error-dialog" );
            CompletableFuture<Object> future = new ToolExecutor( tools ).call( "failingTool", Map.of(), operation );
            assertThrows( ExecutionException.class, () -> future.get( 10, TimeUnit.SECONDS ) );
            waitFor( () -> result.get() != null );
        }
        finally
        {
            Job.getJobManager().removeJobChangeListener( listener );
        }
        assertEquals( IStatus.OK, result.get().getSeverity(), "an ERROR status would pop up a dialog" );
    }

    @Test
    public void theJobNameIsTheToolAndItsLabelOnOneLine()
    {
        assertEquals( "buildWorkspace", ToolExecutor.jobName( "buildWorkspace", null ) );
        assertEquals( "buildWorkspace", ToolExecutor.jobName( "buildWorkspace", " " ) );
        assertEquals( "runTests: project=a, class=b", ToolExecutor.jobName( "runTests", "project=a,\n class=b" ) );
        String longLabel = "x".repeat( 200 );
        String name = ToolExecutor.jobName( "runTests", longLabel );
        assertEquals( "runTests: ".length() + ToolExecutor.MAX_JOB_LABEL, name.length() );
        assertTrue( name.endsWith( "\u2026" ) );
    }

    @Test
    public void runningAsJobsIsOffByDefault()
    {
        assertFalse( preferenceStore().getDefaultBoolean( McpPreferenceConstants.ASSISTAI_MCP_PROGRESS_VIEW_JOBS ) );
        assertFalse( preferenceStore().getBoolean( McpPreferenceConstants.ASSISTAI_MCP_PROGRESS_VIEW_JOBS ) );
    }

    @Test
    public void withThePreferenceOffALongToolRunsWithoutAJob() throws Exception
    {
        ToolExecutor.setProgressViewJobs( null );
        JobTools tools = new JobTools();
        Operation operation = start( tools, "blockingTool", "target=no-job" );
        try
        {
            assertTrue( tools.started.await( 10, TimeUnit.SECONDS ) );
            assertNull( findJob( "blockingTool: target=no-job" ) );
            assertNull( tools.currentJob.get(), "the tool body runs on a plain tool thread" );
            assertEquals( "waiting for release", operation.getProgress() );
        }
        finally
        {
            tools.release.countDown();
        }
        assertEquals( "released", operation.getFuture().get( 10, TimeUnit.SECONDS ) );
        waitFor( () -> operation.getState() == OperationState.COMPLETED );
    }

    @Test
    public void withThePreferenceOffCancelStillStopsTheTool() throws Exception
    {
        ToolExecutor.setProgressViewJobs( null );
        JobTools tools = new JobTools();
        Operation operation = start( tools, "blockingTool", "target=no-job-cancel" );
        assertTrue( tools.started.await( 10, TimeUnit.SECONDS ) );
        assertNull( findJob( "blockingTool: target=no-job-cancel" ) );

        registry.cancelOperation( operation.getId() );

        waitFor( () -> operation.getState() == OperationState.CANCELLED );
        waitFor( tools.interrupted::get );
    }

    @Test
    public void thePreferenceIsReadAtEachCall() throws Exception
    {
        ToolExecutor.setProgressViewJobs( null );
        preferenceStore().setValue( McpPreferenceConstants.ASSISTAI_MCP_PROGRESS_VIEW_JOBS, true );
        JobTools tools = new JobTools();
        Operation operation = start( tools, "blockingTool", "target=preference-on" );
        try
        {
            assertTrue( tools.started.await( 10, TimeUnit.SECONDS ) );
            assertTrue( findJob( "blockingTool: target=preference-on" ) != null );
            assertTrue( tools.currentJob.get() != null );
        }
        finally
        {
            tools.release.countDown();
        }
        assertEquals( "released", operation.getFuture().get( 10, TimeUnit.SECONDS ) );
    }

    private static Throwable rootCause( Throwable error )
    {
        Throwable cause = error;
        while ( cause.getCause() != null )
        {
            cause = cause.getCause();
        }
        return cause;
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

    /** Records what reaches the job's monitor. */
    private static final class RecordingMonitor extends NullProgressMonitor
    {
        final List<String> calls = new ArrayList<>();

        @Override
        public void beginTask( String name, int totalWork )
        {
            calls.add( "beginTask " + name + " " + totalWork );
        }

        @Override
        public void setTaskName( String name )
        {
            calls.add( "setTaskName " + name );
        }

        @Override
        public void subTask( String name )
        {
            calls.add( "subTask " + name );
        }

        @Override
        public void worked( int work )
        {
            calls.add( "worked " + work );
        }

        @Override
        public void internalWorked( double work )
        {
            calls.add( "internalWorked " + work );
        }

        @Override
        public void done()
        {
            calls.add( "done" );
        }
    }
}
