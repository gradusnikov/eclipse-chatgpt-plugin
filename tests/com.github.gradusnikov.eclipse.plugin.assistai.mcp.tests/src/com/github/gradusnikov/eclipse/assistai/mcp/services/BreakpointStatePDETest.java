package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.IBreakpointManager;
import org.eclipse.debug.core.model.IBreakpoint;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jdt.debug.core.IJavaBreakpoint;
import org.eclipse.jdt.debug.core.IJavaLineBreakpoint;
import org.eclipse.jdt.debug.core.JDIDebugModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.results.BreakpointResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.BreakpointsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.SkipAllBreakpointsResponse;

/**
 * What {@code listBreakpoints} says about how a breakpoint suspends, and
 * {@code setBreakpointEnabled}, which switches one off without losing it.
 * <p>
 * An agent found itself stopped at a user's conditional breakpoint whose condition
 * failed. The listing showed the condition but not whether it was switched on, when it
 * suspends, or whether a hit stops the thread or the whole VM; and the only way to get
 * the breakpoint out of the way was to delete it, condition and all.
 * <p>
 * The breakpoints are made on a plain project with type names no project has: none of
 * these tools needs the type to resolve, and nothing is launched.
 */
public class BreakpointStatePDETest
{
    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private final List<IBreakpoint> created = new ArrayList<>();

    private IProject project;
    private String typeName;
    private boolean managerWasEnabled;
    private JavaLaunchService service;

