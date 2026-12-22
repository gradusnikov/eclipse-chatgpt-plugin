package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.eclipse.jdt.launching.JavaRuntime;
import org.eclipse.swt.widgets.Display;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunListResponse.TestRun;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.RunStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestCaseResult;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestSummary;

/** Runs the plug-in did not start, and results files written outside Eclipse. */
@Timeout( 120 )
public class TestRunHistoryServicePDETest
{
    private static final String PROJECT = "TestRunHistoryTestProject";
    private static final String MIXED = """
            package sample;

            import static org.junit.jupiter.api.Assertions.assertEquals;

            import org.junit.jupiter.api.Disabled;
            import org.junit.jupiter.api.Test;

            public class Mixed {
                @Test
                void passes() {
                }

                @Test
                void fails() {
                    assertEquals(1, 2);
                }

                @Test
                @Disabled("not today")
                void skipped() {
                }
            }
            """;
    private static final String BROKEN_SETUP = """
            package sample;

            import org.junit.jupiter.api.BeforeAll;
            import org.junit.jupiter.api.Test;

            public class BrokenSetup {
                @BeforeAll
                static void setUp() {
                    throw new IllegalStateException("no database");
                }

                @Test
                void neverRuns() {
                }
            }
            """;
    /** As Maven Surefire writes it. */
    private static final String REPORT = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="nightly" time="1.5" tests="4" errors="1" skipped="1" failures="1">
              <properties><property name="a" value="b"/></properties>
              <testcase name="passes" classname="sample.Mixed" time="0.25"/>
              <testcase name="fails" classname="sample.Mixed" time="0.5">
                <failure message="expected: 1 but was: 2" type="org.opentest4j.AssertionFailedError"><![CDATA[org.opentest4j.AssertionFailedError: expected: 1 but was: 2
            \tat org.junit.jupiter.api.AssertionUtils.fail(AssertionUtils.java:55)
            \tat sample.Mixed.fails(Mixed.java:15)
            ]]></failure>
                <system-out>some output</system-out>
              </testcase>
              <testcase name="breaks" classname="nowhere.Unknown" time="0">
                <error type="java.lang.IllegalStateException">java.lang.IllegalStateException: no database
            \tat nowhere.Unknown.breaks(Unknown.java:7)
            </error>
              </testcase>
              <testcase name="skipped" classname="sample.Mixed" time="0"><skipped message="not today"/></testcase>
            </testsuite>
            """;

    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private IProject                  project;
    private TestRunHistoryService     service;

    @TempDir
    Path                              temp;

    @BeforeEach
    public void createProject() throws Exception
    {
        project = ResourcesPlugin.getWorkspace().getRoot().getProject( PROJECT );
        project.create( monitor );
        project.open( monitor );
        IProjectDescription description = project.getDescription();
        description.setNatureIds( new String[] { JavaCore.NATURE_ID } );
        project.setDescription( description, monitor );
        IFolder source = project.getFolder( "src" );
        source.create( true, true, monitor );
        source.getFolder( "sample" ).create( true, true, monitor );
        JavaCore.create( project ).setRawClasspath( new IClasspathEntry[] {
            JavaCore.newSourceEntry( source.getFullPath() ),
            JavaCore.newContainerEntry( IPath.fromOSString( JavaRuntime.JRE_CONTAINER ) ),
            JavaCore.newContainerEntry( IPath.fromOSString( "org.eclipse.jdt.junit.JUNIT_CONTAINER/5" ) )
        }, project.getFullPath().append( "bin" ), monitor );
        write( "Mixed", MIXED );
        write( "BrokenSetup", BROKEN_SETUP );
        project.build( IncrementalProjectBuilder.FULL_BUILD, monitor );

        IEclipseContext context = EclipseContextFactory.create();
        context.set( ILog.class, Activator.getDefault().getLog() );
        context.set( UISynchronize.class, new UISynchronize()
        {
            @Override
            public void syncExec( Runnable runnable )
            {
                Display.getDefault().syncExec( runnable );
            }

            @Override
            public void asyncExec( Runnable runnable )
            {
                Display.getDefault().asyncExec( runnable );
            }

            @Override
            protected boolean isUIThread( Thread thread )
            {
                return Display.getDefault().getThread() == thread;
            }

            @Override
            protected void showBusyWhile( Runnable runnable )
            {
                runnable.run();
            }

            @Override
            protected boolean dispatchEvents()
            {
                return false;
            }
        } );
        service = ContextInjectionFactory.make( TestRunHistoryService.class, context );
    }

    @AfterEach
    public void deleteProject() throws Exception
    {
        project.delete( true, true, monitor );
    }

    private void write( String type, String content ) throws Exception
    {
        project.getFile( "src/sample/" + type + ".java" )
                .create( new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) ), true, monitor );
    }

    /** Launches as the user's "Run As" does, past the plug-in. */
    private TestRun runInEclipse( String type ) throws Exception
    {
        String name = "History " + type + " " + System.nanoTime();
        var copy = DebugPlugin.getDefault().getLaunchManager()
                .getLaunchConfigurationType( "org.eclipse.jdt.junit.launchconfig" ).newInstance( null, name );
        copy.setAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, PROJECT );
        copy.setAttribute( IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, "sample." + type );
        copy.setAttribute( "org.eclipse.jdt.junit.TEST_KIND", "org.eclipse.jdt.junit.loader.junit5" );
        ILaunch launch = copy.launch( ILaunchManager.RUN_MODE, monitor );
        for ( int i = 0; i < 600; i++ )
        {
            if ( launch.isTerminated() )
            {
                TestRun run = service.listTestRuns().runs().get( 0 );
                if ( run.status() != RunStatus.RUNNING )
                {
                    assertEquals( name, run.name() );
                    return run;
                }
            }
            Thread.sleep( 100 );
        }
        throw new AssertionError( "the run did not finish" );
    }

    private Path report( String content ) throws Exception
    {
        return Files.writeString( temp.resolve( "TEST-nightly.xml" ), content );
    }

    @Test
    public void aRunStartedInEclipseIsListedAndRead() throws Exception
    {
        TestRun run = runInEclipse( "Mixed" );

        assertEquals( PROJECT, run.projectName() );
        assertEquals( RunStatus.COMPLETED_WITH_FAILURES, run.status() );
        assertFalse( run.imported() );
        assertNotNull( run.startedAt() );
        assertEquals( new TestSummary( 3, 1, 1, 0, 1 ), run.summary() );
        assertEquals( 3, run.plannedTests() );

        TestRunResponse results = service.getResults( run.runId(), null, false );
        assertEquals( run.summary(), results.summary() );
        TestCaseResult failure = results.failedTests().get( 0 );
        assertEquals( "fails", failure.methodName() );
        assertEquals( "src/sample/Mixed.java", failure.source().filePath() );
        assertEquals( 15, failure.source().line() );
        assertTrue( results.summaryText().contains( run.name() ), results.summaryText() );

        assertEquals( results, service.getResults( null, null, false ), "without arguments, the newest run" );
    }

    @Test
    public void aClassThatFailsBeforeItsTestsIsReported() throws Exception
    {
        TestRun run = runInEclipse( "BrokenSetup" );

        assertEquals( RunStatus.COMPLETED_WITH_FAILURES, run.status(), run.toString() );
        TestRunResponse results = service.getResults( run.runId(), null, false );
        assertEquals( 1, results.failedTests().size(), results.toString() );
        TestCaseResult failure = results.failedTests().get( 0 );
        assertEquals( "sample.BrokenSetup", failure.className() );
        assertEquals( TestStatus.ERROR, failure.status() );
        assertTrue( failure.message().contains( "no database" ), failure.message() );
        assertEquals( 9, failure.source().line() );
    }

    @Test
    public void aResultsFileIsReadWithoutTouchingTheView() throws Exception
    {
        int before = service.listTestRuns().totalRuns();

        TestRunResponse results = service.getResults( null, report( REPORT ).toString(), false );

        assertEquals( RunStatus.COMPLETED_WITH_FAILURES, results.status(), results.toString() );
        assertEquals( new TestSummary( 4, 1, 1, 1, 1 ), results.summary() );
        assertEquals( 750, results.durationMillis() );
        TestCaseResult failure = results.failedTests().get( 0 );
        assertEquals( PROJECT, failure.source().projectName(), "found by its class, as the file names no project" );
        assertEquals( 15, failure.source().line() );
        assertTrue( failure.failureTrace().contains( "Mixed.java:15" ), failure.failureTrace() );
        TestCaseResult unknown = results.failedTests().get( 1 );
        assertEquals( TestStatus.ERROR, unknown.status() );
        assertNull( unknown.source() );
        assertTrue( unknown.message().contains( "no database" ), unknown.message() );
        assertEquals( List.of( "not today" ), results.skippedTests().stream().map( s -> s.reason().strip() ).toList() );
        assertEquals( before, service.listTestRuns().totalRuns() );
    }

    @Test
    public void aResultsFileCanBeShownInTheView() throws Exception
    {
        TestRunResponse results = service.getResults( null, report( REPORT ).toString(), true );

        assertEquals( List.of(), results.diagnostics() );
        TestRun shown = service.listTestRuns().runs().get( 0 );
        assertEquals( "nightly", shown.name() );
        assertTrue( shown.imported() );
        assertNull( shown.startedAt() );
        assertEquals( results.summary(), shown.summary() );
        assertEquals( results.failedTests(), service.getResults( shown.runId(), null, false ).failedTests() );
    }

    @Test
    public void whatCannotBeReadIsExplained() throws Exception
    {
        String missing = temp.resolve( "missing.xml" ).toString();
        assertProblem( DiagnosticCode.RESOURCE_NOT_FOUND, "run-1", null, false );
        assertProblem( DiagnosticCode.RESOURCE_NOT_FOUND, null, missing, false );
        assertProblem( DiagnosticCode.VALIDATION_ERROR, null, "relative.xml", false );
        assertProblem( DiagnosticCode.VALIDATION_ERROR, "run-1", missing, false );
        assertProblem( DiagnosticCode.VALIDATION_ERROR, null, null, true );
        for ( String content : List.of( "<project/>", "<testsuites/>", "not xml",
                "<!DOCTYPE testsuite SYSTEM 'x.dtd'><testsuite name='a'/>" ) )
        {
            assertProblem( DiagnosticCode.VALIDATION_ERROR, null, report( content ).toString(), false );
        }
    }

    private void assertProblem( DiagnosticCode code, String runId, String file, boolean show )
    {
        TestRunResponse response = service.getResults( runId, file, show );
        assertEquals( RunStatus.FAILED_TO_START, response.status(), response.toString() );
        assertEquals( code, response.diagnostics().get( 0 ).code(), response.toString() );
    }
}
