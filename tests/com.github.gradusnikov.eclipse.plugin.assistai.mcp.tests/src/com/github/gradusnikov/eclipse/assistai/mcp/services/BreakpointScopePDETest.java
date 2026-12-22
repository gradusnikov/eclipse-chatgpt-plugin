package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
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
import org.eclipse.jdt.debug.core.IJavaExceptionBreakpoint;
import org.eclipse.jdt.debug.core.IJavaLineBreakpoint;
import org.eclipse.jdt.debug.core.JDIDebugModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.results.BreakpointsResponse;

/**
 * What {@code removeAllBreakpoints} removes: the whole workspace by default, or only
 * breakpoints in the named open projects when a scope is given.
 * <p>
 * A scoped call validates its project names before deleting anything, leaves
 * breakpoints in other projects and breakpoints whose project cannot be resolved (an
 * exception breakpoint created on the workspace root) alone, and says how many were
 * removed and how many stayed outside the named projects.
 */
public class BreakpointScopePDETest
{
    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private final List<IBreakpoint> created = new ArrayList<>();
    private final List<IProject> projects = new ArrayList<>();

    private IProject projectA;
    private IProject projectB;
    private String typeA;
    private String typeB;
    private boolean managerWasEnabled;
    private JavaLaunchService service;

    @BeforeEach
    public void setUp() throws Exception
    {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        String suffix = UUID.randomUUID().toString().substring( 0, 8 );
        projectA = createProject( root, "BreakpointScope_A_" + suffix );
        projectB = createProject( root, "BreakpointScope_B_" + suffix );
        typeA = "bpscopea" + suffix + ".Main";
        typeB = "bpscopeb" + suffix + ".Main";
        managerWasEnabled = DebugPlugin.getDefault().getBreakpointManager().isEnabled();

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
        DebugPlugin.getDefault().getBreakpointManager().setEnabled( managerWasEnabled );
        for ( IBreakpoint breakpoint : created )
        {
            IMarker marker = breakpoint.getMarker();
            if ( marker != null && marker.exists() )
            {
                breakpoint.delete();
            }
        }
        for ( IProject project : projects )
        {
            if ( project.exists() )
            {
                project.delete( true, true, monitor );
            }
        }
    }

    private IProject createProject( IWorkspaceRoot root, String name ) throws Exception
    {
        IProject project = root.getProject( name );
        project.create( monitor );
        project.open( monitor );
        projects.add( project );
        return project;
    }

    private IJavaLineBreakpoint lineBreakpoint( IProject project, String typeName, int line ) throws Exception
    {
        IJavaLineBreakpoint breakpoint = JDIDebugModel.createLineBreakpoint( project, typeName, line, -1, -1, 0,
                true, null );
        created.add( breakpoint );
        return breakpoint;
    }

    private static boolean isRegistered( IBreakpoint breakpoint )
    {
        for ( IBreakpoint registered : DebugPlugin.getDefault().getBreakpointManager().getBreakpoints() )
        {
            if ( registered == breakpoint )
            {
                return true;
            }
        }
        return false;
    }

    @Test
    public void withoutProjectNamesEveryBreakpointIsRemoved() throws Exception
    {
        IJavaLineBreakpoint first = lineBreakpoint( projectA, typeA, 10 );
        IJavaLineBreakpoint second = lineBreakpoint( projectB, typeB, 11 );

        String result = service.removeAllBreakpoints();

        assertEquals( "Removed 2 breakpoint(s).", result );
        assertFalse( isRegistered( first ) );
        assertFalse( isRegistered( second ) );
    }

    @Test
    public void blankProjectNamesRemovesEveryBreakpoint() throws Exception
    {
        IJavaLineBreakpoint first = lineBreakpoint( projectA, typeA, 20 );
        IJavaLineBreakpoint second = lineBreakpoint( projectB, typeB, 21 );

        String result = service.removeAllBreakpoints( "   " );

        assertEquals( "Removed 2 breakpoint(s).", result );
        assertFalse( isRegistered( first ) );
        assertFalse( isRegistered( second ) );
    }

    @Test
    public void namingOneProjectRemovesOnlyItsBreakpoint() throws Exception
    {
        IJavaLineBreakpoint inScope = lineBreakpoint( projectA, typeA, 30 );
        IJavaLineBreakpoint outside = lineBreakpoint( projectB, typeB, 31 );

        String result = service.removeAllBreakpoints( "  " + projectA.getName() + " , " );

        assertEquals( "Removed 1 breakpoint(s) in " + projectA.getName()
                + ". 1 breakpoint(s) outside the named projects left.", result );
        assertFalse( isRegistered( inScope ) );
        assertTrue( isRegistered( outside ), "the breakpoint in the other project stays" );
        assertTrue( outside.getMarker().exists() );
    }

