package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceDescription;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IProblemRequestor;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.launching.JavaRuntime;
import org.eclipse.jface.text.IDocument;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.results.CompilationProblemsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LintFilesResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LintFilesResponse.SkipReason;
import com.github.gradusnikov.eclipse.assistai.mcp.servers.EclipseIntegrationsMcpServer;

/**
 * The in-memory lint tool: JDT problems come from reconciling a private working copy on
 * the saved content, without a build, markers or an unsaved editor buffer, and every
 * file's outcome stays separate.
 */
@Timeout( 120 )
public class LintFilesServicePDETest
{
    private static final String PROJECT_PREFIX = "LintFilesTestProject";

    private static final String ERROR_SOURCE = "package com.example;\n\n"
            + "public class Broken {\n"
            + "    void run() {\n"
            + "        int broken = missingValue;\n"
            + "        System.out.println(broken);\n"
            + "    }\n"
            + "}\n";

    private static final String WARNING_SOURCE = "package com.example;\n\n"
            + "import java.util.List;\n\n"
            + "public class WarningOnly {\n"
            + "}\n";

    private static final String TODO_SOURCE = "package com.example;\n\n"
            + "public class TodoOnly {\n"
            + "    // TODO fix this\n"
            + "}\n";

    private static final String WARNING_WITH_TODO_SOURCE = "package com.example;\n\n"
            + "import java.util.List;\n\n"
            + "public class WarningWithTodo {\n"
            + "    // TODO fix this\n"
            + "}\n";

    private static final String ERROR_WITH_UNUSED_IMPORT_SOURCE = "package com.example;\n\n"
            + "import java.util.List;\n\n"
            + "public class ErrorWithUnusedImport {\n"
            + "    void run() {\n"
            + "        System.out.println(missingValue);\n"
            + "    }\n"
            + "}\n";

    private static final String ORDERED_SOURCE = "package com.example;\n\n"
            + "public class Ordered {\n"
            + "    void run() {\n"
            + "        System.out.println(laterLine);\n"
            + "        System.out.println(firstOnLine + secondOnLine);\n"
            + "    }\n"
            + "}\n";

    private static final String MANY_SOURCE = "package com.example;\n\n"
            + "public class Many {\n"
            + "    void run() {\n"
            + "        System.out.println(missingOne);\n"
            + "        System.out.println(missingTwo);\n"
            + "        System.out.println(missingThree);\n"
            + "    }\n"
            + "}\n";

    private final NullProgressMonitor monitor = new NullProgressMonitor();

    private final List<IProject> extraProjects = new ArrayList<>();

    private boolean autoBuilding;

    private String projectName;

    private IProject project;

    private CodeAnalysisService service;

