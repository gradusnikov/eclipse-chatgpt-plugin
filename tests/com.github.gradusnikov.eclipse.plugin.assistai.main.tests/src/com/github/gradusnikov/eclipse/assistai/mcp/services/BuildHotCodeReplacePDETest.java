package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.ICommand;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceDescription;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ListenerList;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.eclipse.jdt.debug.core.IJavaHotCodeReplaceListener;
import org.eclipse.jdt.debug.core.IJavaType;
import org.eclipse.jdt.debug.core.JDIDebugModel;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.eclipse.jdt.launching.JavaRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.results.HotCodeReplaceResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.WorkspaceBuildResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.WorkspaceBuildResponse.HotCodeReplaceOutcome;

/**
 * A build over MCP that changes classes of a program running in debug mode.
 * <p>
 * JDT opens its dialog from a listener registered for all debug targets. Its UI plug-in need
 * not be loaded here, so a listener registered the same way stands in for it: what that one
 * hears, the user would have seen.
 */
@Timeout( 120 )
public class BuildHotCodeReplacePDETest
{
    private static final String MAIN = """
            package hcrtest;

            public class Main
            {
                public static void main( String[] args ) throws Exception
                {
                    while ( true )
                    {
                        tick();
                        Thread.sleep( 20 );
                    }
                }

                static int tick()
                {
                    return 1;
                }
            }
            """;

    private final NullProgressMonitor   monitor   = new NullProgressMonitor();
    private final IWorkspace            workspace = ResourcesPlugin.getWorkspace();
    private final WorkspaceBuildService service   = new WorkspaceBuildService();
    private boolean                     autoBuilding;
    private IProject                    project;
    private IFile                       source;
    private ILaunchConfiguration        configuration;
    private ILaunch                     launch;

    private final List<String>               shownToTheUser = Collections.synchronizedList( new ArrayList<>() );
    private final IJavaHotCodeReplaceListener dialog        = new IJavaHotCodeReplaceListener()
    {
        @Override
        public void hotCodeReplaceSucceeded( IJavaDebugTarget target )
        {
        }

        @Override
        public void hotCodeReplaceFailed( IJavaDebugTarget target, DebugException exception )
        {
            shownToTheUser.add( "failed: " + exception );
        }

        @Override
        public void obsoleteMethods( IJavaDebugTarget target )
        {
            shownToTheUser.add( "obsolete methods" );
        }
    };

