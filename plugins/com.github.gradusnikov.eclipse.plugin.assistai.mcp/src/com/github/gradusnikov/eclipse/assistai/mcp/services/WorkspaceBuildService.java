package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IBuildConfiguration;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.core.IJavaModelMarker;

import com.github.gradusnikov.eclipse.assistai.mcp.operations.Operation;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationContext;
import com.github.gradusnikov.eclipse.assistai.mcp.results.CompilationProblemsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.CompilationProblemsResponse.FileProblems;
import com.github.gradusnikov.eclipse.assistai.mcp.results.CompilationProblemsResponse.Problem;
import com.github.gradusnikov.eclipse.assistai.mcp.results.CompilationProblemsResponse.Severity;
import com.github.gradusnikov.eclipse.assistai.mcp.results.Diagnostic;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.WorkspaceBuildResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.WorkspaceBuildResponse.BuildKind;
import com.github.gradusnikov.eclipse.assistai.mcp.results.WorkspaceBuildResponse.HotCodeReplaceOutcome;
import com.github.gradusnikov.eclipse.assistai.mcp.results.WorkspaceBuildResponse.Phase;
import com.github.gradusnikov.eclipse.assistai.mcp.results.WorkspaceBuildResponse.Status;

/** Refreshes saved resources, runs the configured builders and snapshots their markers. */
@Creatable
public class WorkspaceBuildService
{
    static final String WORKSPACE_SCOPE = "WORKSPACE";

    private final IWorkspace workspace = ResourcesPlugin.getWorkspace();

    public WorkspaceBuildResponse buildWorkspace( final String buildKind, final String refreshBeforeBuild,
            final String maxProblems )
    {
        return run( () -> parseBuildKind( buildKind ), () -> null, WORKSPACE_SCOPE, refreshBeforeBuild, maxProblems );
    }

    /**
     * Project &gt; Clean followed by a build, as the Clean dialog does with "Build
     * immediately": discards the named projects' build output and state, then builds them
     * and the projects they reference. With no names, cleans and builds the whole
     * workspace.
     *
     * @param projectNames comma-separated names of open projects; null or blank for all
     */
    public WorkspaceBuildResponse cleanProjects( final String projectNames, final String refreshBeforeBuild,
            final String maxProblems )
    {
        final String requested = projectNames == null || projectNames.isBlank() ? WORKSPACE_SCOPE : projectNames.trim();
        return run( () -> BuildKind.CLEAN, () -> resolveProjects( projectNames ), requested, refreshBeforeBuild,
                maxProblems );
    }