    @BeforeEach
    public void beforeEach() throws Exception
    {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IWorkspaceDescription description = workspace.getDescription();
        autoBuilding = description.isAutoBuilding();
        if ( autoBuilding )
        {
            description.setAutoBuilding( false );
            workspace.setDescription( description );
        }
        Job.getJobManager().join( ResourcesPlugin.FAMILY_AUTO_BUILD, monitor );
        Job.getJobManager().join( ResourcesPlugin.FAMILY_MANUAL_BUILD, monitor );

        projectName = PROJECT_PREFIX + "_" + UUID.randomUUID();
        project = workspace.getRoot().getProject( projectName );
        if ( project.exists() )
        {
            project.delete( true, true, monitor );
        }
        IProjectDescription projectDescription = workspace.newProjectDescription( projectName );
        project.create( projectDescription, monitor );
        project.open( monitor );
        IProjectDescription openDescription = project.getDescription();
        openDescription.setNatureIds( new String[] { JavaCore.NATURE_ID } );
        project.setDescription( openDescription, monitor );

        IJavaProject javaProject = JavaCore.create( project );
        javaProject.setOption( JavaCore.COMPILER_COMPLIANCE, "21" );
        javaProject.setOption( JavaCore.COMPILER_SOURCE, "21" );
        javaProject.setOption( JavaCore.COMPILER_CODEGEN_TARGET_PLATFORM, "21" );
        javaProject.setOption( JavaCore.COMPILER_PB_UNUSED_LOCAL, JavaCore.WARNING );
        javaProject.setOption( JavaCore.COMPILER_PB_UNUSED_IMPORT, JavaCore.WARNING );
        javaProject.setOption( JavaCore.COMPILER_TASK_TAGS, "TODO,FIXME,XXX" );
        javaProject.setOption( JavaCore.COMPILER_TASK_PRIORITIES, "HIGH,NORMAL,LOW" );

        IFolder bin = project.getFolder( "bin" );
        if ( !bin.exists() )
        {
            bin.create( true, true, monitor );
        }
        javaProject.setOutputLocation( bin.getFullPath(), monitor );
        IFolder src = project.getFolder( "src" );
        if ( !src.exists() )
        {
            src.create( IResource.NONE, true, monitor );
        }
        IFolder comFolder = project.getFolder( "src/com" );
        if ( !comFolder.exists() )
        {
            comFolder.create( IResource.NONE, true, monitor );
        }
        IFolder packageFolder = project.getFolder( "src/com/example" );
        if ( !packageFolder.exists() )
        {
            packageFolder.create( IResource.NONE, true, monitor );
        }
        javaProject.setRawClasspath( new IClasspathEntry[] {
                JavaCore.newSourceEntry( project.getFullPath().append( "src" ) ),
                JavaRuntime.getDefaultJREContainerEntry() }, monitor );

        IEclipseContext context = EclipseContextFactory.create();
        context.set( ILog.class, Activator.getDefault().getLog() );
        service = ContextInjectionFactory.make( CodeAnalysisService.class, context );
    }

    @AfterEach
    public void afterEach() throws Exception
    {
        closeAllEditors();
        Job.getJobManager().join( ResourcesPlugin.FAMILY_MANUAL_BUILD, monitor );
        Job.getJobManager().join( ResourcesPlugin.FAMILY_AUTO_BUILD, monitor );
        try
        {
            deleteProject( project );
            for ( IProject extra : extraProjects )
            {
                deleteProject( extra );
            }
            extraProjects.clear();
        }
        finally
        {
            IWorkspace workspace = ResourcesPlugin.getWorkspace();
            IWorkspaceDescription description = workspace.getDescription();
            if ( description.isAutoBuilding() != autoBuilding )
            {
                description.setAutoBuilding( autoBuilding );
                workspace.setDescription( description );
            }
        }
    }

    @Test
    public void lintReportsAnErrorFromReconcileWithoutABuild() throws Exception
    {
        IFile file = createFile( "src/com/example/Broken.java", ERROR_SOURCE );
        assertEquals( 0, service.getCompilationErrors( projectName, "src/com/example/Broken.java", "ALL", 50 )
                .totalProblems(), "no build ran, so there are no markers before linting" );

        LintFilesResponse response = service.lintFiles( projectName, "src/com/example/Broken.java", null, null, null );

        assertTrue( response.diagnostics().isEmpty(), response.toString() );
        assertTrue( response.complete(), "the only requested file was analyzed" );
        assertEquals( projectName, response.projectName() );
        assertEquals( 1, response.files().size() );
        LintFilesResponse.FileResult result = response.files().get( 0 );
        assertEquals( "src/com/example/Broken.java", result.filePath() );
        assertTrue( result.analyzed() );
        assertFalse( result.timedOut() );
        assertNull( result.skippedReason() );
        assertFalse( result.truncated() );
        assertEquals( 1, response.totalProblems() );
        assertEquals( 1, response.errorCount() );
        assertEquals( 0, response.warningCount() );
        assertEquals( 0, response.infoCount() );
        assertEquals( 1, result.problems().size() );
        LintFilesResponse.Problem problem = result.problems().get( 0 );
        assertEquals( CompilationProblemsResponse.Severity.ERROR, problem.severity() );
        assertEquals( 5, problem.line() );
        assertEquals( "        int broken = ".length() + 1, problem.column() );
        assertTrue( problem.message().contains( "missingValue" ), problem.message() );
        assertEquals( Integer.valueOf( IProblem.UnresolvedVariable ), problem.problemId() );

        assertEquals( 0, file.findMarkers( IMarker.PROBLEM, true, IResource.DEPTH_ZERO ).length,
                "linting must not write markers" );
        assertEquals( 0, service.getCompilationErrors( projectName, "src/com/example/Broken.java", "ALL", 50 )
                .totalProblems(), "getCompilationErrors still reports nothing after linting" );
    }

