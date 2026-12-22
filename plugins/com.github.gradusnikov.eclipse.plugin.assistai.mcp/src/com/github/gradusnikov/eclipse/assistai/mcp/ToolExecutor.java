package com.github.gradusnikov.eclipse.assistai.mcp;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.jface.preference.IPreferenceStore;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;

import com.github.gradusnikov.eclipse.assistai.mcp.operations.Operation;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationContext;
import java.util.function.Predicate;

import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;

public class ToolExecutor
{
    /**
     * Tool bodies run here rather than on {@link java.util.concurrent.ForkJoinPool}'s
     * common pool, which they used to occupy: a long execution tool parks its worker
     * for as long as the underlying build, search or test run takes, and the common
     * pool is shared with the rest of the JVM.
     * <p>
     * The pool grows on demand on purpose. A bounded one would let a handful of slow
     * tools fill every slot and queue up the very calls needed to poll or cancel them.
     */
    private static final ExecutorService TOOL_EXECUTOR = Executors.newCachedThreadPool( new ToolThreadFactory() );

    /**
     * Family of the Eclipse jobs that run long execution tools, so they can be found
     * or joined through {@link Job#getJobManager()}.
     */
    public static final Object JOB_FAMILY = new Object();

    /** Longest operation label put in a job name; the Progress view shows one line. */
    static final int MAX_JOB_LABEL = 80;

    /**
     * Whether an operation runs as a {@link ToolJob}. Asked at every call, so the
     * preference applies to the next tool call; replaceable so tests can force it.
     */
    private static volatile BooleanSupplier progressViewJobs = ToolExecutor::progressViewJobsFromPreferences;

    Object functions;
    
    public ToolExecutor( Object functions )
    {
        this.functions = functions;
    }
    
    /**
     * Retrieves an array of {@link Method}s that are declared as a function_call
     * callback with the {@link Tool} annotation.
     * 
     * @return
     */
    public Method[] getFunctions()
    {
        return Arrays.stream( functions.getClass().getDeclaredMethods() )
                .filter( method -> Objects.nonNull( method.getAnnotation( com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool.class ) ) )
                .toArray( Method[]::new );
    }
    
    

    public CompletableFuture<Object> call( String name, Map<String, Object> args )
    {
        return call( name, args, null );
    }

    /**
     * Invokes a tool, optionally as an {@link Operation}.
     * <p>
     * When an operation is given it is bound to the worker thread for the duration of
     * the call, so the tool - or any service beneath it - can reach it through
     * {@link OperationContext} to publish progress, attach output or register a cancel
     * hook, without any of them having to take it as a parameter.
     * <p>
     * When the preference {@link McpPreferenceConstants#ASSISTAI_MCP_PROGRESS_VIEW_JOBS}
     * is on, an operation runs as an Eclipse {@link Job} rather than on the plain tool
     * pool: the Progress view lists only jobs, so a build or test run started over MCP
     * is otherwise invisible there, with no progress and no way to cancel it. A call
     * without an operation is short and always stays on the tool pool, which also keeps
     * the calls that poll or cancel operations reachable when every job worker is busy.
     */
    public CompletableFuture<Object> call( String name, Map<String, Object> args, Operation operation )
    {
        Method method = getFunctionCallbackByName( name ).orElseThrow( () -> new RuntimeException("Tool " + name + " not found!" ) );
        Map<String, Object> safeArgs = Optional.ofNullable( args ).orElseGet( Map::of );
        validateArguments( name, method, safeArgs );
        Object[] argValues = mapArguments( method, safeArgs );
        Supplier<Object> body = () -> invokeMethod( method, argValues );
        if ( operation != null && progressViewJobs.getAsBoolean() )
        {
            return runAsJob( name, operation, body );
        }
        Supplier<Object> task = operation == null ? body : () -> {
            // The worker has to be reachable for cancellation to interrupt it.
            operation.attachWorkerThread( Thread.currentThread() );
            try
            {
                return OperationContext.callWith( operation, body );
            }
            finally
            {
                operation.attachWorkerThread( null );
                // Do not leave a pending interrupt on a pooled thread.
                Thread.interrupted();
            }
        };
        CompletableFuture<Object> future = CompletableFuture.supplyAsync( task, TOOL_EXECUTOR );
        return future;
    }

