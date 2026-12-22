package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IThread;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.debug.core.IJavaLineBreakpoint;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.eclipse.jdt.debug.core.JDIDebugModel;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.eclipse.jdt.launching.JavaRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.results.EvaluationResponse;
import com.github.gradusnikov.eclipse.assistai.Activator;

/**
 * An expression is compiled against the project of the suspended frame, not against
 * whichever project the workspace lists first.
 * <p>
 * A PDE (Eclipse Application) launch names no project in its configuration. Before
 * the fix, every evaluation in such a launch was compiled against the workspace's first
 * Java project, which could not resolve the frame's types, and JDT answered even
 * {@code this.toString()} with "Evaluations must contain either an expression or a
 * block of well-formed statements". The test reproduces that: a Java application stops
 * at a breakpoint, its configuration then loses its project name, and an unrelated
 * project is first in the workspace.
 */
public class EvaluationProjectPDETest
{
    private static final String MAIN = """
            package evaltest;

            public class Main
            {
                private final Answer answer = new Answer( 42 );

                public static void main( String[] args ) throws Exception
                {
                    new Main().run();
                }

                void run()
                {
                    int x = answer.value();
                    System.out.println( x );
                }
            }
            """;

    /** Main.java line of {@code System.out.println( x );}. */
    private static final int BREAKPOINT_LINE = 15;

    private static final String ANSWER = """
            package evaltest;

            public class Answer
            {
                private final int value;

                public Answer( int value )
                {
                    this.value = value;
                }

                public int value()
                {
                    return value;
                }
            }
            """;

    private final NullProgressMonitor monitor = new NullProgressMonitor();

    private IProject unrelated;
    private IProject target;
    private ILaunchConfiguration configuration;
    private IJavaLineBreakpoint breakpoint;
    private ILaunch launch;
    private JavaLaunchService service;