    @Test
    public void namedProjectsAreListedInTheOrderGivenWithoutDuplicates() throws Exception
    {
        IJavaLineBreakpoint first = lineBreakpoint( projectA, typeA, 40 );
        IJavaLineBreakpoint second = lineBreakpoint( projectB, typeB, 41 );

        String result = service.removeAllBreakpoints(
                projectB.getName() + ", " + projectA.getName() + ", " + projectB.getName() );

        assertEquals( "Removed 2 breakpoint(s) in " + projectB.getName() + ", " + projectA.getName()
                + ". 0 breakpoint(s) outside the named projects left.", result );
        assertFalse( isRegistered( first ) );
        assertFalse( isRegistered( second ) );
    }

    @Test
    public void unknownAndClosedProjectsAreRejectedBeforeAnythingIsRemoved() throws Exception
    {
        IJavaLineBreakpoint inA = lineBreakpoint( projectA, typeA, 50 );
        IJavaLineBreakpoint inB = lineBreakpoint( projectB, typeB, 51 );
        IProject closed = createProject( ResourcesPlugin.getWorkspace().getRoot(),
                "BreakpointScope_Closed_" + UUID.randomUUID().toString().substring( 0, 8 ) );
        closed.close( monitor );
        String missing = "NoSuchProject_" + UUID.randomUUID();

        IllegalArgumentException missingError = assertThrows( IllegalArgumentException.class,
                () -> service.removeAllBreakpoints( missing ) );
        assertEquals( "No such project: " + missing + ". Use listProjects for the exact names.",
                missingError.getMessage() );
        IllegalArgumentException missingAfterValid = assertThrows( IllegalArgumentException.class,
                () -> service.removeAllBreakpoints( projectA.getName() + ", " + missing ) );
        assertEquals( "No such project: " + missing + ". Use listProjects for the exact names.",
                missingAfterValid.getMessage() );
        IllegalArgumentException closedError = assertThrows( IllegalArgumentException.class,
                () -> service.removeAllBreakpoints( closed.getName() ) );
        assertEquals( "Closed, so it cannot be built: " + closed.getName()
                + ". Use listProjects for the exact names.", closedError.getMessage() );
        IllegalArgumentException closedAfterValid = assertThrows( IllegalArgumentException.class,
                () -> service.removeAllBreakpoints( projectA.getName() + ", " + closed.getName() ) );
        assertEquals( "Closed, so it cannot be built: " + closed.getName()
                + ". Use listProjects for the exact names.", closedAfterValid.getMessage() );
        assertThrows( IllegalArgumentException.class, () -> service.removeAllBreakpoints( " , " ) );

        assertTrue( isRegistered( inA ) );
        assertTrue( isRegistered( inB ) );
        assertTrue( inA.getMarker().exists() );
        assertTrue( inB.getMarker().exists() );
    }

    private IJavaExceptionBreakpoint exceptionBreakpointWithoutProject( String exceptionType ) throws Exception
    {
        IJavaExceptionBreakpoint breakpoint = JDIDebugModel.createExceptionBreakpoint(
                ResourcesPlugin.getWorkspace().getRoot(), exceptionType, true, true, false, true, null );
        created.add( breakpoint );
        BreakpointsResponse.BreakpointInfo info = service.listBreakpoints().breakpoints().stream()
                .filter( b -> exceptionType.equals( b.typeName() ) )
                .findFirst().orElseThrow();
        assertNull( info.projectName(), "the fixture must have no resolvable project" );
        return breakpoint;
    }

    @Test
    public void aBreakpointWithoutAResolvableProjectIsLeftAloneUnderAScope() throws Exception
    {
        IJavaLineBreakpoint inScope = lineBreakpoint( projectA, typeA, 60 );
        IJavaExceptionBreakpoint withoutProject = exceptionBreakpointWithoutProject(
                "bpscope.MissingProjectException" );

        String result = service.removeAllBreakpoints( projectA.getName() );

        assertEquals( "Removed 1 breakpoint(s) in " + projectA.getName()
                + ". 1 breakpoint(s) outside the named projects left.", result );
        assertFalse( isRegistered( inScope ) );
        assertTrue( isRegistered( withoutProject ), "a breakpoint without a resolvable project stays" );
        assertTrue( withoutProject.getMarker().exists() );
    }

    @Test
    public void unscopedAndBlankCallsRemoveABreakpointWithoutAResolvableProject() throws Exception
    {
        IJavaExceptionBreakpoint unscoped = exceptionBreakpointWithoutProject(
                "bpscope.MissingProjectExceptionUnscoped" );

        String unscopedResult = service.removeAllBreakpoints();

        assertEquals( "Removed 1 breakpoint(s).", unscopedResult );
        assertFalse( isRegistered( unscoped ) );
        assertFalse( unscoped.getMarker().exists() );

        IJavaExceptionBreakpoint blank = exceptionBreakpointWithoutProject(
                "bpscope.MissingProjectExceptionBlank" );

        String blankResult = service.removeAllBreakpoints( "   " );

        assertEquals( "Removed 1 breakpoint(s).", blankResult );
        assertFalse( isRegistered( blank ) );
        assertFalse( blank.getMarker().exists() );
    }
}
