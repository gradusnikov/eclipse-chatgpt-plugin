package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.DoubleAdder;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.TypeNameMatch;
import org.eclipse.jdt.core.search.TypeNameMatchRequestor;
import org.eclipse.jdt.internal.junit.JUnitCorePlugin;
import org.eclipse.jdt.internal.junit.model.TestRunHandler;
import org.eclipse.jdt.internal.junit.model.TestRunSession;
import org.eclipse.jdt.junit.JUnitCore;
import org.eclipse.jdt.junit.model.ITestCaseElement;
import org.eclipse.jdt.junit.model.ITestElement;
import org.eclipse.jdt.junit.model.ITestElement.FailureTrace;
import org.eclipse.jdt.junit.model.ITestElement.ProgressState;
import org.eclipse.jdt.junit.model.ITestElement.Result;
import org.eclipse.jdt.junit.model.ITestElementContainer;
import org.eclipse.jdt.junit.model.ITestSuiteElement;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.xml.sax.SAXException;

import com.github.gradusnikov.eclipse.assistai.mcp.results.Diagnostic;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunListResponse.TestRun;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.RunStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestSummary;
import com.github.gradusnikov.eclipse.assistai.mcp.services.UnitTestService.TestResult;
import com.github.gradusnikov.eclipse.assistai.mcp.services.UnitTestService.TestRunResult;
import com.github.gradusnikov.eclipse.assistai.tools.StackTraces;

import jakarta.inject.Inject;

/**
 * Reads test results Eclipse did not produce for this caller: the runs in the JUnit view's
 * history, whoever started them, and JUnit XML files written by a run outside Eclipse.
 * <p>
 * JDT has public API to import a file and to listen to runs, but none to list the runs it
 * already has, or to read a file without putting it in the view, where it would push out the
 * oldest of the few runs the view keeps. For those two this uses JDT's own model.
 */
@Creatable
public class TestRunHistoryService
{
    private static final String JUNIT_VIEW = "org.eclipse.jdt.junit.ResultView";

    @Inject
    private ILog          logger;

    @Inject
    private UISynchronize sync;

    /** The runs in the JUnit view's history, newest first. */
    public TestRunListResponse listTestRuns()
    {
        return TestRunListResponse.of( sessions().stream().map( this::describe ).toList() );
    }

    /**
     * The results of one run.
     *
     * @param runId a run from {@link #listTestRuns()}
     * @param file the absolute path of a JUnit XML file, instead of a run. With neither, the newest run is read
     * @param showInView whether to also show the file in the JUnit view
     */
    public TestRunResponse getResults( String runId, String file, boolean showInView )
    {
        boolean hasRun = runId != null && !runId.isBlank();
        boolean hasFile = file != null && !file.isBlank();
        if ( hasRun && hasFile )
        {
            return nothing( DiagnosticCode.VALIDATION_ERROR, "Give runId or file, not both." );
        }
        if ( showInView && !hasFile )
        {
            return nothing( DiagnosticCode.VALIDATION_ERROR, "showInJUnitView needs a file: a run from the history is in the view already." );
        }
        if ( hasFile )
        {
            return readFile( new File( file.strip() ), showInView );
        }
        TestRunSession session = sessions().stream()
                .filter( s -> !hasRun || runId.strip().equals( runId( s ) ) )
                .findFirst().orElse( null );
        if ( session == null )
        {
            return nothing( DiagnosticCode.RESOURCE_NOT_FOUND, hasRun
                    ? "The JUnit view has no test run '" + runId + "'. It keeps only the newest runs; use listTestRuns to see them."
                    : "The JUnit view has no test runs." );
        }
        return results( session );
    }