    @Test
    public void aCleanFileIsAnalyzedWithNoProblemsAndSeparatorsAreNormalised() throws Exception
    {
        createFile( "src/com/example/Clean.java", cleanSource( "Clean" ) );

        LintFilesResponse response = service.lintFiles( projectName, "src\\com\\example\\Clean.java", null, null,
                null );

        assertTrue( response.diagnostics().isEmpty(), response.toString() );
        assertTrue( response.complete() );
        assertEquals( 1, response.files().size() );
        LintFilesResponse.FileResult result = response.files().get( 0 );
        assertEquals( "src/com/example/Clean.java", result.filePath() );
        assertTrue( result.analyzed() );
        assertFalse( result.timedOut() );
        assertNull( result.skippedReason() );
        assertFalse( result.truncated() );
        assertTrue( result.problems().isEmpty() );
        assertEquals( 0, response.totalProblems() );
        assertEquals( 0, response.errorCount() );
        assertEquals( 0, response.warningCount() );
        assertEquals( 0, response.infoCount() );
    }

    @Test
    public void taskMarkersAreNotReportedAsWarnings() throws Exception
    {
        createFile( "src/com/example/TodoOnly.java", TODO_SOURCE );
        createFile( "src/com/example/WarningWithTodo.java", WARNING_WITH_TODO_SOURCE );

        LintFilesResponse response = service.lintFiles( projectName,
                "src/com/example/TodoOnly.java,src/com/example/WarningWithTodo.java", null, null, null );

        assertTrue( response.diagnostics().isEmpty(), response.toString() );
        assertTrue( response.complete() );
        LintFilesResponse.FileResult todoOnly = response.files().get( 0 );
        assertTrue( todoOnly.analyzed() );
        assertTrue( todoOnly.problems().isEmpty(), "TODO task markers are not compiler problems: " + todoOnly );
        assertFalse( todoOnly.truncated() );
        LintFilesResponse.FileResult warningFile = response.files().get( 1 );
        assertEquals( 1, warningFile.problems().size(), warningFile.toString() );
        LintFilesResponse.Problem warning = warningFile.problems().get( 0 );
        assertEquals( CompilationProblemsResponse.Severity.WARNING, warning.severity() );
        assertEquals( Integer.valueOf( IProblem.UnusedImport ), warning.problemId() );
        assertEquals( 1, response.totalProblems() );
        assertEquals( 0, response.errorCount() );
        assertEquals( 1, response.warningCount() );
        assertEquals( 0, response.infoCount() );
    }

    @Test
    public void anUnusedImportWarningIsOmittedFromAFileWithAnError() throws Exception
    {
        createFile( "src/com/example/ErrorWithUnusedImport.java", ERROR_WITH_UNUSED_IMPORT_SOURCE );

        LintFilesResponse response = service.lintFiles( projectName,
                "src/com/example/ErrorWithUnusedImport.java", null, null, null );

        assertTrue( response.diagnostics().isEmpty(), response.toString() );
        assertTrue( response.complete() );
        assertEquals( 1, response.totalProblems() );
        assertEquals( 1, response.errorCount() );
        assertEquals( 0, response.warningCount() );
        assertEquals( 0, response.infoCount() );
        List<LintFilesResponse.Problem> problems = response.files().get( 0 ).problems();
        assertEquals( 1, problems.size(), problems.toString() );
        assertEquals( CompilationProblemsResponse.Severity.ERROR, problems.get( 0 ).severity() );
        assertEquals( Integer.valueOf( IProblem.UnresolvedVariable ), problems.get( 0 ).problemId() );
    }

