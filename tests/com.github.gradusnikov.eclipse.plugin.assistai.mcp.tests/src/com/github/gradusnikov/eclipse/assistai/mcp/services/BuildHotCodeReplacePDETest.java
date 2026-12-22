package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceDescription;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.eclipse.jdt.debug.core.IJavaType;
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
 * That no dialog opens is checked by the dialog guard every test runs under: it fails a
 * test during which Eclipse opened one nobody expected.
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
    }

    @AfterEach
    public void stop() throws Exception
    {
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

    private WorkspaceBuildResponse buildWith( String from, String to ) throws Exception
    {
        assertTrue( MAIN.contains( from ) );
        source.setContents( new ByteArrayInputStream( MAIN.replace( from, to ).getBytes( StandardCharsets.UTF_8 ) ), true, false, monitor );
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
        assertTrue( response.summaryText().contains( "Hot code replace in '" + configuration.getName() + "': FAILED" ), response.summaryText() );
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