    /**
     * The preference {@link McpPreferenceConstants#ASSISTAI_MCP_PROGRESS_VIEW_JOBS}, off
     * when there is no preference store to ask (outside a running plug-in).
     */
    private static boolean progressViewJobsFromPreferences()
    {
        try
        {
            Activator activator = Activator.getDefault();
            IPreferenceStore store = activator == null ? null : activator.getPreferenceStore();
            return store != null && store.getBoolean( McpPreferenceConstants.ASSISTAI_MCP_PROGRESS_VIEW_JOBS );
        }
        catch ( RuntimeException e )
        {
            return false;
        }
    }

    /**
     * Forces whether operations run as jobs, or restores the preference with
     * {@code null}. For tests.
     */
    static void setProgressViewJobs( BooleanSupplier supplier )
    {
        progressViewJobs = supplier != null ? supplier : ToolExecutor::progressViewJobsFromPreferences;
    }

    /**
     * Runs an operation's body in a {@link ToolJob}, completing the returned future
     * from the job exactly as {@link CompletableFuture#supplyAsync} would have.
     */
    private CompletableFuture<Object> runAsJob( String name, Operation operation, Supplier<Object> body )
    {
        CompletableFuture<Object> future = new CompletableFuture<>();
        ToolJob job = new ToolJob( jobName( name, operation.getLabel() ), operation, body, future );
        job.addJobChangeListener( new JobChangeAdapter()
        {
            @Override
            public void done( IJobChangeEvent event )
            {
                if ( !future.isDone() )
                {
                    // Cancelled before run() started, so nothing completed the future;
                    // without this the caller would wait forever.
                    if ( !operation.isCancelRequested() )
                    {
                        operation.cancel( "before it started" );
                    }
                    future.cancel( true );
                }
            }
        } );
        // cancelOperation has to end the job; JobManager runs canceling() only once,
        // and ToolJob.canceling() skips an operation already cancelled, so the two
        // cannot call each other in a loop.
        operation.addCancelHook( job::cancel );
        job.schedule();
        if ( operation.isCancelRequested() )
        {
            job.cancel();
        }
        return future;
    }

    /**
     * The job name the Progress view shows: the tool and what it is working on, on
     * one line.
     */
    static String jobName( String toolName, String label )
    {
        if ( label == null || label.isBlank() )
        {
            return toolName;
        }
        String oneLine = label.strip().replaceAll( "\\s+", " " );
        if ( oneLine.length() > MAX_JOB_LABEL )
        {
            oneLine = oneLine.substring( 0, MAX_JOB_LABEL - 1 ) + "\u2026";
        }
        return toolName + ": " + oneLine;
    }

    /**
     * Validates a tool call against its annotated Java method before any tool code
     * is scheduled. An empty string is a supplied value; a missing key or null value
     * is not.
     */
    public void validateArguments( String name, Map<String, Object> args )
    {
        Method method = getFunctionCallbackByName( name )
                .orElseThrow( () -> new RuntimeException( "Tool " + name + " not found!" ) );
        validateArguments( name, method, Optional.ofNullable( args ).orElseGet( Map::of ) );
    }