    @Test
    public void aFailedWorkingCopyOpenDiscardsTheRegisteredWorkingCopy() throws Exception
    {
        IFile file = createFile( "src/com/example/Clean.java", cleanSource( "Clean" ) );
        ICompilationUnit unit = (ICompilationUnit) JavaCore.create( file );
        CodeAnalysisService.ProblemRequestorOwner owner = new CodeAnalysisService.ProblemRequestorOwner();
        NullProgressMonitor canceled = new NullProgressMonitor()
        {
            @Override
            public boolean isCanceled()
            {
                return true;
            }
        };

        assertNull( owner.getProblemRequestor( unit ),
                "the owner stays unarmed so opening the working copy runs no problem detection" );
        assertThrows( OperationCanceledException.class, () -> service.openWorkingCopy( unit, owner, canceled ) );
        assertNull( unit.findWorkingCopy( owner ),
                "the working copy registered before the cancelled open must be discarded" );

        IProblemRequestor requestor = new IProblemRequestor()
        {
            @Override
            public void acceptProblem( IProblem problem )
            {
            }

            @Override
            public void beginReporting()
            {
            }

            @Override
            public void endReporting()
            {
            }

            @Override
            public boolean isActive()
            {
                return true;
            }
        };
        owner.arm( requestor );
        assertSame( requestor, owner.getProblemRequestor( unit ),
                "the owner reports to the collector only after it is armed" );
    }

