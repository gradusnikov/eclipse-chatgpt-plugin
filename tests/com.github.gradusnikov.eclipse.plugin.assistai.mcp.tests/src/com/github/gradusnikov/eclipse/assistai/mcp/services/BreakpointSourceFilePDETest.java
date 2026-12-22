package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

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
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.model.IBreakpoint;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.debug.core.IJavaLineBreakpoint;
import org.eclipse.jdt.launching.JavaRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.results.BreakpointResponse;

/**
 * Breakpoints the tools create sit on the source file and name their method, as the
 * Java editor's do.
 * <p>
 * They used to be created on the project: they worked, but the editor ruler showed no
 * marker for them, and the Breakpoints view listed {@code Main [line: 6]} with no method
 * where a breakpoint from the editor reads {@code Main [line: 6] - compute(int)}.
 */
public class BreakpointSourceFilePDETest
{
    private static final String MAIN = """
            package bpfile;

            public class Main
            {
                int compute( int value )
                {
                    return value * 2;
                }

                static class Inner
                {
                    String name()
                    {
                        return "inner";
                    }
                }
            }
            """;

    /** {@code return value * 2;} */
    private static final int COMPUTE_LINE = 7;
    /** {@code return "inner";} */
    private static final int INNER_LINE = 14;

    private final NullProgressMonitor monitor = new NullProgressMonitor();

    private IProject project;
    private IFile mainFile;
    private IType mainType;
    private JavaLaunchService service;

    @BeforeEach
    public void setUp() throws Exception
    {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        project = root.getProject( "BreakpointFile_" + UUID.randomUUID().toString().substring( 0, 8 ) );
        project.create( monitor );
        project.open( monitor );
        IProjectDescription description = project.getDescription();
        description.setNatureIds( new String[] { JavaCore.NATURE_ID } );
        project.setDescription( description, monitor );
        IFolder src = project.getFolder( "src" );
        src.create( IResource.NONE, true, monitor );
        IJavaProject javaProject = JavaCore.create( project );
        javaProject.setRawClasspath( new IClasspathEntry[] {
            JavaCore.newSourceEntry( src.getFullPath() ),
            JavaRuntime.getDefaultJREContainerEntry()
        }, project.getFullPath().append( "bin" ), monitor );
        IFolder pkg = src.getFolder( "bpfile" );
        pkg.create( IResource.NONE, true, monitor );
        mainFile = pkg.getFile( "Main.java" );
        mainFile.create( new ByteArrayInputStream( MAIN.getBytes( StandardCharsets.UTF_8 ) ), true, monitor );
        mainType = javaProject.findType( "bpfile.Main" );
        assertNotNull( mainType, "the fixture type does not resolve" );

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
        for ( IBreakpoint breakpoint : DebugPlugin.getDefault().getBreakpointManager().getBreakpoints() )
        {
            IMarker marker = breakpoint.getMarker();
            if ( marker != null && project.equals( marker.getResource().getProject() ) )
            {
                breakpoint.delete();
            }
        }
        if ( project != null && project.exists() )
        {
            project.delete( true, true, monitor );
        }
    }

    private IJavaLineBreakpoint registered( String typeName, int line ) throws Exception
    {
        for ( IBreakpoint breakpoint : DebugPlugin.getDefault().getBreakpointManager().getBreakpoints() )
        {
            if ( breakpoint instanceof IJavaLineBreakpoint lineBreakpoint
                    && typeName.equals( lineBreakpoint.getTypeName() ) && lineBreakpoint.getLineNumber() == line )
            {
                return lineBreakpoint;
            }
        }
        throw new AssertionError( typeName + " line " + line + " is not registered" );
    }

    private static void assertCarriesMember( IJavaLineBreakpoint breakpoint, IType type, IMethod method )
            throws Exception
    {
        IMarker marker = breakpoint.getMarker();
        assertEquals( type.getHandleIdentifier(),
                marker.getAttribute( "org.eclipse.jdt.debug.ui.JAVA_ELEMENT_HANDLE_ID", null ) );
        int start = method.getSourceRange().getOffset();
        assertEquals( start, marker.getAttribute( "org.eclipse.jdt.debug.ui.member_start", -1 ) );
        assertEquals( start + method.getSourceRange().getLength(),
                marker.getAttribute( "org.eclipse.jdt.debug.ui.member_end", -1 ) );
    }

    @Test
    public void toggleBreakpointPutsTheBreakpointOnTheSourceFile() throws Exception
    {
        BreakpointResponse response = service.toggleBreakpoint( project.getName(), "bpfile.Main", COMPUTE_LINE );

        assertEquals( BreakpointResponse.Action.SET, response.action() );
        IJavaLineBreakpoint breakpoint = registered( "bpfile.Main", COMPUTE_LINE );
        // On the file, the editor ruler shows it.
        assertEquals( mainFile, breakpoint.getMarker().getResource() );
        assertEquals( "src/bpfile/Main.java", response.breakpoint().filePath() );
        assertCarriesMember( breakpoint, mainType, mainType.getMethod( "compute", new String[] { "I" } ) );
    }

    @Test
    public void conditionalBreakpointsGoOnTheSourceFileToo() throws Exception
    {
        service.setConditionalBreakpoint( project.getName(), "bpfile.Main", COMPUTE_LINE, "value > 3", 0 );

        IJavaLineBreakpoint breakpoint = registered( "bpfile.Main", COMPUTE_LINE );
        assertEquals( mainFile, breakpoint.getMarker().getResource() );
        assertEquals( "value > 3", breakpoint.getCondition() );
        assertCarriesMember( breakpoint, mainType, mainType.getMethod( "compute", new String[] { "I" } ) );
    }

    @Test
    public void aLineInANestedClassCarriesTheNestedType() throws Exception
    {
        service.toggleBreakpoint( project.getName(), "bpfile.Main$Inner", INNER_LINE );

        IJavaLineBreakpoint breakpoint = registered( "bpfile.Main$Inner", INNER_LINE );
        IType inner = mainType.getType( "Inner" );
        assertEquals( mainFile, breakpoint.getMarker().getResource() );
        assertCarriesMember( breakpoint, inner, inner.getMethod( "name", new String[0] ) );
    }

    @Test
    public void toggleBreakpointStillRemovesWhatItSet() throws Exception
    {
        service.toggleBreakpoint( project.getName(), "bpfile.Main", COMPUTE_LINE );

        BreakpointResponse response = service.toggleBreakpoint( project.getName(), "bpfile.Main", COMPUTE_LINE );

        assertEquals( BreakpointResponse.Action.REMOVED, response.action() );
        assertEquals( 0, mainFile.findMarkers( IBreakpoint.BREAKPOINT_MARKER, true, IResource.DEPTH_ZERO ).length );
    }
}