    @BeforeEach
    public void debugAProgram() throws Exception
    {
        autoBuilding = setAutoBuilding( false );
        String name = "HotCodeReplace_" + UUID.randomUUID().toString().substring( 0, 8 );
        project = javaProject( workspace.getRoot(), name );
        IFolder folder = project.getFolder( "src/hcrtest" );
        folder.create( true, true, monitor );
        source = folder.getFile( "Main.java" );
        source.create( new ByteArrayInputStream( MAIN.getBytes( StandardCharsets.UTF_8 ) ), true, monitor );
        assertEquals( WorkspaceBuildResponse.Status.SUCCESS, service.cleanProjects( name, null, null ).status() );

        var copy = DebugPlugin.getDefault().getLaunchManager()
                .getLaunchConfigurationType( IJavaLaunchConfigurationConstants.ID_JAVA_APPLICATION ).newInstance( null, name );
        copy.setAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, name );
        copy.setAttribute( IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, "hcrtest.Main" );
        configuration = copy.doSave();
        launch = configuration.launch( ILaunchManager.DEBUG_MODE, monitor );
        // Only a class the program has loaded can be replaced.
        var target = (IJavaDebugTarget) launch.getDebugTarget();
        IJavaType[] loaded = null;
        for ( int i = 0; i < 300 && ( loaded == null || loaded.length == 0 ); i++ )
        {
            Thread.sleep( 100 );
            loaded = target.getJavaTypes( "hcrtest.Main" );
        }
        assertNotNull( loaded, "the program did not start" );
        JDIDebugModel.addHotCodeReplaceListener( dialog );
    }

    @AfterEach
    public void stop() throws Exception
    {
        JDIDebugModel.removeHotCodeReplaceListener( dialog );
        try
        {
            if ( launch != null )
            {
                launch.terminate();
            }
            if ( configuration != null )
            {
                configuration.delete();
            }
            if ( project != null )
            {
                project.delete( true, true, monitor );
            }
        }
        finally
        {
            setAutoBuilding( autoBuilding );
        }
    }

    /** @return the setting before */
    private boolean setAutoBuilding( boolean value ) throws Exception
    {
        IWorkspaceDescription description = workspace.getDescription();
        boolean before = description.isAutoBuilding();
        description.setAutoBuilding( value );
        workspace.setDescription( description );
        return before;
    }

    private void edit( String from, String to ) throws Exception
    {
        assertTrue( MAIN.contains( from ) );
        source.setContents( new ByteArrayInputStream( MAIN.replace( from, to ).getBytes( StandardCharsets.UTF_8 ) ), true, false, monitor );
    }

    /** HotSpot cannot add a method to a loaded class. */
    private void addAMethod() throws Exception
    {
        edit( "    static int tick()", "    static int added() { return 3; }\n\n    static int tick()" );
    }

    /** Adds the test fragment's builder behind the Java builder, so classes are compiled before it runs. */
    private void addBuilder( String mode ) throws Exception
    {
        IProjectDescription description = project.getDescription();
        ICommand command = description.newCommand();
        command.setBuilderName( "com.github.gradusnikov.eclipse.plugin.assistai.main.tests.workspaceBuildTestBuilder" );
        command.setArguments( Map.of( "mode", mode ) );
        List<ICommand> commands = new ArrayList<>( List.of( description.getBuildSpec() ) );
        commands.add( command );
        description.setBuildSpec( commands.toArray( ICommand[]::new ) );
        project.setDescription( description, monitor );
    }

    /**
     * Keeps the queue the replace runs in busy for a while, as a large replace would: the build
     * is over long before the replace is.
     */
    private void delayReplace()
    {
        DebugPlugin.getDefault().asyncExec( () -> {
            try
            {
                Thread.sleep( 2000 );
            }
            catch ( InterruptedException e )
            {
                Thread.currentThread().interrupt();
            }
        } );
    }

    /** Lets the queued replace happen, then checks that the user was shown nothing. */
    private void assertNoDialog() throws Exception
    {
        for ( int i = 0; i < 2; i++ )
        {
            CountDownLatch done = new CountDownLatch( 1 );
            DebugPlugin.getDefault().asyncExec( done::countDown );
            assertTrue( done.await( 30, TimeUnit.SECONDS ) );
        }
        assertEquals( List.of(), shownToTheUser );
        // A listener left behind would keep the dialog from the user's own builds too.
        Object target = launch.getDebugTarget();
        Method listeners = target.getClass().getMethod( "getHotCodeReplaceListeners" );
        assertEquals( 0, ( (ListenerList<?>) listeners.invoke( target ) ).size(), "still listening" );
    }

    private WorkspaceBuildResponse buildWith( String from, String to ) throws Exception
    {
        edit( from, to );
        WorkspaceBuildResponse response = service.buildWorkspace( null, null, null );
        assertTrue( response.buildCompleted(), response.toString() );
        return response;
    }

    @Test
    public void aChangeTheVmTakesIsReported() throws Exception
    {
        WorkspaceBuildResponse response = buildWith( "return 1;", "return 2;" );

        assertEquals( List.of( new HotCodeReplaceOutcome( configuration.getName(), HotCodeReplaceResponse.Status.SUCCEEDED, null ) ),
                response.hotCodeReplace() );
        assertEquals( List.of(), service.buildWorkspace( null, null, null ).hotCodeReplace(), "nothing changed since" );
    }

    @Test
    public void aChangeTheVmRefusesIsReportedInsteadOfShownInADialog() throws Exception
    {
        // HotSpot cannot add a method to a loaded class.
        WorkspaceBuildResponse response = buildWith( "    static int tick()", "    static int added() { return 3; }\n\n    static int tick()" );

        assertEquals( 1, response.hotCodeReplace().size(), response.toString() );
        HotCodeReplaceOutcome outcome = response.hotCodeReplace().get( 0 );
        assertEquals( HotCodeReplaceResponse.Status.FAILED, outcome.status() );
        assertTrue( outcome.message().contains( "running code is unchanged" ), outcome.message() );
        assertNoDialog();
        assertTrue( response.summaryText().contains( "Hot code replace in '" + configuration.getName() + "': FAILED" ), response.summaryText() );
    }

    @Test
    public void aBuildThatFailsStillReportsTheReplace() throws Exception
    {
        addBuilder( "fail" );
        addAMethod();
        delayReplace();

        WorkspaceBuildResponse response = service.buildWorkspace( null, null, null );
        assertNoDialog();

        assertEquals( WorkspaceBuildResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( 1, response.hotCodeReplace().size(), response.toString() );
        assertEquals( HotCodeReplaceResponse.Status.FAILED, response.hotCodeReplace().get( 0 ).status() );
    }

    @Test
    public void aCancelledBuildOpensNoDialog() throws Exception
    {
        addBuilder( "cancel" );
        addAMethod();
        delayReplace();

        WorkspaceBuildResponse response = service.buildWorkspace( null, null, null );
        assertNoDialog();

        assertEquals( WorkspaceBuildResponse.Status.CANCELLED, response.status(), response.toString() );
    }

    @Test
    public void aBuildAheadOfALaunchOpensNoDialog() throws Exception
    {
        addAMethod();
        delayReplace();

        UnitTestService.launchWithoutStatusHandlerPrompts( () -> {
            workspace.build( IncrementalProjectBuilder.INCREMENTAL_BUILD, monitor );
            return null;
        } );
        assertNoDialog();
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
}
