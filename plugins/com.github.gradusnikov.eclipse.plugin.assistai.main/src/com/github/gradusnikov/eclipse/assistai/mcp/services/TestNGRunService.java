package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.debug.core.model.IStreamMonitor;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;

import com.github.gradusnikov.eclipse.assistai.mcp.operations.Operation;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationContext;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.ProcessOutputSource;
import com.github.gradusnikov.eclipse.assistai.mcp.results.Diagnostic;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestNGLaunchConfigurationResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.RunStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TestNGLaunchService.Rejected;

import jakarta.inject.Inject;

/**
 * Runs TestNG tests through TestNG for Eclipse and reports them as {@code runJUnitTests}
 * reports JUnit runs: per-test status, abridged traces, source locations.
 * <p>
 * The launch is the IDE's own - the same configuration "Run As &gt; TestNG Test" builds,
 * with its dependency resolution - so the test JVM, its classpath and the TestNG result
 * view are exactly what a user gets. The results are read afterwards from the
 * {@code testng-results.xml} TestNG writes to the project's output directory (see
 * {@link TestNGResults}), because TestNG for Eclipse sends its live results only to its
 * own view. Runs sharing an output directory are therefore run one at a time.
 */
@Creatable
public class TestNGRunService
{
    private static final int MAX_RUN_MINUTES = 120;

    /** How long a finished JVM's report may take to appear: it is written before exit, so briefly. */
    private static final long REPORT_GRACE_MILLIS = 3000;

    private static final int STDERR_TAIL_CHARS = 2000;

    private static final Map<Path, ReentrantLock> OUTPUT_LOCKS = new ConcurrentHashMap<>();

    @Inject
    ILog logger;

    @Inject
    TestNGLaunchService launchService;

    @Inject
    CoverageService coverageService;

    /** Run with TestNG's own runner even when TestNG for Eclipse is installed; for tests. */
    boolean direct;

    /**
     * What is launched: a configuration and the project it runs in, with what the caller
     * asked for and any warning about it that does not stop the run.
     */
    record Launchable( ILaunchConfiguration configuration, IJavaProject javaProject, List<String> requestedClasses,
            List<Diagnostic> warnings )
    {
    }

    /** {@link #run(TestNGLaunchService.Request, boolean, boolean, int)} for one target, without options. */
    public TestRunResponse run( String projectName, String className, String methodName, String packageName,
            String suiteFile, String groups, String configurationName, String vmArgs, int timeoutSeconds )
    {
        return run( new TestNGLaunchService.Request( projectName, className, methodName, packageName, suiteFile, groups,
                null, List.of(), configurationName, vmArgs, null ), false, false, timeoutSeconds );
    }