    private TestRunResponse readFile( File file, boolean showInView )
    {
        if ( !file.isAbsolute() )
        {
            return nothing( DiagnosticCode.VALIDATION_ERROR, "file must be an absolute path: " + file );
        }
        if ( !file.isFile() )
        {
            return nothing( DiagnosticCode.RESOURCE_NOT_FOUND, "There is no file " + file );
        }
        TestRunSession session;
        try
        {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setFeature( "http://apache.org/xml/features/disallow-doctype-decl", true );
            TestRunHandler handler = new TestRunHandler();
            factory.newSAXParser().parse( file, handler );
            session = handler.getTestRunSession();
        }
        catch ( SAXException | IOException | ParserConfigurationException | RuntimeException e )
        {
            // JDT's reader answers XML it does not expect with whatever its own code runs into.
            return nothing( DiagnosticCode.VALIDATION_ERROR, file + " is not a JUnit results file Eclipse can read: " + e.getMessage() );
        }
        if ( session == null )
        {
            return nothing( DiagnosticCode.VALIDATION_ERROR, file + " holds no test suite." );
        }
        TestRunResponse response = results( session );
        if ( showInView )
        {
            try
            {
                sync.syncExec( this::openView );
                JUnitCore.importTestRunSession( file );
            }
            catch ( CoreException e )
            {
                logger.error( "Could not show " + file + " in the JUnit view", e );
                return new TestRunResponse( response.status(), response.projectName(), response.requestedClasses(),
                        response.summary(), response.failedTests(), response.skippedTests(), response.coverage(),
                        List.of( Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR, "Not shown in the JUnit view: " + e.getMessage() ) ),
                        response.summaryText(), response.durationMillis() );
            }
        }
        return response;
    }

    /** Opens the view without taking the focus from what the user is doing. */
    private void openView()
    {
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if ( window == null && PlatformUI.getWorkbench().getWorkbenchWindowCount() > 0 )
        {
            window = PlatformUI.getWorkbench().getWorkbenchWindows()[0];
        }
        if ( window == null || window.getActivePage() == null )
        {
            return;
        }
        try
        {
            window.getActivePage().showView( JUNIT_VIEW, null, IWorkbenchPage.VIEW_VISIBLE );
        }
        catch ( PartInitException e )
        {
            logger.error( "Could not open the JUnit view", e );
        }
    }

    private static TestRunResponse nothing( DiagnosticCode code, String message )
    {
        return TestRunResponse.notStarted( null, List.of(), Diagnostic.fatal( code, message ), 0 );
    }

    private static List<TestRunSession> sessions()
    {
        return JUnitCorePlugin.getModel().getTestRunSessions();
    }

    private TestRun describe( TestRunSession session )
    {
        TestSummary summary = summarize( session );
        IJavaProject project = session.getLaunchedProject();
        long started = session.getStartTime();
        return new TestRun( runId( session ), session.getTestRunName(), project == null ? null : project.getElementName(),
                status( session, summary ), started < 0, started > 0 ? Instant.ofEpochMilli( started ).toString() : null,
                summary, session.getTotalCount() );
    }

    /** The start time, which JDT itself tells runs apart by: negative for an imported one, 0 before the start. */
    private static String runId( TestRunSession session )
    {
        long started = session.getStartTime();
        return started == 0 ? null : ( started < 0 ? "imported-" : "run-" ) + Math.abs( started );
    }

    private static RunStatus status( TestRunSession session, TestSummary summary )
    {
        if ( session.isRunning() || session.isStarting() )
        {
            return RunStatus.RUNNING;
        }
        if ( session.getStartTime() == 0 )
        {
            return RunStatus.FAILED_TO_START;
        }
        return session.isStopped() ? RunStatus.CANCELLED : TestRunResponse.terminalStatus( summary );
    }

    /** The counts alone, without looking up where the failures are. */
    private static TestSummary summarize( TestRunSession session )
    {
        TestRunResult counted = new TestRunResult( session.getTestRunName() );
        visit( session, new Visitor()
        {
            @Override
            public void test( ITestCaseElement test )
            {
                counted.addTestResult( new TestResult( null, null, UnitTestService.toTestStatus( test.getTestResult( true ) ),
                        null, null, false, null, 0 ) );
            }

            @Override
            public void failedSuite( ITestSuiteElement suite )
            {
                counted.addTestResult( new TestResult( null, null, TestStatus.ERROR, null, null, false, null, 0 ) );
            }
        } );
        return counted.summary();
    }

    private TestRunResponse results( TestRunSession session )
    {
        IJavaProject launched = session.getLaunchedProject();
        Map<String, IJavaProject> projects = new HashMap<>();
        TestRunResult collected = new TestRunResult( session.getTestRunName() );
        // Added up, as a results file gives the run itself no time.
        DoubleAdder seconds = new DoubleAdder();
        visit( session, new Visitor()
        {
            @Override
            public void test( ITestCaseElement test )
            {
                if ( !Double.isNaN( test.getElapsedTimeInSeconds() ) )
                {
                    seconds.add( test.getElapsedTimeInSeconds() );
                }
                Result result = test.getTestResult( true );
                // Only a failure is worth a search.
                IJavaProject project = result == Result.FAILURE || result == Result.ERROR ? project( test.getTestClassName() ) : launched;
                collected.addTestResult( UnitTestService.collectTestResult( project, test ) );
            }

            @Override
            public void failedSuite( ITestSuiteElement suite )
            {
                String className = suite.getSuiteTypeName();
                IJavaProject project = project( className );
                String trace = suite.getFailureTrace().getTrace();
                StackTraces.Abridged abridged = UnitTestService.abridgeTrace( project, trace );
                collected.addTestResult( new TestResult( className, null, TestStatus.ERROR, abridged.message(), abridged.frames(),
                        abridged.truncated(), UnitTestService.resolveSourceLocation( project, className, trace ), 0 ) );
            }

            private IJavaProject project( String className )
            {
                return launched != null ? launched : projects.computeIfAbsent( className, TestRunHistoryService.this::findProject );
            }
        } );
        TestRunResponse response = collected.snapshot( status( session, collected.summary() ),
                launched == null ? null : launched.getElementName(), List.of(), null, List.of(),
                Math.round( seconds.sum() * 1000 ) );
        return new TestRunResponse( response.status(), response.projectName(), response.requestedClasses(), response.summary(),
                response.failedTests(), response.skippedTests(), response.coverage(), response.diagnostics(),
                "'" + session.getTestRunName() + "': " + response.summaryText(), response.durationMillis() );
    }

    private interface Visitor
    {
        void test( ITestCaseElement test );

        /** A class that failed outside its tests, as in {@code @BeforeAll}: its tests did not run, and none of them says why. */
        void failedSuite( ITestSuiteElement suite );
    }

    /** Visits what finished; a test that is still running or never ran has no result. */
    private static void visit( ITestElementContainer container, Visitor visitor )
    {
        for ( ITestElement element : container.getChildren() )
        {
            if ( element instanceof ITestCaseElement test )
            {
                if ( test.getProgressState() == ProgressState.COMPLETED || test.getTestResult( true ) == Result.IGNORED )
                {
                    visitor.test( test );
                }
            }
            else if ( element instanceof ITestElementContainer nested )
            {
                Result own = element.getTestResult( false );
                FailureTrace trace = element.getFailureTrace();
                if ( element instanceof ITestSuiteElement suite && trace != null && trace.getTrace() != null
                        && ( own == Result.ERROR || own == Result.FAILURE ) )
                {
                    visitor.failedSuite( suite );
                }
                visit( nested, visitor );
            }
        }
    }

    /** The project whose source declares the class, as a results file names no project; null if none does. */
    private IJavaProject findProject( String className )
    {
        String topLevel = className.contains( "$" ) ? className.substring( 0, className.indexOf( '$' ) ) : className;
        int dot = topLevel.lastIndexOf( '.' );
        int exact = SearchPattern.R_EXACT_MATCH | SearchPattern.R_CASE_SENSITIVE;
        AtomicReference<IJavaProject> found = new AtomicReference<>();
        try
        {
            IJavaElement[] projects = JavaCore.create( ResourcesPlugin.getWorkspace().getRoot() ).getJavaProjects();
            new SearchEngine().searchAllTypeNames( dot < 0 ? new char[0] : topLevel.substring( 0, dot ).toCharArray(), exact,
                    topLevel.substring( dot + 1 ).toCharArray(), exact, IJavaSearchConstants.TYPE,
                    SearchEngine.createJavaSearchScope( projects, IJavaSearchScope.SOURCES ),
                    new TypeNameMatchRequestor()
                    {
                        @Override
                        public void acceptTypeNameMatch( TypeNameMatch match )
                        {
                            found.compareAndSet( null, match.getType().getJavaProject() );
                        }
                    }, IJavaSearchConstants.WAIT_UNTIL_READY_TO_SEARCH, new NullProgressMonitor() );
        }
        catch ( CoreException e )
        {
            logger.warn( "Could not look up the project of " + className, e );
        }
        return found.get();
    }
}