    private void validateArguments( String name, Method method, Map<String, Object> args )
    {
        Set<String> expected = new LinkedHashSet<>();
        Set<String> missing = new LinkedHashSet<>();

        for ( Parameter parameter : method.getParameters() )
        {
            String parameterName = toParamName( parameter );
            expected.add( parameterName );

            ToolParam annotation = parameter.getAnnotation( ToolParam.class );
            boolean required = annotation == null || annotation.required();
            if ( required && (!args.containsKey( parameterName ) || args.get( parameterName ) == null) )
            {
                missing.add( parameterName );
            }
        }

        Set<String> unexpected = new LinkedHashSet<>( args.keySet() );
        unexpected.removeAll( expected );

        if ( missing.isEmpty() && unexpected.isEmpty() )
        {
            return;
        }

        List<String> problems = new ArrayList<>();
        if ( !missing.isEmpty() )
        {
            problems.add( "missing required parameters " + missing );
        }
        if ( !unexpected.isEmpty() )
        {
            problems.add( "unknown parameters " + unexpected );
        }

        throw new IllegalArgumentException(
                "Invalid arguments for tool '" + name + "': " + String.join( "; ", problems )
                        + ". Expected parameters: " + expected );
    }

    private Object invokeMethod( Method method, Object[] args )
    {
        try
        {
            return method.invoke( functions, args );
        }
        catch ( IllegalAccessException | IllegalArgumentException | InvocationTargetException e )
        {
            throw new RuntimeException( e );
        }
        
    }
    
    public CompletableFuture<Object> call( String name, String[] args )
    {
        return call( name, toMap(args) );
    }
    
    /**
     * Creates an array of parameter values as declared by the callback {@link Method}
     * 
     * @param method
     * @param argMap
     * @return
     */
    public Object[] mapArguments( Method method, Map<String, Object> argMap )
    {
        return Arrays.stream( method.getParameters() )
                    .map( parameter -> toParameterType( parameter, argMap.get( toParamName( parameter ) ) ) )
                    .toArray();
    }

    /**
     * Converts a JSON argument to the Java type of the parameter it is bound to.
     * <p>
     * A parameter advertised as {@code integer} or {@code boolean} arrives as a JSON
     * number or boolean, while the tool methods take every argument as a {@code String}.
     * Handing the raw value to reflection fails with "argument type mismatch".
     */
    static Object toParameterType( Parameter parameter, Object value )
    {
        if ( value == null || parameter.getType() != String.class || value instanceof String )
        {
            return value;
        }
        if ( value instanceof Double || value instanceof Float || value instanceof java.math.BigDecimal )
        {
            // 120.0 is the same request as 120; an integer parameter would not parse "120.0".
            var decimal = new java.math.BigDecimal( value.toString() ).stripTrailingZeros();
            return decimal.scale() <= 0 ? decimal.toBigInteger().toString() : decimal.toPlainString();
        }
        return String.valueOf( value );
    }

    /**
     * Converts a String array of key-value pairs into a Map.
     * 
     * @param keyVal the String array of key-value pairs
     * @return the Map representation of the key-value pairs
     * @throws IllegalArgumentException if the input array is not a key-value array
     */
    public Map<String, Object> toMap( String[] keyVal )
    {
        if ( keyVal.length % 2 != 0 )
        {
            throw new IllegalArgumentException("Not a key-val array");
        }
        var map = new HashMap<String, Object>();
        for (int i = 0; i < keyVal.length; i += 2) 
        {
            map.put(keyVal[i], keyVal[i + 1]);
        }
        return map;
    }

    /**
     * Retrieves the function callback method with the specified name.
     *
     * @param name the name of the function
     * @return an Optional containing the function callback method, or an empty Optional if the function is not found
     */
    public Optional<Method> getFunctionCallbackByName( String name )
    {
        return Arrays.stream( getFunctions() )
                     .filter( method -> toFunctionName( method ).equals( name ) )
                     .findFirst();
    }
    /**
     * Converts a Parameter object to its corresponding parameter name.
     *
     * @param parameter the Parameter object
     * @return the parameter name, or the annotated name if present, or the default name if no annotation is found
     */
    public static String toParamName( Parameter parameter )
    {
        return Optional.ofNullable( parameter.getAnnotation( com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam.class ) )
                    .map( ToolParam::name )
                    .filter( Predicate.not( String::isBlank ) )
                    .orElse( parameter.getName() );
    }
    /**
     * The {@link Tool} annotation of a tool, which carries whether it may run long and
     * how long to wait for it inline before handing the caller an operation id.
     */
    public Optional<Tool> getToolAnnotation( String name )
    {
        return getFunctionCallbackByName( name )
                .map( method -> method.getAnnotation( com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool.class ) );
    }

