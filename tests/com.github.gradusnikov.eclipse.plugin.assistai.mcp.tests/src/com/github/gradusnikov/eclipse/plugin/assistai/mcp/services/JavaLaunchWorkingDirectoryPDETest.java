package com.github.gradusnikov.eclipse.plugin.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.ICommand;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.eclipse.jdt.launching.JavaRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LaunchResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LaunchResponse.Status;
import com.github.gradusnikov.eclipse.assistai.mcp.services.JavaLaunchService;

/**
 * The optional {@code workingDirectory} of runJavaApplication and debugJavaApplication:
 * a folder relative to the named project, rejected before any launch when it is absolute,
 * escapes the project or does not name an existing folder, and honored by the launched JVM.
 */
public class JavaLaunchWorkingDirectoryPDETest
{
    private static final String PROJECT = "JavaLaunchWorkingDirectoryTestProject";
    private static final String MAIN_CLASS = "sample.CwdMain";
    private static final String WORKING_FOLDER = "work/nested";
    private static final NullProgressMonitor MONITOR = new NullProgressMonitor();

    private IProject project;
    private JavaLaunchService service;

    @BeforeEach
    public void createProject() throws Exception
    {
        project = ResourcesPlugin.getWorkspace().getRoot().getProject( PROJECT );
        if ( project.exists() )
        {
            project.delete( true, true, MONITOR );
        }
        IProjectDescription description = project.getWorkspace().newProjectDescription( PROJECT );
        description.setNatureIds( new String[] { JavaCore.NATURE_ID } );
        // A programmatically created project does not reliably inherit the Java builder.
        ICommand javaBuilder = description.newCommand();
        javaBuilder.setBuilderName( JavaCore.BUILDER_ID );
        description.setBuildSpec( new ICommand[] { javaBuilder } );
        project.create( description, MONITOR );
        project.open( MONITOR );

        IFolder source = project.getFolder( "src" );
        source.create( IResource.NONE, true, MONITOR );
        IFolder sample = source.getFolder( "sample" );
        sample.create( IResource.NONE, true, MONITOR );
        IFolder bin = project.getFolder( "bin" );
        bin.create( IResource.NONE, true, MONITOR );
        IFolder work = project.getFolder( "work" );
        work.create( IResource.NONE, true, MONITOR );
        IFolder nested = work.getFolder( "nested" );
        nested.create( IResource.NONE, true, MONITOR );

        IJavaProject javaProject = JavaCore.create( project );
        javaProject.setRawClasspath( new IClasspathEntry[] {
            JavaCore.newSourceEntry( source.getFullPath() ),
            JavaRuntime.getDefaultJREContainerEntry()
        }, bin.getFullPath(), MONITOR );

        write( sample.getFile( "CwdMain.java" ), """
                package sample;

                public class CwdMain {
                    public static void main(String[] args) {
                        System.out.println("user.dir=" + System.getProperty("user.dir"));
                    }
                }
                """ );
        project.refreshLocal( IResource.DEPTH_INFINITE, MONITOR );
        project.build( IncrementalProjectBuilder.FULL_BUILD, MONITOR );
        Job.getJobManager().join( ResourcesPlugin.FAMILY_MANUAL_BUILD, MONITOR );
        Job.getJobManager().join( ResourcesPlugin.FAMILY_AUTO_BUILD, MONITOR );
        project.refreshLocal( IResource.DEPTH_INFINITE, MONITOR );
        assertTrue( project.getFile( "bin/sample/CwdMain.class" ).exists(),
                "the fixture project did not compile; the launch would fail for the fixture, not the feature" );

        service = createService();
    }

    @AfterEach
    public void cleanUp() throws Exception
    {
        ILaunchManager manager = DebugPlugin.getDefault().getLaunchManager();
        for ( ILaunch launch : manager.getLaunches() )
        {
            if ( !isFromThisTest( launch ) )
            {
                continue;
            }
            if ( !launch.isTerminated() )
            {
                launch.terminate();
            }
            manager.removeLaunch( launch );
        }
        if ( project != null && project.exists() )
        {
            project.delete( true, true, MONITOR );
        }
    }

    // -------------------------------------------------------------------------
    // Validation before any launch
    // -------------------------------------------------------------------------

    @Test
    public void workingDirectoryOutsideTheProjectIsRejected()
    {
        LaunchResponse response = assertRejectedWithoutLaunch(
                () -> service.runJavaApplication( PROJECT, MAIN_CLASS, null, null, "../outside", 30 ),
                DiagnosticCode.VALIDATION_ERROR );

        assertTrue( response.diagnostics().get( 0 ).message().contains( "../outside" ) );
    }

    @Test
    public void absoluteWorkingDirectoryIsRejected()
    {
        String absolute = project.getLocation().toOSString();
        assertRejectedWithoutLaunch(
                () -> service.runJavaApplication( PROJECT, MAIN_CLASS, null, null, absolute, 30 ),
                DiagnosticCode.VALIDATION_ERROR );
    }