    /**
     * @param kindSupplier the build kind; may throw IllegalArgumentException
     * @param projectsSupplier the projects to build, or null for the whole workspace; may
     *            throw IllegalArgumentException
     * @param requestedScope the scope to report if the projects cannot be resolved
     */
    private WorkspaceBuildResponse run( final Supplier<BuildKind> kindSupplier,
            final Supplier<List<IProject>> projectsSupplier, final String requestedScope,
            final String refreshBeforeBuild, final String maxProblems )
    {
        final long started = System.nanoTime();
        final IProgressMonitor monitor = OperationContext.current().map( Operation::monitor )
                .orElseGet( NullProgressMonitor::new );
        BuildKind kind = null;
        String scope = requestedScope;
        boolean refresh = true;
        boolean completed = false;
        Phase phase = Phase.VALIDATION;
        Status status = Status.FAILED;
        CompilationProblemsResponse problems = null;
        final List<Diagnostic> diagnostics = new ArrayList<>();
        final HotCodeReplaceWatch hotCodeReplace = HotCodeReplaceWatch.start();
        List<HotCodeReplaceOutcome> replaced = List.of();
        try
        {
            kind = kindSupplier.get();
            final List<IProject> projects = projectsSupplier.get();
            scope = projects == null ? WORKSPACE_SCOPE : names( projects );
            if ( refreshBeforeBuild != null && !refreshBeforeBuild.isBlank() )
            {
                if ( !"true".equalsIgnoreCase( refreshBeforeBuild.trim() )
                        && !"false".equalsIgnoreCase( refreshBeforeBuild.trim() ) )
                {
                    throw new IllegalArgumentException( "refreshBeforeBuild must be true or false." );
                }
                refresh = Boolean.parseBoolean( refreshBeforeBuild.trim() );
            }
            final int limit = maxProblems == null || maxProblems.isBlank() ? 100 : Integer.parseInt( maxProblems.trim() );
            if ( limit < 0 || limit > 1000 )
            {
                throw new IllegalArgumentException( "maxProblems must be between 0 and 1000." );
            }
            phase = Phase.WAITING;
            monitor.setTaskName( "Waiting to build the workspace" );
            checkCancelled( monitor );
            // Keep refresh, clean, build and the marker snapshot together. The root rule also
            // serializes with automatic builds and prevents a second build changing markers.
            final var rule = workspace.getRoot();
            Job.getJobManager().beginRule( rule, monitor );
            try
            {
                final SubMonitor progress = SubMonitor.convert( monitor, "Building the workspace", 100 );
                if ( refresh )
                {
                    phase = Phase.REFRESH;
                    progress.setTaskName( "Refreshing saved workspace resources" );
                    workspace.getRoot().refreshLocal( IResource.DEPTH_INFINITE, progress.split( 20 ) );
                }
                checkCancelled( monitor );
                if ( kind == BuildKind.CLEAN )
                {
                    phase = Phase.CLEAN;
                    progress.setTaskName( "Cleaning " + describe( scope ) );
                    // Only the named projects are cleaned; their references are built, not cleaned.
                    build( projects, IncrementalProjectBuilder.CLEAN_BUILD, false, progress.split( 20 ) );
                    checkCancelled( monitor );
                }
                phase = Phase.BUILD;
                progress.setTaskName( "Running " + kind + " build of " + describe( scope ) );
                build( projects, kind == BuildKind.FULL ? IncrementalProjectBuilder.FULL_BUILD
                        : IncrementalProjectBuilder.INCREMENTAL_BUILD, true, progress.split( kind == BuildKind.CLEAN ? 50 : 70 ) );
                completed = true;
                checkCancelled( monitor );
                phase = Phase.DIAGNOSTICS;
                progress.setTaskName( "Collecting post-build problems" );
                problems = collectProblems( projects, limit, monitor );
                checkCancelled( monitor );
                phase = Phase.COMPLETED;
                status = problems.hasErrors() ? Status.COMPLETED_WITH_ERRORS : Status.SUCCESS;
            }
            finally
            {
                Job.getJobManager().endRule( rule );
            }
        }
        catch ( OperationCanceledException e )
        {
            status = Status.CANCELLED;
        }
        catch ( CoreException e )
        {
            status = monitor.isCanceled() || e.getStatus().matches( IStatus.CANCEL ) ? Status.CANCELLED : Status.FAILED;
            addDiagnostics( e.getStatus(), diagnostics );
        }
        catch ( RuntimeException e )
        {
            status = monitor.isCanceled() || Thread.currentThread().isInterrupted() ? Status.CANCELLED : Status.FAILED;
            diagnostics.add( Diagnostic.fatal( phase == Phase.VALIDATION ? DiagnosticCode.VALIDATION_ERROR
                    : DiagnosticCode.INTERNAL_ERROR, e.toString() ) );
        }
        finally
        {
            // Outside the rule: the replace runs in a job of its own and may need the workspace.
            // A failed build has compiled some classes too, and JDT replaces those.
            if ( status != Status.CANCELLED )
            {
                replaced = hotCodeReplace.await( monitor );
            }
            hotCodeReplace.close();
            monitor.done();
        }
        final long duration = TimeUnit.NANOSECONDS.toMillis( System.nanoTime() - started );
        final String what = kind == BuildKind.CLEAN ? "Clean and build of " + describe( scope ) : "Workspace build";
        final String summary = what + " " + status + " after " + duration + "ms (" + phase + ")."
                + ( problems == null ? " No post-build problem snapshot is available."
                        : " " + problems.errorCount() + " errors, " + problems.warningCount() + " warnings." )
                + replaced.stream().map( outcome -> " Hot code replace in '" + outcome.launchName() + "': " + outcome.status() + "." )
                        .collect( Collectors.joining() );
        return new WorkspaceBuildResponse( status, kind, scope, refresh, completed, phase, duration,
                problems, replaced, List.copyOf( diagnostics ), summary );
    }

    private static BuildKind parseBuildKind( final String buildKind )
    {
        if ( buildKind == null || buildKind.isBlank() )
        {
            return BuildKind.INCREMENTAL;
        }
        final String name = buildKind.trim().toUpperCase( Locale.ROOT );
        if ( BuildKind.CLEAN.name().equals( name ) )
        {
            throw new IllegalArgumentException( "buildWorkspace does not clean; use cleanProjects for Project > Clean." );
        }
        return BuildKind.valueOf( name );
    }

    /**
     * @return the open projects named, in the order given and without duplicates; null
     *         when no names are given, meaning the whole workspace
     * @throws IllegalArgumentException when a name is not an open project
     */
    private List<IProject> resolveProjects( final String projectNames )
    {
        if ( projectNames == null || projectNames.isBlank() )
        {
            return null;
        }
        final Set<String> names = Arrays.stream( projectNames.split( "," ) ).map( String::trim )
                .filter( name -> !name.isEmpty() ).collect( Collectors.toCollection( LinkedHashSet::new ) );
        if ( names.isEmpty() )
        {
            throw new IllegalArgumentException( "projectNames names no project: '" + projectNames + "'." );
        }
        final List<IProject> projects = new ArrayList<>();
        final List<String> missing = new ArrayList<>();
        final List<String> closed = new ArrayList<>();
        for ( final String name : names )
        {
            final IProject project = workspace.getRoot().getProject( name );
            if ( !project.exists() )
            {
                missing.add( name );
            }
            else if ( !project.isOpen() )
            {
                closed.add( name );
            }
            else
            {
                projects.add( project );
            }
        }
        if ( !missing.isEmpty() || !closed.isEmpty() )
        {
            throw new IllegalArgumentException( ( missing.isEmpty() ? "" : "No such project: " + String.join( ", ", missing ) + ". " )
                    + ( closed.isEmpty() ? "" : "Closed, so it cannot be built: " + String.join( ", ", closed ) + ". " )
                    + "Use listProjects for the exact names." );
        }
        return List.copyOf( projects );
    }

