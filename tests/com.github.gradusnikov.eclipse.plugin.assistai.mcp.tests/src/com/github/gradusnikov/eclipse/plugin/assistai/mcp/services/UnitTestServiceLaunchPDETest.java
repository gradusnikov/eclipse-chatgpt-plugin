package com.github.gradusnikov.eclipse.plugin.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.IPreferencesService;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchListener;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.eclipse.jdt.launching.JavaRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.RunStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.services.UnitTestService;

/**
 * Launching plain JUnit tests through {@link UnitTestService}, against a real Java
 * project with JUnit 5 on its classpath.
 * <p>
 * The single-method launch is the case behind issue 158: the launch configuration
 * carried the method under a key JDT does not read, so JDT ran the whole class. A
 * two-method class makes the difference countable.
 */
public class UnitTestServiceLaunchPDETest
{
    private static final String PROJECT = "UnitTestLaunchTestProject";
    private static final NullProgressMonitor monitor = new NullProgressMonitor();

    private IProject project;
    private IJavaProject javaProject;
    private UnitTestService service;

    @BeforeEach
    public void beforeEach() throws Exception
    {
        project = ResourcesPlugin.getWorkspace().getRoot().getProject( PROJECT );
        deleteFixtureProject();
        IProjectDescription description = project.getWorkspace().newProjectDescription( PROJECT );
        description.setNatureIds( new String[] { JavaCore.NATURE_ID } );
        project.create( description, monitor );
        project.open( monitor );

        IFolder source = project.getFolder( "src" );
        source.create( IResource.NONE, true, monitor );
        IFolder sample = source.getFolder( "sample" );
        sample.create( IResource.NONE, true, monitor );

        javaProject = JavaCore.create( project );
        javaProject.setRawClasspath( new IClasspathEntry[] {
            JavaCore.newSourceEntry( source.getFullPath() ),
            JavaCore.newContainerEntry( IPath.fromOSString( JavaRuntime.JRE_CONTAINER ) ),
            JavaCore.newContainerEntry( IPath.fromOSString( "org.eclipse.jdt.junit.JUNIT_CONTAINER/5" ) )
        }, project.getFullPath().append( "bin" ), monitor );

        write( sample.getFile( "TwoTests.java" ), """
                package sample;

                import org.junit.jupiter.api.Test;

                public class TwoTests {
                    @Test
                    public void first() {
                    }

                    @Test
                    public void second() {
                    }
                }
                """ );
        write( sample.getFile( "Overloads.java" ), """
                package sample;

                import java.util.List;

                public class Overloads {
                    void plain() {}
                    void typed(String s, int[] n) {}
                    void generic(List<String> l) {}
                }
                """ );
        project.refreshLocal( IResource.DEPTH_INFINITE, monitor );
        project.build( IncrementalProjectBuilder.FULL_BUILD, monitor );

        IEclipseContext context = EclipseContextFactory.create();
        context.set( ILog.class, Activator.getDefault().getLog() );
        context.set( UISynchronize.class, new UISynchronize()
        {
            @Override
            public void syncExec( Runnable runnable )
            {
                runnable.run();
            }

            @Override
            public void asyncExec( Runnable runnable )
            {
                runnable.run();
            }

            @Override
            protected boolean isUIThread( Thread thread )
            {
                return false;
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
        service = ContextInjectionFactory.make( UnitTestService.class, context );
    }

    @AfterEach
    public void afterEach() throws Exception
    {
        deleteFixtureProject();
    }

    /**
     * A launch started by the service can still hold the fixture project when the test
     * ends; Windows refuses to delete a directory whose JVM still has files open there.
     * Launches of the fixture project are terminated first, then the delete is retried
     * briefly so a launch that is still shutting down cannot fail the teardown.
     */
    private void deleteFixtureProject() throws Exception
    {
        for ( ILaunch launch : DebugPlugin.getDefault().getLaunchManager().getLaunches() )
        {
            if ( launch.isTerminated() )
            {
                continue;
            }
            ILaunchConfiguration configuration = launch.getLaunchConfiguration();
            if ( configuration == null || !PROJECT.equals(
                    configuration.getAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, "" ) ) )
            {
                continue;
            }
            launch.terminate();
            for ( int wait = 0; wait < 40 && !launch.isTerminated(); wait++ )
            {
                Thread.sleep( 50 );
            }
        }
        if ( project == null )
        {
            return;
        }
        CoreException lastFailure = null;
        for ( int attempt = 1; attempt <= 20 && project.exists(); attempt++ )
        {
            try
            {
                project.delete( true, true, monitor );
            }
            catch ( CoreException e )
            {
                lastFailure = e;
            }
            if ( project.exists() && attempt < 20 )
            {
                Thread.sleep( 250 );
            }
        }
        if ( project.exists() && lastFailure != null )
        {
            throw lastFailure;
        }
    }

    private void write( IFile file, String content ) throws Exception
    {
        file.create( new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) ), true, monitor );
    }