    /**
     * Runs a TestNG target and waits for its results.
     * <p>
     * The target is given as {@code createTestNGLaunchConfiguration} takes it, and resolved
     * the same way, dependencies included. Without {@code configurationName} nothing is
     * saved: the configuration is built, launched once and dropped. With it, the
     * configuration is saved under that name first, as {@code createTestNGLaunchConfiguration}
     * saves it; and with no target at all, the saved TestNG configuration of that name is
     * run as it is.
     *
     * @param rerunFailed instead of a target, run again the tests that failed or were
     *            skipped in the project's last TestNG run - this tool's or the IDE's - as the
     *            IDE reruns them, from TestNG's {@code testng-failed.xml}
     * @param withCoverage run under EclEmma's coverage launcher and report the coverage
     * @param timeoutSeconds how long a direct call waits; run as an MCP operation, the
     *            framework hands the caller an operation id instead and the run is bounded
     *            only by a backstop
     */
    public TestRunResponse run( TestNGLaunchService.Request request, boolean rerunFailed, boolean withCoverage,
            int timeoutSeconds )
    {
        long started = System.currentTimeMillis();
        String projectName = request.projectName();
        List<String> requested = TestNGLaunchService.names( request.className() );
        try
        {
            if ( rerunFailed )
            {
                Optional<TestNGLaunchService.Request> rerun = rerunRequest( request );
                if ( rerun.isEmpty() )
                {
                    return nothingToRerun( request.projectName(), started );
                }
                request = rerun.get();
            }
            Launchable launchable = launchable( request );
            return execute( launchable, withCoverage, timeoutSeconds, started );
        }
        catch ( Rejected e )
        {
            return TestRunResponse.notStarted( projectName, requested, e.diagnostic, elapsed( started ) );
        }
        catch ( CoreException | IOException e )
        {
            logger.error( "Error preparing a TestNG run", e );
            return TestRunResponse.notStarted( projectName, requested, Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "The TestNG run could not be prepared: " + e.getMessage() ), elapsed( started ) );
        }
    }

    /**
     * The request for a rerun of the tests that did not pass in the project's last run, as
     * the IDE's "Rerun failed tests" makes it ({@code launchFailedSuiteConfiguration}): the
     * {@code testng-failed.xml} TestNG wrote for that run, launched as a suite, which keeps
     * the run's parameters, group filters and listeners and, for a data provider, only the
     * invocations that failed; with the VM arguments and environment of the run before,
     * unless {@code vmArgs} is given. When that file is missing or older than the report, or
     * the run had several suites - TestNG writes the file per suite, so it holds only the last
     * one's - the tests the report lists as not passed are run instead, with what they
     * depend on. Empty when every test passed.
     */
    private Optional<TestNGLaunchService.Request> rerunRequest( TestNGLaunchService.Request request )
            throws Rejected, CoreException, IOException
    {
        if ( notBlank( request.className() ) || notBlank( request.methodName() ) || notBlank( request.packageName() )
                || notBlank( request.suiteFile() ) || notBlank( request.groups() ) )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "rerunFailed takes the tests to run from the last run: give no className, methodName, "
                            + "packageName, suiteFile or groups with it." ) );
        }
        IJavaProject javaProject = TestNGLaunchService.resolveJavaProject( request.projectName() );
        String project = javaProject.getElementName();
        Path report = TestNGLaunchService.outputDirectory( javaProject ).resolve( TestNGResults.RESULTS_FILE );
        if ( !Files.exists( report ) )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_FOUND,
                    "There is no earlier TestNG run in '" + project + "' to rerun: " + report + " does not exist." ) );
        }
        List<String> notPassing = TestNGResults.read( report ).notPassing();
        if ( notPassing.isEmpty() )
        {
            return Optional.empty();
        }
        String vmArgs = request.vmArgs();
        Map<String, String> environment = null;
        ILaunchConfiguration previous = previousConfiguration( project );
        if ( previous != null )
        {
            if ( vmArgs == null )
            {
                vmArgs = previous.getAttribute( IJavaLaunchConfigurationConstants.ATTR_VM_ARGUMENTS, (String) null );
            }
            environment = previous.getAttribute( ILaunchManager.ATTR_ENVIRONMENT_VARIABLES, (Map<String, String>) null );
        }
        Path failedSuite = report.resolveSibling( TestNGLaunchService.FAILED_SUITE_FILE );
        if ( Files.isRegularFile( failedSuite ) && sameRun( failedSuite, report ) && suiteCount( report ) == 1 )
        {
            return Optional.of( new TestNGLaunchService.Request( project, null, null, null, failedSuite.toString(),
                    null, request.excludeGroups(), List.of(), request.configurationName(), vmArgs,
                    request.programArgs(), environment ) );
        }
        List<TestNGLaunchService.TestRef> tests = notPassing.stream().map( t -> {
            int dot = t.lastIndexOf( '.' );
            return new TestNGLaunchService.TestRef( t.substring( 0, dot ), t.substring( dot + 1 ) );
        } ).toList();
        return Optional.of( new TestNGLaunchService.Request( project, null, null, null, null, null,
                request.excludeGroups(), tests, request.configurationName(), vmArgs, request.programArgs(),
                environment ) );
    }

    /**
     * Whether TestNG wrote the two reports in the same run: its {@code FailedReporter} runs
     * just before its {@code XMLReporter}, while a run with no failures leaves an older
     * {@code testng-failed.xml} as it was.
     */
    private static boolean sameRun( Path failedSuite, Path report ) throws IOException
    {
        long gap = Files.getLastModifiedTime( report ).toMillis() - Files.getLastModifiedTime( failedSuite ).toMillis();
        return gap >= -TimeUnit.SECONDS.toMillis( 2 ) && gap <= TimeUnit.SECONDS.toMillis( 30 );
    }

    private static int suiteCount( Path report ) throws IOException
    {
        return (int) java.util.regex.Pattern.compile( "<suite\\s" ).matcher( Files.readString( report ) ).results().count();
    }

    /** The configuration of the project's last TestNG run, as this tool launched it. */
    private static final Map<String, ILaunchConfiguration> LAST_CONFIGURATIONS = new ConcurrentHashMap<>();

    /**
     * The configuration the project's last TestNG run was launched with - the IDE's or this
     * tool's, plug-in or direct - while the launch is still listed; else the last one this
     * tool launched, which the IDE drops from the list when the next launch starts.
     */
    private static ILaunchConfiguration previousConfiguration( String project )
    {
        ILaunch[] launches = DebugPlugin.getDefault().getLaunchManager().getLaunches();
        for ( int i = launches.length - 1; i >= 0; i-- )
        {
            ILaunchConfiguration configuration = launches[i].getLaunchConfiguration();
            if ( configuration != null && isTestNGRun( configuration, project ) )
            {
                return configuration;
            }
        }
        return LAST_CONFIGURATIONS.get( project );
    }

    private static boolean isTestNGRun( ILaunchConfiguration configuration, String project )
    {
        try
        {
            return project.equals( configuration.getAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, "" ) )
                    && ( TestNGLaunchService.TESTNG_LAUNCH_TYPE_ID.equals( configuration.getType().getIdentifier() )
                            || TestNGLaunchService.TESTNG_MAIN.equals( configuration
                                    .getAttribute( IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, "" ) ) );
        }
        catch ( CoreException e )
        {
            return false;
        }
    }

    private static TestRunResponse nothingToRerun( String projectName, long started )
    {
        return new TestRunResponse( RunStatus.COMPLETED, projectName, List.of(), TestRunResponse.TestSummary.EMPTY,
                List.of(), List.of(), null, List.of(),
                "Nothing to rerun: every test of the last TestNG run in '" + projectName + "' passed.",
                elapsed( started ) );
    }

    Launchable launchable( TestNGLaunchService.Request request ) throws Rejected, CoreException
    {
        boolean hasTarget = notBlank( request.className() ) || notBlank( request.methodName() )
                || notBlank( request.packageName() ) || notBlank( request.suiteFile() ) || notBlank( request.groups() )
                || !request.tests().isEmpty();
        if ( !hasTarget )
        {
            return savedConfiguration( request.projectName(), request.configurationName(), request.vmArgs() );
        }
        boolean throwaway = !notBlank( request.configurationName() );
        boolean viaTestNG = direct || !TestNGLaunchService.testNGForEclipseInstalled();
        TestNGLaunchService.Prepared prepared = viaTestNG ? launchService.prepareDirect( request )
                : launchService.prepare( request, throwaway );
        ILaunchConfiguration configuration = throwaway ? prepared.workingCopy() : prepared.workingCopy().doSave();
        TestNGLaunchConfigurationResponse target = prepared.response();
        List<Diagnostic> warnings = new ArrayList<>();
        if ( !target.unresolvedDependencies().isEmpty() )
        {
            warnings.add( Diagnostic.fatal( DiagnosticCode.TEST_TARGET_INCOMPLETE,
                    "Dependencies that name no test TestNG runs - none, or a disabled one or one that is not a test - "
                            + "on which TestNG stops the whole run without running a test: "
                            + String.join( "; ", target.unresolvedDependencies() ) + "." ) );
        }
        target.warnings().forEach( w -> warnings.add( Diagnostic.fatal( DiagnosticCode.TEST_TARGET_INCOMPLETE, w ) ) );
        return new Launchable( configuration, prepared.javaProject(), target.classes(), warnings );
    }

    /** No target: the saved TestNG configuration named, with {@code vmArgs} applied to an unsaved copy. */
    private Launchable savedConfiguration( String projectName, String configurationName, String vmArgs )
            throws Rejected, CoreException
    {
        if ( !notBlank( configurationName ) )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "Give a target - className (optionally with methodName), packageName, suiteFile or groups - "
                            + "or the configurationName of a saved TestNG configuration to run." ) );
        }
        ILaunchConfiguration configuration = TestNGLaunchService
                .findByName( DebugPlugin.getDefault().getLaunchManager(), configurationName.trim() );
        if ( configuration == null )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.LAUNCH_CONFIGURATION_NOT_FOUND,
                    "No launch configuration named '" + configurationName.trim()
                            + "'. Use listLaunchConfigurations(typeFilter='testng') to see the TestNG ones." ) );
        }
        if ( !TestNGLaunchService.TESTNG_LAUNCH_TYPE_ID.equals( configuration.getType().getIdentifier() ) )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "'" + configuration.getName() + "' is a " + configuration.getType().getName()
                            + " configuration, not a TestNG one. Run it with launchConfiguration." ) );
        }
        String configuredProject = configuration.getAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, "" );
        if ( notBlank( projectName ) && !projectName.trim().equals( configuredProject ) )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "'" + configuration.getName() + "' runs in project '" + configuredProject + "', not '"
                            + projectName.trim() + "'." ) );
        }
        IJavaProject javaProject = TestNGLaunchService.resolveJavaProject( configuredProject );
        if ( vmArgs != null )
        {
            ILaunchConfigurationWorkingCopy copy = configuration.getWorkingCopy();
            copy.setAttribute( IJavaLaunchConfigurationConstants.ATTR_VM_ARGUMENTS, vmArgs );
            configuration = copy;
        }
        List<String> classes = configuration.getAttribute( TestNGLaunchService.ATTR_CLASS_TEST_LIST, List.of() );
        return new Launchable( configuration, javaProject, classes, List.of() );
    }

    TestRunResponse execute( Launchable launchable, boolean withCoverage, int timeoutSeconds, long started )
    {
        IJavaProject javaProject = launchable.javaProject();
        String projectName = javaProject.getElementName();
        List<String> requested = launchable.requestedClasses();
        if ( TestNGLaunchService.defaultListenersDisabled( projectName ) )
        {
            return TestRunResponse.notStarted( projectName, requested, Diagnostic.fatal(
                    DiagnosticCode.TEST_RESULTS_NOT_REPORTED,
                    "TestNG's preferences for '" + projectName + "' disable the default listeners, which turns off "
                            + "the testng-results.xml report this tool reads. Re-enable them under Project > "
                            + "Properties > TestNG, or run the configuration with launchConfiguration and read its output." ),
                    elapsed( started ) );
        }

        Optional<Operation> operation = OperationContext.current();
        Path outputDirectory = TestNGLaunchService.outputDirectory( javaProject ).toAbsolutePath().normalize();
        Path report = outputDirectory.resolve( TestNGResults.RESULTS_FILE );
        long waitMillis = operation.isPresent() ? TimeUnit.MINUTES.toMillis( MAX_RUN_MINUTES )
                : TimeUnit.SECONDS.toMillis( Math.max( 1, timeoutSeconds ) );
        ReentrantLock lock = OUTPUT_LOCKS.computeIfAbsent( outputDirectory, k -> new ReentrantLock() );
        try
        {
            operation.ifPresent( op -> op.setProgress( "waiting for another TestNG run in " + projectName ) );
            if ( !lock.tryLock( waitMillis, TimeUnit.MILLISECONDS ) )
            {
                return TestRunResponse.aborted( RunStatus.TIMED_OUT, projectName, requested,
                        Diagnostic.retryable( DiagnosticCode.WORKSPACE_LOCKED,
                                "Another TestNG run writing to " + outputDirectory + " did not finish in time." ),
                        elapsed( started ) );
            }
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
            return TestRunResponse.aborted( RunStatus.CANCELLED, projectName, requested,
                    Diagnostic.fatal( DiagnosticCode.TEST_RESULTS_NOT_REPORTED, "Test run cancelled." ),
                    elapsed( started ) );
        }
        try
        {
            long reportBefore = lastModified( report );
            String coverageMode = coverageService.isCoverageAvailable() ? coverageService.getCoverageLaunchMode() : null;
            boolean coverage = withCoverage && coverageMode != null && supportsMode( launchable.configuration(), coverageMode );
            long launchStarted = System.currentTimeMillis();
            operation.ifPresent( op -> op.setProgress( "waiting for the workspace build" ) );
            // As "Run As" does, if the user's preference says to. Run as an operation the
            // wait has no bound but cancellation; called directly, the caller's timeout is it.
            if ( !UnitTestService.awaitBuildsBeforeLaunch( operation.isPresent() ? 0 : waitMillis ) )
            {
                return TestRunResponse.aborted( RunStatus.TIMED_OUT, projectName, requested,
                        Diagnostic.retryable( DiagnosticCode.OPERATION_TIMED_OUT,
                                UnitTestService.buildStillRunning( TimeUnit.MILLISECONDS.toSeconds( waitMillis ) ) ),
                        elapsed( started ) );
            }
            ILaunch launch = launch( launchable.configuration(), coverage ? coverageMode : ILaunchManager.RUN_MODE );
            LAST_CONFIGURATIONS.put( projectName, launchable.configuration() );
            StringBuffer stderr = new StringBuffer();
            captureStderr( launch, stderr );
            operation.ifPresent( op -> {
                ProcessOutputSource.attach( op, launch );
                op.setProgress( "TestNG run started: " + launchable.configuration().getName() );
            } );

            if ( !awaitTermination( launch, waitMillis ) )
            {
                terminate( launch );
                return TestRunResponse.aborted( RunStatus.TIMED_OUT, projectName, requested,
                        Diagnostic.retryable( DiagnosticCode.TEST_RESULTS_NOT_REPORTED,
                                "The TestNG run did not finish in " + TimeUnit.MILLISECONDS.toSeconds( waitMillis )
                                        + " seconds and was terminated. Pass a longer timeout." ),
                        elapsed( started ) );
            }
            if ( !awaitReport( report, reportBefore ) )
            {
                return TestRunResponse.notStarted( projectName, requested, Diagnostic.fatal(
                        DiagnosticCode.TEST_RESULTS_NOT_REPORTED,
                        "The TestNG run ended (exit code " + exitCode( launch ) + ") without writing " + report
                                + ", so it ran no tests or did not start them." + stderrTail( stderr ) ),
                        elapsed( started ) );
            }
            TestNGResults.Report results = TestNGResults.read( report );
            List<Diagnostic> diagnostics = new ArrayList<>( launchable.warnings() );
            TestRunResponse.CoverageResult coverageResult = null;
            if ( withCoverage && !coverage )
            {
                coverageResult = TestRunResponse.CoverageResult.unavailable();
                diagnostics.add( Diagnostic.fatal( DiagnosticCode.COVERAGE_UNAVAILABLE, coverageMode == null
                        ? "Coverage was requested but no coverage tooling (EclEmma/JaCoCo) is installed."
                        : "Coverage was requested but EclEmma has no coverage launcher for TestNG configurations." ) );
            }
            else if ( coverage )
            {
                String execFile = coverageService.waitForLatestCoverageFile( launchStarted, 10000 );
                coverageResult = TestRunResponse.CoverageResult.of( execFile,
                        coverageService.formatCoverageInfo( execFile, projectName ) );
            }
            return TestNGResults.toResponse( results, javaProject, projectName, requested, diagnostics,
                    coverageResult, elapsed( started ) );
        }
        catch ( LaunchRefused e )
        {
            return TestRunResponse.notStarted( projectName, requested,
                    Diagnostic.fatal( DiagnosticCode.LAUNCH_FAILED, e.getMessage() ), elapsed( started ) );
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
            return TestRunResponse.aborted( RunStatus.CANCELLED, projectName, requested,
                    Diagnostic.fatal( DiagnosticCode.TEST_RESULTS_NOT_REPORTED, "Test run cancelled." ),
                    elapsed( started ) );
        }
        catch ( IOException e )
        {
            return TestRunResponse.notStarted( projectName, requested, Diagnostic.fatal(
                    DiagnosticCode.TEST_RESULTS_NOT_REPORTED, "The TestNG report could not be read: " + e.getMessage() ),
                    elapsed( started ) );
        }
        finally
        {
            lock.unlock();
        }
    }

    /** The launch refused before any JVM started; the launcher's own message says why. */
    private static final class LaunchRefused extends Exception
    {
        private static final long serialVersionUID = 1L;

        LaunchRefused( String message )
        {
            super( message, null, false, false );
        }
    }

    /** Whether a launcher - EclEmma's for TestNG, for coverage - can run the configuration in the mode. */
    private boolean supportsMode( ILaunchConfiguration configuration, String mode )
    {
        try
        {
            return configuration.supportsMode( mode );
        }
        catch ( CoreException e )
        {
            logger.warn( "Could not tell whether the TestNG configuration supports " + mode + ": " + e.getMessage() );
            return false;
        }
    }

    /**
     * Launches on the calling thread, never the UI thread, as the IDE's {@code DebugUITools.launch}
     * launches from a background job, and builds first when the IDE would. Off the UI thread
     * TestNG for Eclipse finds no workbench window to open dialogs in - its "Select parameter
     * definition file", asked when tests take {@code @Parameters} and the project has several
     * suite files - so it goes on without one, as it does in the IDE, instead of waiting for
     * someone to answer it.
     */
    private ILaunch launch( ILaunchConfiguration configuration, String mode ) throws LaunchRefused
    {
        ILaunch[] launch = new ILaunch[1];
        CoreException[] error = new CoreException[1];
        boolean build = UnitTestService.buildBeforeLaunch();
        try
        {
            launch[0] = UnitTestService.launchWithoutStatusHandlerPrompts(
                    () -> configuration.launch( mode, new NullProgressMonitor(), build ) );
        }
        catch ( CoreException e )
        {
            logger.error( "Error launching TestNG tests", e );
            error[0] = e;
        }
        if ( launch[0] == null )
        {
            throw new LaunchRefused( "Could not launch '" + configuration.getName() + "': "
                    + ( error[0] != null ? error[0].getMessage() : "the launch did not start and reported no error" ) );
        }
        return launch[0];
    }

    private static void captureStderr( ILaunch launch, StringBuffer stderr )
    {
        for ( IProcess process : launch.getProcesses() )
        {
            if ( process.getStreamsProxy() == null )
            {
                continue;
            }
            IStreamMonitor monitor = process.getStreamsProxy().getErrorStreamMonitor();
            String existing = monitor.getContents();
            if ( existing != null )
            {
                stderr.append( existing );
            }
            monitor.addListener( ( text, m ) -> stderr.append( text ) );
        }
    }

    private static boolean awaitTermination( ILaunch launch, long boundMillis ) throws InterruptedException
    {
        long deadline = System.currentTimeMillis() + boundMillis;
        while ( !launch.isTerminated() )
        {
            if ( System.currentTimeMillis() >= deadline )
            {
                return false;
            }
            Thread.sleep( 200 );
        }
        return true;
    }

    /** Whether a report newer than the one there before the launch has been written. */
    private static boolean awaitReport( Path report, long before ) throws InterruptedException
    {
        long deadline = System.currentTimeMillis() + REPORT_GRACE_MILLIS;
        do
        {
            long now = lastModified( report );
            if ( now != Long.MIN_VALUE && now != before )
            {
                return true;
            }
            Thread.sleep( 100 );
        }
        while ( System.currentTimeMillis() < deadline );
        return false;
    }

    private static long lastModified( Path file )
    {
        try
        {
            return Files.exists( file ) ? Files.getLastModifiedTime( file ).toMillis() : Long.MIN_VALUE;
        }
        catch ( IOException e )
        {
            return Long.MIN_VALUE;
        }
    }

    private void terminate( ILaunch launch )
    {
        try
        {
            launch.terminate();
        }
        catch ( DebugException e )
        {
            logger.warn( "Could not terminate a timed-out TestNG run", e );
        }
    }

    private static String exitCode( ILaunch launch )
    {
        for ( IProcess process : launch.getProcesses() )
        {
            try
            {
                return String.valueOf( process.getExitValue() );
            }
            catch ( DebugException e )
            {
                return "unknown";
            }
        }
        return "unknown";
    }

    private static String stderrTail( StringBuffer stderr )
    {
        String text = stderr.toString().strip();
        if ( text.isEmpty() )
        {
            return "";
        }
        return " Standard error ends with:\n" + ( text.length() <= STDERR_TAIL_CHARS ? text
                : "..." + text.substring( text.length() - STDERR_TAIL_CHARS ) );
    }

    private static long elapsed( long started )
    {
        return System.currentTimeMillis() - started;
    }

    private static boolean notBlank( String s )
    {
        return s != null && !s.isBlank();
    }
}