    @BeforeEach
    public void setUp() throws Exception
    {
        // Suspending at the breakpoint asks whether to switch to the Debug perspective. The
        // question comes from a UI job, so whether it lands inside the test depends on timing.
        InstanceScope.INSTANCE.getNode( "org.eclipse.debug.ui" )
                .put( "org.eclipse.debug.ui.switch_perspective_on_suspend", "never" );

        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        String suffix = UUID.randomUUID().toString().substring( 0, 8 );

        // Sorted first, so the old fallback picks it; it cannot see evaltest.Answer.
        unrelated = javaProject( root, "AAAA_EvalUnrelated_" + suffix );
        target = javaProject( root, "EvalTarget_" + suffix );
        IFile main = write( target, "Main.java", MAIN );
        write( target, "Answer.java", ANSWER );
        target.build( IncrementalProjectBuilder.FULL_BUILD, monitor );
        target.refreshLocal( IResource.DEPTH_INFINITE, monitor );
        assertTrue( target.getFile( "bin/evaltest/Main.class" ).exists(), "the fixture was not compiled" );
        for ( IMarker marker : target.findMarkers( IMarker.PROBLEM, true, IResource.DEPTH_INFINITE ) )
        {
            assertNotEquals( IMarker.SEVERITY_ERROR, marker.getAttribute( IMarker.SEVERITY, -1 ),
                    "the fixture does not compile: " + marker.getAttribute( IMarker.MESSAGE, "" ) );
        }

        breakpoint = JDIDebugModel.createLineBreakpoint( main, "evaltest.Main", BREAKPOINT_LINE, -1, -1, 0, true, null );

        ILaunchManager manager = DebugPlugin.getDefault().getLaunchManager();
        ILaunchConfigurationWorkingCopy wc = manager
                .getLaunchConfigurationType( IJavaLaunchConfigurationConstants.ID_JAVA_APPLICATION )
                .newInstance( null, "EvalProject_" + suffix );
        wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, target.getName() );
        wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, "evaltest.Main" );
        configuration = wc.doSave();

        IEclipseContext context = EclipseContextFactory.create();
        context.set( ILog.class, Activator.getDefault().getLog() );
        context.set( UISynchronize.class, new UISynchronize()
        {
            @Override public void syncExec( Runnable r ) { r.run(); }
            @Override public void asyncExec( Runnable r ) { r.run(); }
            @Override protected boolean isUIThread( Thread t ) { return false; }
            @Override protected void showBusyWhile( Runnable r ) { r.run(); }
            @Override protected boolean dispatchEvents() { return false; }
        } );
        service = ContextInjectionFactory.make( JavaLaunchService.class, context );
    }

    @AfterEach
    public void tearDown() throws Exception
    {
        if ( launch != null && !launch.isTerminated() )
        {
            launch.terminate();
        }
        if ( breakpoint != null )
        {
            breakpoint.delete();
        }
        if ( configuration != null )
        {
            configuration.delete();
        }
        for ( IProject project : new IProject[] { target, unrelated } )
        {
            if ( project != null && project.exists() )
            {
                project.delete( true, true, monitor );
            }
        }
    }

    @Test
    public void aLaunchThatNamesNoProjectEvaluatesInTheFramesProject() throws Exception
    {
        launch = configuration.launch( ILaunchManager.DEBUG_MODE, monitor );
        IJavaStackFrame frame = suspendedFrame( launch );

        // What a PDE launch looks like: no project in the configuration.
        ILaunchConfigurationWorkingCopy wc = configuration.getWorkingCopy();
        wc.removeAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME );
        wc.doSave();
        assertNull( launch.getLaunchConfiguration().getAttribute(
                IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, (String) null ) );

        assertEquals( JavaCore.create( target ), service.evaluationProject( launch, frame ) );

        EvaluationResponse response = service.evaluateExpression( configuration.getName(),
                "this.answer.value() + 1", null );
        assertEquals( EvaluationResponse.Status.OK, response.status(), response.toString() );
        assertEquals( "43", response.value() );
    }

    private IJavaStackFrame suspendedFrame( ILaunch launch ) throws Exception
    {
        long deadline = System.currentTimeMillis() + 30_000;
        while ( System.currentTimeMillis() < deadline )
        {
            for ( var debugTarget : launch.getDebugTargets() )
            {
                for ( IThread thread : debugTarget.getThreads() )
                {
                    if ( thread.isSuspended() && thread.getTopStackFrame() instanceof IJavaStackFrame frame
                            && "run".equals( frame.getMethodName() ) )
                    {
                        return frame;
                    }
                }
            }
            if ( launch.isTerminated() )
            {
                break;
            }
            Thread.sleep( 100 );
        }
        Thread.sleep( 500 ); // let the stream monitors drain
        StringBuilder output = new StringBuilder();
        for ( var process : launch.getProcesses() )
        {
            output.append( "[exit " ).append( process.isTerminated() ? process.getExitValue() : "running" )
                    .append( ", cmd " ).append( process.getAttribute( org.eclipse.debug.core.model.IProcess.ATTR_CMDLINE ) )
                    .append( "] " );
            var streams = process.getStreamsProxy();
            if ( streams != null )
            {
                output.append( streams.getOutputStreamMonitor().getContents() )
                        .append( streams.getErrorStreamMonitor().getContents() );
            }
        }
        throw new AssertionError( "the launch did not stop at the breakpoint (terminated: " + launch.isTerminated()
                + ", breakpoint installed: " + breakpoint.isInstalled()
                + ", breakpoints enabled: " + DebugPlugin.getDefault().getBreakpointManager().isEnabled()
                + ", Main.class: " + target.getFile( "bin/evaltest/Main.class" ).exists()
                + ", debug targets: " + launch.getDebugTargets().length + "). Output: " + output );
    }

    private IProject javaProject( IWorkspaceRoot root, String name ) throws Exception
    {
        IProject project = root.getProject( name );
        project.create( root.getWorkspace().newProjectDescription( name ), monitor );
        project.open( monitor );
        // The nature is added to the open project, which is what installs the Java
        // builder; a nature in the description at creation time does not build.
        IProjectDescription description = project.getDescription();
        description.setNatureIds( new String[] { JavaCore.NATURE_ID } );
        project.setDescription( description, monitor );
        IFolder src = project.getFolder( "src" );
        src.create( IResource.NONE, true, monitor );
        IJavaProject javaProject = JavaCore.create( project );
        javaProject.setOption( JavaCore.COMPILER_COMPLIANCE, "21" );
        javaProject.setOption( JavaCore.COMPILER_SOURCE, "21" );
        javaProject.setOption( JavaCore.COMPILER_CODEGEN_TARGET_PLATFORM, "21" );
        javaProject.setRawClasspath( new IClasspathEntry[] {
            JavaCore.newSourceEntry( src.getFullPath() ),
            JavaRuntime.getDefaultJREContainerEntry()
        }, project.getFullPath().append( "bin" ), monitor );
        assertNotNull( javaProject );
        return project;
    }

    private IFile write( IProject project, String fileName, String content ) throws Exception
    {
        IFolder pkg = project.getFolder( "src/evaltest" );
        if ( !pkg.exists() )
        {
            pkg.create( IResource.NONE, true, monitor );
        }
        IFile file = pkg.getFile( fileName );
        file.create( new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) ), true, monitor );
        return file;
    }
}