    @Test
    public void theTestNameIsSpelledTheWayJdtSpellsIt() throws Exception
    {
        IType overloads = javaProject.findType( "sample.Overloads" );

        assertEquals( "plain()", service.qualifiedTestName( overloads, "plain" ) );
        assertEquals( "typed(java.lang.String,int[])", service.qualifiedTestName( overloads, "typed" ) );
        assertEquals( "generic(java.util.List)", service.qualifiedTestName( overloads, "generic" ),
            "type arguments are erased, as in JDT's own launch shortcut" );
        assertEquals( "typed(java.lang.String,int[])", service.qualifiedTestName( overloads, "typed(java.lang.String,int[])" ),
            "a name the caller already spelled out is kept" );
        assertEquals( "missing", service.qualifiedTestName( overloads, "missing" ),
            "an unknown method is passed through for JDT to complain about" );
    }

    @Test
    public void aSingleMethodLaunchNamesTheMethodTheWayJdtReadsIt() throws Exception
    {
        TestRunResponse single = service.runTestMethod( PROJECT, "sample.TwoTests", "first", 120 );

        // The launch configuration the service saved is what JDT reads. Its single-method
        // key has to be JDT's own, TESTNAME - not the TEST_METHOD that was written before,
        // which JDT ignored while it ran the whole class.
        ILaunchConfiguration configuration = savedLaunchConfiguration( PROJECT + " - sample.TwoTests.first" );
        assertNotNull( configuration, "the service saves its launch configuration under a deterministic name" );
        assertEquals( "first()", configuration.getAttribute( "org.eclipse.jdt.junit.TESTNAME", "" ) );
        assertEquals( "", configuration.getAttribute( "org.eclipse.jdt.junit.TEST_METHOD", "" ),
            "the key JDT never read is not written any more" );

        // Whether the launched JVM can report back depends on the harness. Where it can,
        // the run must have executed one test, not two.
        assumeTrue( single.status() == RunStatus.COMPLETED,
            "Skipping the live count: the JUnit launch could not start here (" + single.summaryText() + ")" );
        assertEquals( 1, single.summary().total(), single.summaryText() );
        TestRunResponse whole = service.runClassTests( PROJECT, "sample.TwoTests", 120 );
        assertEquals( 2, whole.summary().total(), whole.summaryText() );
    }

    /**
     * The arguments have to reach the test JVM, and only for that run: the configuration
     * the service saves is reused by the next run of the same target, so arguments left in
     * it would silently apply there too.
     * <p>
     * Asserted on the JVM's command line, which is there whether or not the launched JVM
     * can report its results back in this harness.
     */
    @Test
    public void vmArgsReachTheTestJvmForOneRunOnly() throws Exception
    {
        String with = commandLineOf( () -> service.runTestMethod( PROJECT, "sample.TwoTests", "first", 120, false,
                null, null, "-Dassistai.extra=yes" ) );
        assertTrue( with.contains( "-Dassistai.extra=yes" ), with );

        ILaunchConfiguration saved = savedLaunchConfiguration( PROJECT + " - sample.TwoTests.first" );
        assertNotNull( saved, "the service still saves its own launch configuration" );
        assertEquals( "", saved.getAttribute( IJavaLaunchConfigurationConstants.ATTR_VM_ARGUMENTS, "" ),
            "arguments given for one run must not be saved" );

        String without = commandLineOf( () -> service.runTestMethod( PROJECT, "sample.TwoTests", "first", 120 ) );
        assertFalse( without.contains( "assistai.extra" ), "the next run must not inherit them: " + without );
    }