    /**
     * Builds the whole workspace when {@code projects} is null, otherwise the projects'
     * active build configurations - with the configurations they reference when
     * {@code withReferences}.
     */
    private void build( final List<IProject> projects, final int kind, final boolean withReferences,
            final IProgressMonitor monitor ) throws CoreException
    {
        if ( projects == null )
        {
            workspace.build( kind, monitor );
            return;
        }
        final IBuildConfiguration[] configs = new IBuildConfiguration[projects.size()];
        for ( int i = 0; i < configs.length; i++ )
        {
            configs[i] = projects.get( i ).getActiveBuildConfig();
        }
        workspace.build( configs, kind, withReferences, monitor );
    }

    private static String names( final List<IProject> projects )
    {
        return projects.stream().map( IProject::getName ).collect( Collectors.joining( ", " ) );
    }

    private static String describe( final String scope )
    {
        return WORKSPACE_SCOPE.equals( scope ) ? "the workspace" : scope;
    }

    private static void checkCancelled( final IProgressMonitor monitor )
    {
        if ( monitor.isCanceled() || Thread.currentThread().isInterrupted() )
        {
            throw new OperationCanceledException();
        }
    }

    private static void addDiagnostics( final IStatus status, final List<Diagnostic> diagnostics )
    {
        if ( diagnostics.size() < 50 )
        {
            diagnostics.add( Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    status.getPlugin() + " (" + status.getCode() + "): " + status.getMessage() ) );
            for ( final IStatus child : status.getChildren() )
            {
                addDiagnostics( child, diagnostics );
            }
        }
    }

    /**
     * @param projects the projects whose markers to report, or null for every project
     */
    private CompilationProblemsResponse collectProblems( final List<IProject> projects, final int limit,
            final IProgressMonitor monitor ) throws CoreException
    {
        final IMarker[] markers;
        if ( projects == null )
        {
            markers = workspace.getRoot().findMarkers( IMarker.PROBLEM, true, IResource.DEPTH_INFINITE );
        }
        else
        {
            final List<IMarker> found = new ArrayList<>();
            for ( final IProject project : projects )
            {
                found.addAll( List.of( project.findMarkers( IMarker.PROBLEM, true, IResource.DEPTH_INFINITE ) ) );
            }
            markers = found.toArray( IMarker[]::new );
        }
        // Reuse the analysis response shape, but avoid source/quick-fix resolution while
        // holding the workspace rule: that can need the UI thread or trigger more work.
        Arrays.sort( markers, Comparator.comparingInt( (IMarker marker) -> marker.getAttribute( IMarker.SEVERITY, -1 ) ).reversed() );
        final Map<IResource, List<Problem>> byResource = new LinkedHashMap<>();
        int errors = 0;
        int warnings = 0;
        int infos = 0;
        for ( int i = 0; i < markers.length; i++ )
        {
            checkCancelled( monitor );
            final IMarker marker = markers[i];
            final Severity severity = switch ( marker.getAttribute( IMarker.SEVERITY, -1 ) )
            {
                case IMarker.SEVERITY_ERROR -> { errors++; yield Severity.ERROR; }
                case IMarker.SEVERITY_WARNING -> { warnings++; yield Severity.WARNING; }
                case IMarker.SEVERITY_INFO -> { infos++; yield Severity.INFO; }
                default -> Severity.UNKNOWN;
            };
            if ( i < limit )
            {
                final Object problemId = marker.exists() && marker.isSubtypeOf( IJavaModelMarker.JAVA_MODEL_PROBLEM_MARKER )
                        ? marker.getAttribute( IJavaModelMarker.ID ) : null;
                final Problem problem = new Problem( severity, marker.getAttribute( IMarker.LINE_NUMBER, -1 ),
                        marker.getAttribute( IMarker.MESSAGE, "No message provided" ), marker.getId(),
                        problemId instanceof Integer id ? id : null, null, null, List.of() );
                byResource.computeIfAbsent( marker.getResource(), ignored -> new ArrayList<>() ).add( problem );
            }
        }
        final List<FileProblems> files = new ArrayList<>();
        for ( final var entry : byResource.entrySet() )
        {
            final IResource resource = entry.getKey();
            files.add( new FileProblems( resource.getProject() == null ? null : resource.getProject().getName(),
                    resource.getProjectRelativePath().toString(), List.copyOf( entry.getValue() ) ) );
        }
        final String scope = projects == null ? "Scope: All Projects" : "Scope: Projects " + names( projects );
        return new CompilationProblemsResponse( scope, markers.length, errors, warnings, infos,
                List.copyOf( files ), markers.length > limit, 0,
                "Showing " + Math.min( limit, markers.length ) + " of " + markers.length + " post-build problems.",
                false, 0 );
    }
}