    /**
     * Runs one long execution tool, visible in the Progress view.
     * <p>
     * Not a system job, so it shows without "Show system operations"; not a user job,
     * so no modal dialog. It takes no scheduling rule: the services beneath a tool take
     * their own (a build begins a rule on the workspace root), and a rule held for the
     * whole call would block unrelated work for as long as a test run lasts.
     */
    private static final class ToolJob extends Job
    {
        private final Operation operation;

        private final Supplier<Object> body;

        private final CompletableFuture<Object> future;

        ToolJob( String name, Operation operation, Supplier<Object> body, CompletableFuture<Object> future )
        {
            super( name );
            this.operation = operation;
            this.body = body;
            this.future = future;
            setUser( false );
            setSystem( false );
            setPriority( Job.LONG );
        }

        @Override
        public boolean belongsTo( Object family )
        {
            return family == JOB_FAMILY;
        }

        /** The Progress view's Cancel button: cancel the operation as cancelOperation would. */
        @Override
        protected void canceling()
        {
            if ( !operation.isCancelRequested() )
            {
                operation.cancel( "from the Eclipse Progress view" );
            }
        }

        @Override
        protected IStatus run( IProgressMonitor monitor )
        {
            operation.attachJobMonitor( monitor );
            // The worker has to be reachable for cancellation to interrupt it.
            operation.attachWorkerThread( Thread.currentThread() );
            try
            {
                Object value = OperationContext.callWith( operation, body );
                completeUnlessCancelled( () -> future.complete( value ) );
            }
            catch ( Throwable t )
            {
                // Wrapped as supplyAsync wraps it, so callers see the same exception.
                completeUnlessCancelled( () -> future.completeExceptionally( t instanceof CompletionException ? t : new CompletionException( t ) ) );
            }
            finally
            {
                operation.attachWorkerThread( null );
                operation.attachJobMonitor( null );
                // Do not leave a pending interrupt on a pooled job worker.
                Thread.interrupted();
                monitor.done();
            }
            // Never an ERROR status: a failed tool is reported in its result, and an
            // error status would also pop up a dialog in the IDE.
            return operation.isCancelRequested() || monitor.isCanceled() ? Status.CANCEL_STATUS : Status.OK_STATUS;
        }

        /**
         * A cancelled operation ends with a cancelled future. Operation.cancel()
         * interrupts the tool before it cancels the future, so a tool that returns on
         * the interrupt would otherwise often win the race and complete it normally.
         */
        private void completeUnlessCancelled( Runnable completion )
        {
            if ( operation.isCancelRequested() )
            {
                future.cancel( true );
            }
            else
            {
                completion.run();
            }
        }
    }

    /** Names the tool threads, so a stuck tool is identifiable in a thread dump. */
    private static final class ToolThreadFactory implements ThreadFactory
    {
        private final AtomicLong counter = new AtomicLong();

        @Override
        public Thread newThread( Runnable runnable )
        {
            Thread thread = new Thread( runnable, "assistai-mcp-tool-" + counter.incrementAndGet() );
            thread.setDaemon( true );
            return thread;
        }
    }

    /**
     * Retrieves the name of the function based on the provided Method object.
     *
     * @param method the Method object representing the function
     * @return the name of the function, or the annotated name if present, or the default name if no annotation is found
     */
    public static String toFunctionName( Method method )
    {
        return Optional.ofNullable( method.getAnnotation( com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool.class ) )
                .map( Tool::name )
                .filter( Predicate.not(String::isBlank))
                .orElse( method.getName() );
    }
    
}