    @Test
    public void vmArgsAreAddedToTheNamedLaunchersOwnWhichStaysUnchanged() throws Exception
    {
        String launcher = "VmArgsLauncher";
        ILaunchConfigurationWorkingCopy copy = DebugPlugin.getDefault().getLaunchManager()
                .getLaunchConfigurationType( "org.eclipse.jdt.junit.launchconfig" ).newInstance( null, launcher );
        copy.setAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, PROJECT );
        copy.setAttribute( IJavaLaunchConfigurationConstants.ATTR_VM_ARGUMENTS, "-Dassistai.launcher=yes" );
        ILaunchConfiguration base = copy.doSave();
        try
        {
            var before = base.getAttributes();

            String commandLine = commandLineOf( () -> service.runClassTests( PROJECT, "sample.TwoTests", 120, false,
                    launcher, null, "-Dassistai.extra=yes" ) );

            int own = commandLine.indexOf( "-Dassistai.launcher=yes" );
            int extra = commandLine.indexOf( "-Dassistai.extra=yes" );
            assertTrue( own >= 0 && extra > own, "the launcher's arguments first, then the added ones: " + commandLine );
            assertEquals( before, savedLaunchConfiguration( launcher ).getAttributes(),
                "the named launcher is a template and must not change" );
        }
        finally
        {
            base.delete();
        }
    }

    /** Runs a launch and returns the command line of the JVM it started. */
    private static String commandLineOf( Runnable run )
    {
        List<ILaunch> launches = new CopyOnWriteArrayList<>();
        ILaunchListener listener = new ILaunchListener()
        {
            @Override
            public void launchAdded( ILaunch launch )
            {
                launches.add( launch );
            }

            @Override
            public void launchChanged( ILaunch launch )
            {
            }

            @Override
            public void launchRemoved( ILaunch launch )
            {
            }
        };
        ILaunchManager manager = DebugPlugin.getDefault().getLaunchManager();
        manager.addLaunchListener( listener );
        try
        {
            run.run();
        }
        finally
        {
            manager.removeLaunchListener( listener );
        }
        assertEquals( 1, launches.size(), "exactly one launch" );
        assertEquals( 1, launches.get( 0 ).getProcesses().length, "the launch must have started a JVM" );
        return launches.get( 0 ).getProcesses()[0].getAttribute( IProcess.ATTR_CMDLINE );
    }

    /**
     * The failure from the bug report: a JUnit 5 test on a project that does NOT have
     * JUnit 5 on its build path. The JUnit launcher's preLaunchCheck aborts with a
     * CoreException ("Cannot find 'org.junit.platform.commons.annotation.Testable' on
     * project build path") before any JVM starts. That exception used to be caught and
     * only logged, so the caller - the AI - saw nothing but a vague "no results"
     * timeout. It must now come back as a fatal LAUNCH_FAILED diagnostic carrying the
     * launcher's own message.
     */
    @Test
    public void aLaunchThatTheJUnitLauncherRefusesComesBackAsADiagnostic() throws Exception
    {
        IProject bare = ResourcesPlugin.getWorkspace().getRoot().getProject( "NoJUnitOnPathProject" );
        if ( bare.exists() )
        {
            bare.delete( true, true, monitor );
        }
        try
        {
            IProjectDescription description = bare.getWorkspace().newProjectDescription( bare.getName() );
            description.setNatureIds( new String[] { JavaCore.NATURE_ID } );
            bare.create( description, monitor );
            bare.open( monitor );

            IFolder source = bare.getFolder( "src" );
            source.create( IResource.NONE, true, monitor );
            IFolder sample = source.getFolder( "sample" );
            sample.create( IResource.NONE, true, monitor );

            IJavaProject bareJava = JavaCore.create( bare );
            // Deliberately NO JUnit container on the classpath - only the JRE.
            bareJava.setRawClasspath( new IClasspathEntry[] {
                JavaCore.newSourceEntry( source.getFullPath() ),
                JavaCore.newContainerEntry( IPath.fromOSString( JavaRuntime.JRE_CONTAINER ) )
            }, bare.getFullPath().append( "bin" ), monitor );

            write( sample.getFile( "NeedsJUnit5.java" ), """
                    package sample;

                    import org.junit.jupiter.api.Test;

                    public class NeedsJUnit5 {
                        @Test
                        public void t() {
                        }
                    }
                    """ );
            bare.refreshLocal( IResource.DEPTH_INFINITE, monitor );
            bare.build( IncrementalProjectBuilder.FULL_BUILD, monitor );

            TestRunResponse response = service.runClassTests( bare.getName(), "sample.NeedsJUnit5", 30 );

            // The run never started - and it is reported as such, not as an empty or
            // timed-out run. The caller can tell "could not launch" from "launched and
            // found nothing".
            assertEquals( RunStatus.FAILED_TO_START, response.status(), response.summaryText() );
            assertTrue( response.hasDiagnostics(), "a refused launch must carry a diagnostic" );
            assertEquals( DiagnosticCode.LAUNCH_FAILED, response.diagnostics().get( 0 ).code(),
                response.summaryText() );
            assertFalse( response.diagnostics().get( 0 ).retryable(),
                "the same call will fail the same way until the build path is fixed" );
        }
        finally
        {
            if ( bare.exists() )
            {
                bare.delete( true, true, monitor );
            }
        }
    }

    /**
     * The compile-error launch prompt fires from a debug-core status handler, which
     * {@code DebugPlugin.getStatusHandler} only returns while
     * {@code org.eclipse.debug.core.PREF_ENABLE_STATUS_HANDLERS} is {@code true}. The fix
     * is to flip that preference off around the launch, so the handler is unavailable and
     * no dialog can pop; a headless run then proceeds instead of parking on a modal
     * prompt nobody can answer.
     * <p>
     * This asserts the mechanism directly rather than observing a launch: during the
     * action, the status handler must be {@code null} (no prompt possible), and the
     * preference must be restored to its prior value afterwards. An earlier version of the
     * fix wrote the preference under the bare, unqualified key, which nothing reads, so the
     * handler stayed available and the dialog still fired - this test fails on that bug,
     * where the previous "the call returned non-null" assertion could not.
     */
    @Test
    public void theLaunchHelperSuppressesTheStatusHandlerAndRestoresThePreference() throws Exception
    {
        IPreferencesService prefsService = Platform.getPreferencesService();
        IEclipsePreferences debugCore = InstanceScope.INSTANCE.getNode( "org.eclipse.debug.core" );
        String key = "org.eclipse.debug.core.PREF_ENABLE_STATUS_HANDLERS";

        // Start from the default (handlers enabled), the state in which the dialog would fire.
        debugCore.remove( key );
        debugCore.flush();
        boolean enabledBefore = prefsService.getBoolean( "org.eclipse.debug.core", key, true, null );
        assertTrue( enabledBefore, "precondition: status handlers are enabled before the launch" );

        // The status the debug platform uses to look up the launch prompt handler.
        IStatus promptStatus = new Status( IStatus.INFO, "org.eclipse.debug.ui", 200, "", null );
        assertNotNull( DebugPlugin.getDefault().getStatusHandler( promptStatus ),
            "precondition: a prompt handler is registered, so a dialog could fire" );

        boolean[] handlerSeenDuringLaunch = { true };
        ILaunch sentinel = UnitTestService.launchWithoutStatusHandlerPrompts( () -> {
            // Inside the guarded window the handler must be gone - that is what stops the
            // dialog. With the wrong preference key this stays non-null and the test fails.
            handlerSeenDuringLaunch[0] =
                DebugPlugin.getDefault().getStatusHandler( promptStatus ) != null;
            return null; // no real launch needed; we are testing the guard, not a run
        } );

        assertNull( sentinel, "the helper returns whatever the action returns" );
        assertFalse( handlerSeenDuringLaunch[0],
            "the status handler must be suppressed during the launch so no prompt can fire" );
        assertTrue( prefsService.getBoolean( "org.eclipse.debug.core", key, false, null ),
            "the preference must be restored to its prior (enabled) value after the launch" );
    }

    private static ILaunchConfiguration savedLaunchConfiguration( String name ) throws CoreException
    {
        for ( ILaunchConfiguration configuration : DebugPlugin.getDefault().getLaunchManager().getLaunchConfigurations() )
        {
            if ( name.equals( configuration.getName() ) )
            {
                return configuration;
            }
        }
        return null;
    }
}