    @Test
    public void minSeverityFiltersWarningsBelowTheFloor() throws Exception
    {
        createFile( "src/com/example/Broken.java", ERROR_SOURCE );
        createFile( "src/com/example/WarningOnly.java", WARNING_SOURCE );
        String both = "src/com/example/Broken.java,src/com/example/WarningOnly.java";

        LintFilesResponse defaultFloor = service.lintFiles( projectName, both, null, null, null );

        assertTrue( defaultFloor.complete(), defaultFloor.toString() );
        assertEquals( 2, defaultFloor.totalProblems() );
        assertEquals( 1, defaultFloor.errorCount() );
        assertEquals( 1, defaultFloor.warningCount() );
        assertEquals( 0, defaultFloor.infoCount() );
        LintFilesResponse.FileResult broken = defaultFloor.files().get( 0 );
        assertEquals( 1, broken.problems().size() );
        assertEquals( CompilationProblemsResponse.Severity.ERROR, broken.problems().get( 0 ).severity() );
        LintFilesResponse.FileResult warningFile = defaultFloor.files().get( 1 );
        assertTrue( warningFile.analyzed() );
        assertEquals( 1, warningFile.problems().size() );
        LintFilesResponse.Problem warning = warningFile.problems().get( 0 );
        assertEquals( CompilationProblemsResponse.Severity.WARNING, warning.severity() );
        assertEquals( 3, warning.line() );
        assertEquals( Integer.valueOf( IProblem.UnusedImport ), warning.problemId() );
        assertTrue( warning.message().contains( "java.util.List" ), warning.message() );

        LintFilesResponse warningsAllowed = service.lintFiles( projectName, both, "WARNING", null, null );
        assertEquals( 2, warningsAllowed.totalProblems() );
        assertEquals( 1, warningsAllowed.warningCount() );
        assertEquals( 1, warningsAllowed.files().get( 1 ).problems().size() );

        LintFilesResponse errorsOnly = service.lintFiles( projectName, both, "ERROR", null, null );
        assertEquals( 1, errorsOnly.totalProblems() );
        assertEquals( 1, errorsOnly.errorCount() );
        assertEquals( 0, errorsOnly.warningCount() );
        assertEquals( 0, errorsOnly.infoCount() );
        assertTrue( errorsOnly.complete() );
        assertEquals( 1, errorsOnly.files().get( 0 ).problems().size() );
        assertTrue( errorsOnly.files().get( 1 ).analyzed() );
        assertTrue( errorsOnly.files().get( 1 ).problems().isEmpty(),
                "the warning is below minSeverity=ERROR" );

        LintFilesResponse invalid = service.lintFiles( projectName, both, "FATAL", null, null );
        assertFalse( invalid.complete() );
        assertTrue( invalid.files().isEmpty() );
        assertEquals( 1, invalid.diagnostics().size() );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, invalid.diagnostics().get( 0 ).code() );
    }

    @Test
    public void problemsAreSortedByLineThenColumn() throws Exception
    {
        createFile( "src/com/example/Ordered.java", ORDERED_SOURCE );

        LintFilesResponse response = service.lintFiles( projectName, "src/com/example/Ordered.java", "ERROR", null,
                null );

        assertEquals( 3, response.totalProblems(), response.toString() );
        List<LintFilesResponse.Problem> problems = response.files().get( 0 ).problems();
        assertEquals( 3, problems.size() );
        assertEquals( 5, problems.get( 0 ).line() );
        assertEquals( 6, problems.get( 1 ).line() );
        assertEquals( 6, problems.get( 2 ).line() );
        int firstColumn = "        System.out.println(".length() + 1;
        assertEquals( firstColumn, problems.get( 1 ).column() );
        assertEquals( firstColumn + "firstOnLine + ".length(), problems.get( 2 ).column(),
                "problems on the same line are ordered by column" );
    }

    @Test
    public void maxProblemsPerFileTruncatesWhileTotalsCountBeforeTruncation() throws Exception
    {
        createFile( "src/com/example/Many.java", MANY_SOURCE );

        LintFilesResponse limited = service.lintFiles( projectName, "src/com/example/Many.java", null, "2", null );

        assertTrue( limited.diagnostics().isEmpty(), limited.toString() );
        assertEquals( 3, limited.totalProblems(), "totals count every matching problem before truncation" );
        assertEquals( 3, limited.errorCount() );
        LintFilesResponse.FileResult result = limited.files().get( 0 );
        assertTrue( result.analyzed() );
        assertTrue( result.truncated() );
        assertEquals( 2, result.problems().size() );
        assertEquals( 5, result.problems().get( 0 ).line() );
        assertEquals( 6, result.problems().get( 1 ).line() );

        LintFilesResponse full = service.lintFiles( projectName, "src/com/example/Many.java", null, null, null );
        assertFalse( full.files().get( 0 ).truncated() );
        assertEquals( 3, full.files().get( 0 ).problems().size() );
        assertEquals( 7, full.files().get( 0 ).problems().get( 2 ).line() );

        LintFilesResponse capped = service.lintFiles( projectName, "src/com/example/Many.java", null, "9999", null );
        assertEquals( 3, capped.files().get( 0 ).problems().size(),
                "a request above the server cap is clamped, not rejected" );
        assertEquals( 500, CodeAnalysisService.MAX_PROBLEMS_PER_FILE );

        for ( String invalidLimit : List.of( "0", "many" ) )
        {
            LintFilesResponse invalid = service.lintFiles( projectName, "src/com/example/Many.java", null,
                    invalidLimit, null );
            assertTrue( invalid.files().isEmpty() );
            assertEquals( DiagnosticCode.VALIDATION_ERROR, invalid.diagnostics().get( 0 ).code() );
        }
    }

    @Test
    public void skippedFilesDoNotHideTheOtherFilesResults() throws Exception
    {
        createFile( "src/com/example/Broken.java", ERROR_SOURCE );
        createFile( "notes.txt", "not java\n" );

        LintFilesResponse response = service.lintFiles( projectName,
                "src/com/example/Broken.java,src/com/example/Missing.java,notes.txt,../Outside.java,/outside.java",
                null, null, null );

        assertTrue( response.diagnostics().isEmpty(), "per-file skips are not a call failure: " + response );
        assertEquals( 5, response.files().size() );
        LintFilesResponse.FileResult broken = response.files().get( 0 );
        assertTrue( broken.analyzed() );
        assertEquals( 1, broken.problems().size() );

        LintFilesResponse.FileResult missing = response.files().get( 1 );
        assertFalse( missing.analyzed() );
        assertFalse( missing.timedOut() );
        assertEquals( SkipReason.FILE_NOT_FOUND, missing.skippedReason() );
        assertEquals( "src/com/example/Missing.java", missing.filePath() );
        assertTrue( missing.problems().isEmpty() );

        LintFilesResponse.FileResult notJava = response.files().get( 2 );
        assertFalse( notJava.analyzed() );
        assertEquals( SkipReason.NOT_JAVA_FILE, notJava.skippedReason() );

        LintFilesResponse.FileResult escaping = response.files().get( 3 );
        assertFalse( escaping.analyzed() );
        assertEquals( SkipReason.PATH_OUTSIDE_PROJECT, escaping.skippedReason() );
        assertEquals( "../Outside.java", escaping.filePath() );

        LintFilesResponse.FileResult absolute = response.files().get( 4 );
        assertFalse( absolute.analyzed() );
        assertEquals( SkipReason.PATH_OUTSIDE_PROJECT, absolute.skippedReason() );

        assertFalse( response.complete(), "a skipped file means not every requested file was analyzed" );
        assertEquals( 1, response.totalProblems() );
        assertEquals( 1, response.errorCount() );
    }

    @Test
    public void aJavaFileInANonJavaProjectIsSkippedAsNotInAJavaProject() throws Exception
    {
        IProject plain = ResourcesPlugin.getWorkspace().getRoot().getProject( PROJECT_PREFIX + "_plain_" + UUID.randomUUID() );
        IProjectDescription description = plain.getWorkspace().newProjectDescription( plain.getName() );
        plain.create( description, monitor );
        plain.open( monitor );
        extraProjects.add( plain );
        IFile file = plain.getFile( "Sample.java" );
        file.create( new ByteArrayInputStream( "class Sample {}\n".getBytes( StandardCharsets.UTF_8 ) ), true,
                monitor );

        LintFilesResponse response = service.lintFiles( plain.getName(), "Sample.java", null, null, null );

        assertTrue( response.diagnostics().isEmpty(), response.toString() );
        assertEquals( 1, response.files().size() );
        LintFilesResponse.FileResult result = response.files().get( 0 );
        assertFalse( result.analyzed() );
        assertFalse( result.timedOut() );
        assertEquals( SkipReason.NOT_IN_JAVA_PROJECT, result.skippedReason() );
        assertFalse( response.complete() );
    }

    @Test
    public void aZeroTimeoutMarksEveryFileTimedOut() throws Exception
    {
        createFile( "src/com/example/Broken.java", ERROR_SOURCE );
        createFile( "src/com/example/Clean.java", cleanSource( "Clean" ) );

        LintFilesResponse response = service.lintFiles( projectName,
                "src/com/example/Broken.java,src/com/example/Clean.java", null, null, "0" );

        assertTrue( response.diagnostics().isEmpty(), response.toString() );
        assertFalse( response.complete() );
        assertEquals( 2, response.files().size() );
        for ( LintFilesResponse.FileResult result : response.files() )
        {
            assertFalse( result.analyzed() );
            assertTrue( result.timedOut() );
            assertNull( result.skippedReason() );
            assertFalse( result.truncated() );
            assertTrue( result.problems().isEmpty() );
        }
        assertEquals( 0, response.totalProblems() );
        assertEquals( 0, response.errorCount() );
    }

    @Test
    public void unsavedEditorChangesDoNotLeakAndTheNextSaveDoes() throws Exception
    {
        IFile file = createFile( "src/com/example/Edited.java", cleanSource( "Edited" ) );
        IEditorPart editor = ui( () -> IDE.openEditor( page(), file, true ) );
        try
        {
            String dirtySource = "package com.example;\n\n"
                    + "public class Edited {\n"
                    + "    void run() {\n"
                    + "        System.out.println(missingInEditor);\n"
                    + "    }\n"
                    + "}\n";
            ui( () ->
            {
                ITextEditor text = (ITextEditor) editor;
                IDocument document = text.getDocumentProvider().getDocument( text.getEditorInput() );
                document.replace( 0, document.getLength(), dirtySource );
            } );
            assertTrue( ui( editor::isDirty ), "the editor holds unsaved changes" );

            LintFilesResponse unsaved = service.lintFiles( projectName, "src/com/example/Edited.java", null, null,
                    null );
            assertEquals( 1, unsaved.files().size() );
            assertTrue( unsaved.files().get( 0 ).analyzed() );
            assertTrue( unsaved.files().get( 0 ).problems().isEmpty(),
                    "the unsaved editor buffer must not leak into the result: " + unsaved );

            ui( () -> editor.doSave( monitor ) );
            assertFalse( ui( editor::isDirty ), "the editor saved its changes" );

            LintFilesResponse saved = service.lintFiles( projectName, "src/com/example/Edited.java", null, null,
                    null );
            assertEquals( 1, saved.files().get( 0 ).problems().size(), saved.toString() );
            LintFilesResponse.Problem problem = saved.files().get( 0 ).problems().get( 0 );
            assertEquals( CompilationProblemsResponse.Severity.ERROR, problem.severity() );
            assertEquals( 5, problem.line() );
            assertTrue( problem.message().contains( "missingInEditor" ), problem.message() );
        }
        finally
        {
            closeAllEditors();
        }
    }

    @Test
    public void callLevelFailuresAreCodedDiagnostics() throws Exception
    {
        createFile( "src/com/example/Clean.java", cleanSource( "Clean" ) );

        LintFilesResponse unknown = service.lintFiles( "NoSuchProject_" + UUID.randomUUID(), "src/A.java", null,
                null, null );
        assertEquals( DiagnosticCode.PROJECT_NOT_FOUND, unknown.diagnostics().get( 0 ).code() );
        assertTrue( unknown.files().isEmpty() );
        assertFalse( unknown.complete() );

        for ( String badPaths : new String[] { null, "  , ", ",," } )
        {
            LintFilesResponse response = service.lintFiles( projectName, badPaths, null, null, null );
            assertTrue( response.files().isEmpty() );
            assertEquals( DiagnosticCode.VALIDATION_ERROR, response.diagnostics().get( 0 ).code() );
        }
        LintFilesResponse blankProject = service.lintFiles( " ", "src/com/example/Clean.java", null, null, null );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, blankProject.diagnostics().get( 0 ).code() );

        LintFilesResponse badTimeout = service.lintFiles( projectName, "src/com/example/Clean.java", null, null,
                "-1" );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, badTimeout.diagnostics().get( 0 ).code() );
        LintFilesResponse badTimeoutText = service.lintFiles( projectName, "src/com/example/Clean.java", null, null,
                "soon" );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, badTimeoutText.diagnostics().get( 0 ).code() );

        project.close( monitor );
        try
        {
            LintFilesResponse closed = service.lintFiles( projectName, "src/com/example/Clean.java", null, null,
                    null );
            assertTrue( closed.files().isEmpty() );
            assertFalse( closed.complete() );
            assertEquals( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE, closed.diagnostics().get( 0 ).code() );
            assertTrue( closed.diagnostics().get( 0 ).message().contains( "closed" ),
                    closed.diagnostics().get( 0 ).message() );
        }
        finally
        {
            project.open( monitor );
        }
    }

    @Test
    public void toolAnnotationsAndForwardingMatchTheService() throws Exception
    {
        Method method = EclipseIntegrationsMcpServer.class.getMethod( "lintFiles", String.class, String.class,
                String.class, String.class, String.class );
        Tool tool = method.getAnnotation( Tool.class );
        assertNotNull( tool );
        assertEquals( "lintFiles", tool.name() );
        assertEquals( "object", tool.type() );
        assertEquals( LintFilesResponse.class, tool.outputType() );
        assertTrue( tool.longExecution() );
        assertTrue( tool.confirm().isBlank() );
        assertTrue( tool.inlineWaitParam().isBlank(), "timeout is the call's deadline, not the inline wait" );
        assertTrue( tool.description().contains( "saved content" ), tool.description() );
        assertTrue( tool.description().contains( "unsaved changes do not leak in" ), tool.description() );
        assertEquals( List.of( "projectName", "paths", "minSeverity", "maxProblemsPerFile", "timeout" ),
                Arrays.stream( method.getParameters() ).map( p -> p.getAnnotation( ToolParam.class ) )
                        .map( ToolParam::name ).toList() );
        assertArrayEquals( new String[] { "string", "string", "string", "integer", "integer" },
                Arrays.stream( method.getParameters() ).map( p -> p.getAnnotation( ToolParam.class ) )
                        .map( ToolParam::type ).toArray( String[]::new ) );
        assertEquals( List.of( true, true, false, false, false ),
                Arrays.stream( method.getParameters() ).map( p -> p.getAnnotation( ToolParam.class ).required() )
                        .toList() );

        RecordingCodeAnalysisService recording = new RecordingCodeAnalysisService();
        EclipseIntegrationsMcpServer server = new EclipseIntegrationsMcpServer();
        Field field = EclipseIntegrationsMcpServer.class.getDeclaredField( "codeAnalysisService" );
        field.setAccessible( true );
        field.set( server, recording );

        LintFilesResponse forwarded = server.lintFiles( "P", "src/A.java,src/B.java", "ERROR", "7", "5" );
        assertSame( recording.response, forwarded );
        assertEquals( "P", recording.projectName );
        assertEquals( "src/A.java,src/B.java", recording.paths );
        assertEquals( "ERROR", recording.minSeverity );
        assertEquals( "7", recording.maxProblemsPerFile );
        assertEquals( "5", recording.timeout );
    }

    // ---- fixture helpers -------------------------------------------------

    private static String cleanSource( String className )
    {
        return "package com.example;\n\n"
                + "public class " + className + " {\n"
                + "    int value() {\n"
                + "        return 1;\n"
                + "    }\n"
                + "}\n";
    }

    private IFile createFile( String path, String content ) throws CoreException
    {
        int lastSlash = path.lastIndexOf( '/' );
        if ( lastSlash > 0 )
        {
            IFolder parent = project.getFolder( path.substring( 0, lastSlash ) );
            if ( !parent.exists() )
            {
                parent.create( IResource.NONE, true, monitor );
            }
        }
        IFile file = project.getFile( path );
        ByteArrayInputStream source = new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) );
        if ( file.exists() )
        {
            file.setContents( source, true, true, monitor );
        }
        else
        {
            file.create( source, true, monitor );
        }
        return file;
    }

    private void deleteProject( IProject target ) throws Exception
    {
        if ( target == null || !target.exists() )
        {
            return;
        }
        if ( target.isOpen() )
        {
            target.close( monitor );
        }
        for ( int attempt = 0; attempt < 10; attempt++ )
        {
            try
            {
                target.delete( true, true, monitor );
                return;
            }
            catch ( CoreException e )
            {
                if ( attempt == 9 )
                {
                    target.delete( false, true, monitor );
                    return;
                }
                Thread.sleep( 500 );
            }
        }
    }

    private static IWorkbenchPage page()
    {
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
    }

    private static void closeAllEditors()
    {
        Display display = PlatformUI.getWorkbench().getDisplay();
        if ( display == null || display.isDisposed() )
        {
            return;
        }
        display.syncExec( () ->
        {
            IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
            if ( window != null && window.getActivePage() != null )
            {
                window.getActivePage().closeAllEditors( false );
            }
        } );
    }

    private interface UiRunnable
    {
        void run() throws Exception;
    }

    private static void ui( UiRunnable runnable )
    {
        ui( () ->
        {
            runnable.run();
            return null;
        } );
    }

    private static <T> T ui( Callable<T> callable )
    {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Exception> failure = new AtomicReference<>();
        Display.getDefault().syncExec( () ->
        {
            try
            {
                result.set( callable.call() );
            }
            catch ( Exception e )
            {
                failure.set( e );
            }
        } );
        if ( failure.get() != null )
        {
            throw new IllegalStateException( failure.get() );
        }
        return result.get();
    }

    private static final class RecordingCodeAnalysisService extends CodeAnalysisService
    {
        private String projectName;

        private String paths;

        private String minSeverity;

        private String maxProblemsPerFile;

        private String timeout;

        private final LintFilesResponse response = LintFilesResponse.of( "P",
                List.of( new LintFilesResponse.FileResult( "src/A.java", true, false, null, false, List.of() ) ),
                0, 0, 0, 0 );

        @Override
        public LintFilesResponse lintFiles( String projectName, String paths, String minSeverity,
                String maxProblemsPerFile, String timeout )
        {
            this.projectName = projectName;
            this.paths = paths;
            this.minSeverity = minSeverity;
            this.maxProblemsPerFile = maxProblemsPerFile;
            this.timeout = timeout;
            return response;
        }
    }
}