    @Test
    public void driveQualifiedWorkingDirectoryIsRejected()
    {
        assertRejectedWithoutLaunch(
                () -> service.runJavaApplication( PROJECT, MAIN_CLASS, null, null, "C:/outside", 30 ),
                DiagnosticCode.VALIDATION_ERROR );
    }

    @Test
    public void missingWorkingDirectoryIsRejected()
    {
        LaunchResponse response = assertRejectedWithoutLaunch(
                () -> service.runJavaApplication( PROJECT, MAIN_CLASS, null, null, "does-not-exist", 30 ),
                DiagnosticCode.RESOURCE_NOT_FOUND );

        assertTrue( response.diagnostics().get( 0 ).message().contains( "does-not-exist" ) );
    }

    @Test
    public void fileWorkingDirectoryIsRejected()
    {
        assertRejectedWithoutLaunch(
                () -> service.runJavaApplication( PROJECT, MAIN_CLASS, null, null,
                        "src/sample/CwdMain.java", 30 ),
                DiagnosticCode.VALIDATION_ERROR );
    }

    @Test
    public void debugJavaApplicationRejectsAnInvalidWorkingDirectoryBeforeLaunching()
    {
        assertRejectedWithoutLaunch(
                () -> service.debugJavaApplication( PROJECT, MAIN_CLASS, null, null, "../outside", 0 ),
                DiagnosticCode.VALIDATION_ERROR );
    }

    // -------------------------------------------------------------------------
    // The launched JVM's working directory
    // -------------------------------------------------------------------------

    @Test
    public void workingDirectoryRunsTheProgramInThatProjectFolder() throws IOException
    {
        LaunchResponse response = service.runJavaApplication( PROJECT, MAIN_CLASS, null, null,
                WORKING_FOLDER, 60 );

        assertRanIn( response, project.getFolder( WORKING_FOLDER ) );
    }

    @Test
    public void omittingWorkingDirectoryUsesTheProjectRoot() throws IOException
    {
        LaunchResponse omitted = service.runJavaApplication( PROJECT, MAIN_CLASS, null, null, 60 );
        assertRanIn( omitted, project );

        LaunchResponse blank = service.runJavaApplication( PROJECT, MAIN_CLASS, null, null, "   ", 60 );
        assertRanIn( blank, project );
    }

    @Test
    public void dotWorkingDirectoryUsesTheProjectRoot() throws IOException
    {
        LaunchResponse response = service.runJavaApplication( PROJECT, MAIN_CLASS, null, null, ".", 60 );

        assertRanIn( response, project );
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static JavaLaunchService createService()
    {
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
        return ContextInjectionFactory.make( JavaLaunchService.class, context );
    }

    private static LaunchResponse assertRejectedWithoutLaunch( Supplier<LaunchResponse> call,
            DiagnosticCode expected )
    {
        ILaunchManager manager = DebugPlugin.getDefault().getLaunchManager();
        int launchesBefore = manager.getLaunches().length;

        LaunchResponse response = call.get();

        assertEquals( launchesBefore, manager.getLaunches().length,
                "an invalid working directory must not create a launch" );
        assertEquals( Status.FAILED_TO_START, response.status(), response.summaryText() );
        assertFalse( response.diagnostics().isEmpty(), "the failure must carry a diagnostic" );
        assertEquals( expected, response.diagnostics().get( 0 ).code(), response.summaryText() );
        return response;
    }

    private static void assertRanIn( LaunchResponse response, IResource expectedFolder ) throws IOException
    {
        assertEquals( Status.COMPLETED, response.status(),
                () -> "launch did not complete: " + response.summaryText()
                        + " | stderr: " + response.stderr().text() );
        assertEquals( Integer.valueOf( 0 ), response.exitCode(),
                response.summaryText() + " | stderr: " + response.stderr().text()
                        + " | stdout: " + response.stdout().text() );

        File expected = expectedFolder.getLocation().toFile();
        File reported = new File( printedUserDir( response ) );
        assertEquals( expected.getCanonicalPath(), reported.getCanonicalPath(), response.stdout().text() );
    }

    private static String printedUserDir( LaunchResponse response )
    {
        String text = response.stdout().text();
        for ( String line : text.split( "\\R" ) )
        {
            if ( line.startsWith( "user.dir=" ) )
            {
                return line.substring( "user.dir=".length() );
            }
        }
        throw new AssertionError( "The program did not print its working directory: " + text
                + " | stderr: " + response.stderr().text() );
    }

    private static boolean isFromThisTest( ILaunch launch )
    {
        ILaunchConfiguration configuration = launch.getLaunchConfiguration();
        if ( configuration == null )
        {
            return false;
        }
        try
        {
            return PROJECT.equals( configuration.getAttribute(
                    IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, "" ) )
                    || configuration.getName().startsWith( "AssistAI-CwdMain-" );
        }
        catch ( CoreException e )
        {
            return false;
        }
    }

    private static void write( IFile file, String content ) throws CoreException
    {
        file.create( new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) ), true, MONITOR );
    }
}