    @BeforeEach
    public void setUp() throws Exception
    {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        String suffix = UUID.randomUUID().toString().substring( 0, 8 );
        project = root.getProject( "BreakpointState_" + suffix );
        project.create( monitor );
        project.open( monitor );
        typeName = "bpstate" + suffix + ".Main";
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
            breakpoint.delete();
        }
        if ( project != null && project.exists() )
        {
            project.delete( true, true, monitor );
        }
    }

    private IJavaLineBreakpoint lineBreakpoint( int line ) throws Exception
    {
        IJavaLineBreakpoint breakpoint = JDIDebugModel.createLineBreakpoint( project, typeName, line, -1, -1, 0,
                true, null );
        created.add( breakpoint );
        return breakpoint;
    }

    private BreakpointsResponse.BreakpointInfo listed( int line )
    {
        return service.listBreakpoints().breakpoints().stream()
                .filter( b -> typeName.equals( b.typeName() ) && b.lineNumber() == line )
                .findFirst()
                .orElseThrow( () -> new AssertionError( "line " + line + " is not listed" ) );
    }

    @Test
    public void aConditionKeptButSwitchedOffIsReportedAsSuch() throws Exception
    {
        IJavaLineBreakpoint breakpoint = lineBreakpoint( 10 );
        breakpoint.setCondition( "i > 100" );
        breakpoint.setConditionEnabled( false );
        breakpoint.setConditionSuspendOnTrue( false );

        BreakpointsResponse.BreakpointInfo info = listed( 10 );

        // The condition is still there to read, but this breakpoint suspends on every hit.
        assertEquals( "i > 100", info.condition() );
        assertFalse( info.conditionEnabled() );
        assertEquals( BreakpointsResponse.ConditionSuspendWhen.VALUE_CHANGES, info.conditionSuspendWhen() );
        assertEquals( BreakpointsResponse.Kind.LINE, info.kind() );
    }

    @Test
    public void anEnabledConditionSaysWhenItSuspends() throws Exception
    {
        IJavaLineBreakpoint breakpoint = lineBreakpoint( 11 );
        breakpoint.setCondition( "i > 100" );
        breakpoint.setConditionEnabled( true );
        breakpoint.setConditionSuspendOnTrue( true );

        BreakpointsResponse.BreakpointInfo info = listed( 11 );

        assertTrue( info.conditionEnabled() );
        assertEquals( BreakpointsResponse.ConditionSuspendWhen.TRUE, info.conditionSuspendWhen() );
    }

    @Test
    public void noConditionHasNoConditionFields() throws Exception
    {
        lineBreakpoint( 12 );

        BreakpointsResponse.BreakpointInfo info = listed( 12 );

        assertNull( info.condition() );
        assertFalse( info.conditionEnabled() );
        assertNull( info.conditionSuspendWhen() );
    }

    @Test
    public void suspendPolicyIsReported() throws Exception
    {
        lineBreakpoint( 13 ).setSuspendPolicy( IJavaBreakpoint.SUSPEND_VM );
        lineBreakpoint( 14 ).setSuspendPolicy( IJavaBreakpoint.SUSPEND_THREAD );

        assertEquals( BreakpointsResponse.SuspendPolicy.VM, listed( 13 ).suspendPolicy() );
        assertEquals( BreakpointsResponse.SuspendPolicy.THREAD, listed( 14 ).suspendPolicy() );
    }

    @Test
    public void exceptionBreakpointsSayWhatTheyAre() throws Exception
    {
        IJavaBreakpoint breakpoint = JDIDebugModel.createExceptionBreakpoint( project, typeName + "Exception", true,
                true, false, true, null );
        created.add( breakpoint );

        BreakpointsResponse.BreakpointInfo info = service.listBreakpoints().breakpoints().stream()
                .filter( b -> ( typeName + "Exception" ).equals( b.typeName() ) )
                .findFirst()
                .orElseThrow();

        assertEquals( BreakpointsResponse.Kind.EXCEPTION, info.kind() );
        assertEquals( -1, info.lineNumber() );
        assertNotNull( info.suspendPolicy() );
    }

    @Test
    public void skipAllBreakpointsIsReported() throws Exception
    {
        IBreakpointManager manager = DebugPlugin.getDefault().getBreakpointManager();

        manager.setEnabled( false );
        assertTrue( service.listBreakpoints().skipAllBreakpoints() );

        manager.setEnabled( true );
        assertFalse( service.listBreakpoints().skipAllBreakpoints() );
    }

    @Test
    public void disablingKeepsTheBreakpointAndItsCondition() throws Exception
    {
        IJavaLineBreakpoint breakpoint = lineBreakpoint( 20 );
        breakpoint.setCondition( "i > 100" );
        breakpoint.setConditionEnabled( true );
        breakpoint.setHitCount( 3 );

        BreakpointResponse response = service.setBreakpointEnabled( project.getName(), typeName, 20, false );

        assertEquals( BreakpointResponse.Status.OK, response.status() );
        assertEquals( BreakpointResponse.Action.DISABLED, response.action() );
        assertFalse( breakpoint.isEnabled() );
        assertTrue( breakpoint.isRegistered(), "disabling must not delete the breakpoint" );
        assertEquals( "i > 100", breakpoint.getCondition() );
        assertTrue( breakpoint.isConditionEnabled() );
        assertEquals( 3, breakpoint.getHitCount() );
        assertFalse( response.breakpoint().enabled() );
        assertEquals( project.getName(), response.projectName() );
    }

    @Test
    public void enablingSwitchesItBackOn() throws Exception
    {
        IJavaLineBreakpoint breakpoint = lineBreakpoint( 21 );
        breakpoint.setEnabled( false );

        BreakpointResponse response = service.setBreakpointEnabled( null, typeName, 21, true );

        assertEquals( BreakpointResponse.Action.ENABLED, response.action() );
        assertTrue( breakpoint.isEnabled() );
        assertTrue( response.summaryText().endsWith( " enabled." ), response.summaryText() );
    }

    @Test
    public void askingForTheStateItIsAlreadyInChangesNothingAndSaysSo() throws Exception
    {
        IJavaLineBreakpoint breakpoint = lineBreakpoint( 22 );

        BreakpointResponse response = service.setBreakpointEnabled( project.getName(), typeName, 22, true );

        assertEquals( BreakpointResponse.Status.OK, response.status() );
        assertEquals( BreakpointResponse.Action.ENABLED, response.action() );
        assertTrue( breakpoint.isEnabled() );
        assertTrue( response.summaryText().contains( "already enabled" ), response.summaryText() );
    }

    @Test
    public void noBreakpointAtTheLineIsNotFoundAndCreatesNothing() throws Exception
    {
        int before = DebugPlugin.getDefault().getBreakpointManager().getBreakpoints().length;

        BreakpointResponse response = service.setBreakpointEnabled( project.getName(), typeName, 99, false );

        assertEquals( BreakpointResponse.Status.BREAKPOINT_NOT_FOUND, response.status() );
        assertEquals( BreakpointResponse.Action.NONE, response.action() );
        assertNull( response.breakpoint() );
        assertFalse( response.diagnostics().isEmpty() );
        assertEquals( before, DebugPlugin.getDefault().getBreakpointManager().getBreakpoints().length );
    }

    @Test
    public void skipAllCanBeTurnedOnAndBackOff() throws Exception
    {
        IBreakpointManager manager = DebugPlugin.getDefault().getBreakpointManager();
        manager.setEnabled( true );
        IJavaLineBreakpoint breakpoint = lineBreakpoint( 30 );
        breakpoint.setEnabled( false );

        SkipAllBreakpointsResponse on = service.setSkipAllBreakpoints( true );

        assertTrue( on.skipAllBreakpoints() );
        assertFalse( on.wasSkipping() );
        assertTrue( on.changed() );
        assertFalse( manager.isEnabled() );

        SkipAllBreakpointsResponse off = service.setSkipAllBreakpoints( false );

        assertFalse( off.skipAllBreakpoints() );
        assertTrue( off.wasSkipping() );
        assertTrue( off.changed() );
        assertTrue( manager.isEnabled() );
        // The switch is the manager's; the breakpoint's own state is left as it was.
        assertFalse( breakpoint.isEnabled() );
    }

    @Test
    public void skipAllAlreadyInPlaceChangesNothingAndSaysSo() throws Exception
    {
        DebugPlugin.getDefault().getBreakpointManager().setEnabled( false );

        SkipAllBreakpointsResponse response = service.setSkipAllBreakpoints( true );

        assertTrue( response.skipAllBreakpoints() );
        assertTrue( response.wasSkipping() );
        assertFalse( response.changed() );
        assertTrue( response.summaryText().contains( "already" ), response.summaryText() );
    }

    @Test
    public void enablingABreakpointWhileSkippingAllSaysItWillNotSuspend() throws Exception
    {
        DebugPlugin.getDefault().getBreakpointManager().setEnabled( false );
        lineBreakpoint( 31 ).setEnabled( false );

        BreakpointResponse response = service.setBreakpointEnabled( project.getName(), typeName, 31, true );

        assertTrue( response.skipAllBreakpoints() );
        assertTrue( response.summaryText().contains( "Skip All Breakpoints is on" ), response.summaryText() );
    }

    @Test
    public void disablingABreakpointWhileSkippingAllAddsNoWarning() throws Exception
    {
        DebugPlugin.getDefault().getBreakpointManager().setEnabled( false );
        lineBreakpoint( 32 );

        BreakpointResponse response = service.setBreakpointEnabled( project.getName(), typeName, 32, false );

        assertTrue( response.skipAllBreakpoints() );
        assertFalse( response.summaryText().contains( "Skip All" ), response.summaryText() );
    }

    @Test
    public void breakpointWritesReportSkipAllOffByDefault() throws Exception
    {
        DebugPlugin.getDefault().getBreakpointManager().setEnabled( true );
        lineBreakpoint( 33 );

        BreakpointResponse response = service.setBreakpointEnabled( project.getName(), typeName, 33, false );

        assertFalse( response.skipAllBreakpoints() );
    }
}
