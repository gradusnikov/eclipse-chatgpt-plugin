package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.McpJson;
import com.github.gradusnikov.eclipse.assistai.mcp.McpOutputSchemas;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.OpenFileResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.SchemaTypes;
import com.github.gradusnikov.eclipse.assistai.mcp.servers.EclipseIntegrationsMcpServer;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;
import com.github.gradusnikov.eclipse.assistai.resources.ContentRange;
import com.github.gradusnikov.eclipse.assistai.resources.ResourceReadResult;
import com.github.gradusnikov.eclipse.assistai.services.AiIgnoreService;
import com.github.gradusnikov.eclipse.assistai.tools.UISynchronizeCallable;

/**
 * {@code openFile} against the real workbench: validation leaves every editor alone,
 * the MCP editor preferences decide whether an editor opens and how many stay, and a
 * requested line and column are revealed in the editor that shows the file.
 */
public class OpenFileServicePDETest
{
    private static final String     NOTES_PATH    = "src/notes.txt";
    private static final String     NOTES_CONTENT = "alpha\nbravo\ncharlie";

    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private String                    projectName;
    private IProject                  project;
    private EditorService             service;
    private AiIgnoreService           aiIgnoreService;
    private IPreferenceStore          store;

    @BeforeEach
    public void beforeEach() throws CoreException
    {
        Assumptions.assumeTrue( PlatformUI.isWorkbenchRunning(), "openFile shows editors in a workbench" );
        store = Activator.getDefault().getPreferenceStore();
        resetEditorPreferences();
        ui( () -> page().closeAllEditors( false ) );

        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        projectName = "OpenFileTest_" + UUID.randomUUID();
        project = root.getProject( projectName );
        project.create( root.getWorkspace().newProjectDescription( projectName ), monitor );
        project.open( monitor );
        write( NOTES_PATH, NOTES_CONTENT );

        IEclipseContext context = EclipseContextFactory.create();
        context.set( ILog.class, Activator.getDefault().getLog() );
        context.set( UISynchronize.class, new UISynchronize()
        {
            @Override
            public void syncExec( Runnable runnable )
            {
                Display.getDefault().syncExec( runnable );
            }

            @Override
            public void asyncExec( Runnable runnable )
            {
                Display.getDefault().asyncExec( runnable );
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

            @Override
            protected boolean isUIThread( Thread thread )
            {
                return Display.getDefault().getThread() == thread;
            }
        } );
        aiIgnoreService = ContextInjectionFactory.make( AiIgnoreService.class, context );
        context.set( AiIgnoreService.class, aiIgnoreService );
        context.set( UISynchronizeCallable.class, ContextInjectionFactory.make( UISynchronizeCallable.class, context ) );
        service = ContextInjectionFactory.make( EditorService.class, context );
        // Its own instance per test; the marks it reads live on the editors, which every test closes.
        service.editors = new McpEditors( McpEditorSettings::fromPreferences );
    }

    @AfterEach
    public void afterEach() throws CoreException
    {
        if ( store == null )
        {
            return;
        }
        resetEditorPreferences();
        ui( () -> page().closeAllEditors( false ) );
        if ( aiIgnoreService != null )
        {
            aiIgnoreService.dispose();
        }
        if ( project != null && project.exists() )
        {
            project.delete( true, true, monitor );
        }
    }

    // ---- validation ------------------------------------------------------

    @Test
    public void anUnknownProjectIsProjectNotFoundAndOpensNothing() throws Exception
    {
        OpenFileResponse response = service.openFile( "NoSuchOpenFileProject", NOTES_PATH, null, null );

        assertEquals( OpenFileResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.PROJECT_NOT_FOUND, response.diagnostics().get( 0 ).code() );
        assertFalse( response.visible() );
        assertNull( response.lineNumber() );
        assertNull( response.column() );
        assertEquals( 0, openEditorCount() );
    }

    @Test
    public void aClosedProjectIsResourceNotAccessibleAndOpensNothing() throws Exception
    {
        project.close( monitor );
        try
        {
            OpenFileResponse response = service.openFile( projectName, NOTES_PATH, null, null );

            assertEquals( OpenFileResponse.Status.FAILED, response.status(), response.toString() );
            assertEquals( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE, response.diagnostics().get( 0 ).code() );
            assertFalse( response.visible() );
        }
        finally
        {
            project.open( monitor );
        }
        assertEquals( 0, openEditorCount() );
    }

    @Test
    public void aMissingFileIsResourceNotFoundAndAFolderIsValidationError() throws Exception
    {
        OpenFileResponse missing = service.openFile( projectName, "src/missing.txt", null, null );
        OpenFileResponse folder = service.openFile( projectName, "src", null, null );

        assertEquals( OpenFileResponse.Status.FAILED, missing.status(), missing.toString() );
        assertEquals( DiagnosticCode.RESOURCE_NOT_FOUND, missing.diagnostics().get( 0 ).code() );
        assertEquals( OpenFileResponse.Status.FAILED, folder.status(), folder.toString() );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, folder.diagnostics().get( 0 ).code() );
        assertFalse( missing.visible() );
        assertFalse( folder.visible() );
        assertEquals( 0, openEditorCount() );
    }

    @Test
    public void absoluteAndEscapingPathsAreRefusedBeforeAnEditorIsTouched() throws Exception
    {
        for ( String path : new String[] { "/etc/passwd", "../outside.txt", "src/../../outside.txt",
                "C:/Windows/system.ini", "C:outside.txt", "..", ".", "" } )
        {
            OpenFileResponse response = service.openFile( projectName, path, null, null );

            assertEquals( OpenFileResponse.Status.FAILED, response.status(), "path=" + path );
            assertEquals( DiagnosticCode.VALIDATION_ERROR, response.diagnostics().get( 0 ).code(), "path=" + path );
            assertFalse( response.visible(), "path=" + path );
        }
        assertEquals( 0, openEditorCount() );
    }

    @Test
    public void aFileExcludedByAiIgnoreIsRefusedLikeTheReadingTools() throws Exception
    {
        write( ".aiignore", "src/secret.txt\n" );
        write( "src/secret.txt", "classified\n" );

        OpenFileResponse response = service.openFile( projectName, "src/secret.txt", null, null );

        assertEquals( OpenFileResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE, response.diagnostics().get( 0 ).code() );
        assertFalse( response.visible() );
        assertEquals( 0, openEditorCount() );
    }

    @Test
    public void aProjectExcludedByNoAiIsRefusedLikeTheReadingTools() throws Exception
    {
        write( ".noai", "" );

        OpenFileResponse response = service.openFile( projectName, NOTES_PATH, null, null );

        assertEquals( OpenFileResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE, response.diagnostics().get( 0 ).code() );
        assertFalse( response.visible() );
        assertEquals( 0, openEditorCount() );
    }

    @Test
    public void lineAndColumnOutsideTheFileAreValidationErrorsBeforeAnyEditor() throws Exception
    {
        List<OpenFileResponse> responses = List.of(
                service.openFile( projectName, NOTES_PATH, 0, null ),
                service.openFile( projectName, NOTES_PATH, 4, null ),
                service.openFile( projectName, NOTES_PATH, 2, 0 ),
                // "bravo" has five characters; columns 1 to 6 address it.
                service.openFile( projectName, NOTES_PATH, 2, 7 ),
                service.openFile( projectName, NOTES_PATH, null, 2 ) );

        for ( OpenFileResponse response : responses )
        {
            assertEquals( OpenFileResponse.Status.FAILED, response.status(), response.toString() );
            assertEquals( DiagnosticCode.VALIDATION_ERROR, response.diagnostics().get( 0 ).code(),
                    response.toString() );
            assertFalse( response.visible(), response.toString() );
        }
        assertEquals( Integer.valueOf( 4 ), responses.get( 1 ).lineNumber(), "the rejected line is echoed" );
        assertEquals( Integer.valueOf( 7 ), responses.get( 3 ).column(), "the rejected column is echoed" );
        assertNull( responses.get( 4 ).lineNumber() );
        assertEquals( Integer.valueOf( 2 ), responses.get( 4 ).column() );
        assertEquals( 0, openEditorCount() );
    }

    // ---- default policy --------------------------------------------------

    @Test
    public void defaultPolicyOpensTheFileOnceAndThenReportsItAlreadyOpen() throws Exception
    {
        OpenFileResponse first = service.openFile( projectName, NOTES_PATH, null, null );

        assertEquals( OpenFileResponse.Status.OPENED, first.status(), first.toString() );
        assertTrue( first.visible() );
        assertEquals( projectName, first.projectName() );
        assertEquals( NOTES_PATH, first.filePath() );
        assertNull( first.lineNumber() );
        assertNull( first.column() );
        assertTrue( first.diagnostics().isEmpty() );
        IEditorPart editor = editorOf( project.getFile( NOTES_PATH ) );
        assertNotNull( editor );
        assertSame( editor, ui( () -> page().getActiveEditor() ),
                "default bring-to-front activates the opened editor" );
        assertEquals( 1, openEditorCount() );

        OpenFileResponse second = service.openFile( projectName, NOTES_PATH, null, null );

        assertEquals( OpenFileResponse.Status.ALREADY_OPEN, second.status(), second.toString() );
        assertTrue( second.visible() );
        assertSame( editor, editorOf( project.getFile( NOTES_PATH ) ) );
        assertEquals( 1, openEditorCount(), "no second editor was opened" );
    }

    @Test
    public void aLineIsRevealedAtItsStartAndAColumnPlacesTheCaretOnIt()
    {
        OpenFileResponse atLine = service.openFile( projectName, NOTES_PATH, 2, null );

        assertEquals( OpenFileResponse.Status.OPENED, atLine.status(), atLine.toString() );
        assertEquals( Integer.valueOf( 2 ), atLine.lineNumber() );
        assertNull( atLine.column() );
        assertEquals( new ContentRange( 2, 1, 2, 1 ), selectionRange(),
                "a line without a column reveals its first column" );

        OpenFileResponse atColumn = service.openFile( projectName, NOTES_PATH, 2, 3 );

        assertEquals( OpenFileResponse.Status.ALREADY_OPEN, atColumn.status(), atColumn.toString() );
        assertEquals( Integer.valueOf( 3 ), atColumn.column() );
        ResourceReadResult selection = service.readEditorSelection();
        assertEquals( new ContentRange( 2, 3, 2, 3 ), selection.returnedRange() );
        assertEquals( "", selection.content(), "a caret is zero width" );

        OpenFileResponse atEnd = service.openFile( projectName, NOTES_PATH, 2, 6 );

        assertEquals( OpenFileResponse.Status.ALREADY_OPEN, atEnd.status(), atEnd.toString() );
        assertEquals( new ContentRange( 2, 6, 2, 6 ), selectionRange(),
                "column one past the last character is the end of the line" );
    }

    @Test
    public void anAlreadyOpenFileStillRevealsTheRequestedLineAndColumn() throws Exception
    {
        IFile file = project.getFile( NOTES_PATH );
        ui( () -> IDE.openEditor( page(), file, "org.eclipse.ui.DefaultTextEditor", true ) );

        OpenFileResponse response = service.openFile( projectName, NOTES_PATH, 3, 4 );

        assertEquals( OpenFileResponse.Status.ALREADY_OPEN, response.status(), response.toString() );
        assertTrue( response.visible() );
        assertEquals( new ContentRange( 3, 4, 3, 4 ), selectionRange() );
    }

    @Test
    public void aSyncExecThatNeverRunsTheTaskStillReturnsACodedFailure() throws Exception
    {
        UISynchronizeCallable skipped = new UISynchronizeCallable();
        skipped.uiSync = new UISynchronize()
        {
            @Override
            public void syncExec( Runnable runnable )
            {
                // DisplayUISynchronize returns without running when the display is null or disposed.
            }

            @Override
            public void asyncExec( Runnable runnable )
            {
            }

            @Override
            protected void showBusyWhile( Runnable runnable )
            {
            }

            @Override
            protected boolean dispatchEvents()
            {
                return false;
            }

            @Override
            protected boolean isUIThread( Thread thread )
            {
                return false;
            }
        };
        service.uiSync = skipped;

        OpenFileResponse response = service.openFile( projectName, NOTES_PATH, null, null );

        assertNotNull( response, "a skipped UI dispatch must still return the declared response" );
        assertEquals( OpenFileResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.EDITOR_OPEN_FAILED, response.diagnostics().get( 0 ).code() );
        assertFalse( response.visible() );
        assertEquals( 0, openEditorCount() );
    }

    // ---- ONLY_IF_ALREADY_OPEN --------------------------------------------

    @Test
    public void onlyIfAlreadyOpenDoesNotOpenAClosedFile() throws Exception
    {
        setPolicy( McpEditorPolicy.ONLY_IF_ALREADY_OPEN );

        OpenFileResponse response = service.openFile( projectName, NOTES_PATH, 2, 2 );

        assertEquals( OpenFileResponse.Status.NOT_OPENED, response.status(), response.toString() );
        assertFalse( response.visible() );
        assertTrue( response.diagnostics().isEmpty(), "the policy refusing is not a failure" );
        assertEquals( Integer.valueOf( 2 ), response.lineNumber(), "the requested position still echoes" );
        assertEquals( Integer.valueOf( 2 ), response.column() );
        assertEquals( 0, openEditorCount() );
    }

    @Test
    public void onlyIfAlreadyOpenStillRevealsInAnOpenEditor() throws Exception
    {
        setPolicy( McpEditorPolicy.ONLY_IF_ALREADY_OPEN );
        IFile file = project.getFile( NOTES_PATH );
        IEditorPart editor = ui( () -> IDE.openEditor( page(), file, "org.eclipse.ui.DefaultTextEditor", true ) );
        ui( () -> ( (ITextEditor) editor ).selectAndReveal( 0, 0 ) );

        OpenFileResponse response = service.openFile( projectName, NOTES_PATH, 2, 4 );

        assertEquals( OpenFileResponse.Status.ALREADY_OPEN, response.status(), response.toString() );
        assertTrue( response.visible() );
        assertSame( editor, editorOf( file ) );
        assertEquals( new ContentRange( 2, 4, 2, 4 ), selectionRange() );
    }

    // ---- KEEP_AT_MOST_N --------------------------------------------------

    @Test
    public void keepAtMostCountsTheEditorsOpenFileOpens() throws Exception
    {
        setKeepAtMost( 2 );
        IFile one = write( "one.txt", "one\n" );
        IFile two = write( "two.txt", "two\n" );
        IFile three = write( "three.txt", "three\n" );

        assertEquals( OpenFileResponse.Status.OPENED,
                service.openFile( projectName, "one.txt", null, null ).status() );
        assertEquals( OpenFileResponse.Status.OPENED,
                service.openFile( projectName, "two.txt", null, null ).status() );
        assertEquals( OpenFileResponse.Status.OPENED,
                service.openFile( projectName, "three.txt", null, null ).status() );

        assertNull( editorOf( one ), "the oldest editor MCP opened is closed at the limit" );
        assertNotNull( editorOf( two ) );
        assertNotNull( editorOf( three ) );
        assertEquals( 2, ui( service.editors::trackedCount ) );
        assertEquals( 2, openEditorCount() );
    }

    // ---- tool surface ----------------------------------------------------

    @Test
    public void serverAdvertisesOpenFileWithItsParametersInOrder() throws Exception
    {
        Method method = EclipseIntegrationsMcpServer.class.getMethod( "openFile", String.class, String.class,
                String.class, String.class );
        Tool tool = method.getAnnotation( Tool.class );

        assertNotNull( tool );
        assertEquals( "openFile", tool.name() );
        assertEquals( "object", tool.type() );
        assertEquals( OpenFileResponse.class, tool.outputType() );
        assertFalse( tool.longExecution() );
        assertTrue( tool.confirm().isBlank() );
        assertTrue( tool.description().contains( "ONLY_IF_ALREADY_OPEN" ), tool.description() );
        assertTrue( tool.description().contains( "KEEP_AT_MOST_N" ), tool.description() );
        assertTrue( tool.description().contains( "bring-to-front" ), tool.description() );

        List<ToolParam> parameters = Arrays.stream( method.getParameters() )
                .filter( parameter -> parameter.isAnnotationPresent( ToolParam.class ) )
                .map( parameter -> parameter.getAnnotation( ToolParam.class ) ).toList();
        assertEquals( List.of( "projectName", "filePath", "lineNumber", "column" ),
                parameters.stream().map( ToolParam::name ).toList() );
        assertTrue( parameters.get( 0 ).required() );
        assertEquals( "string", parameters.get( 0 ).type() );
        assertTrue( parameters.get( 1 ).required() );
        assertEquals( "string", parameters.get( 1 ).type() );
        assertFalse( parameters.get( 2 ).required() );
        assertEquals( "integer", parameters.get( 2 ).type() );
        assertFalse( parameters.get( 3 ).required() );
        assertEquals( "integer", parameters.get( 3 ).type() );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    public void openFileResponseAdvertisesTheShapeItSerializes()
    {
        Map<String, Object> schema = McpOutputSchemas.forType( OpenFileResponse.class );
        Map<String, Object> properties = (Map<String, Object>) schema.get( "properties" );
        OpenFileResponse response = OpenFileResponse.of( OpenFileResponse.Status.OPENED, "P", "src/A.java", 2, 3,
                true );

        assertEquals( properties.keySet(), McpJson.toMap( response ).keySet() );
        assertTrue( properties.keySet().containsAll( List.of( "status", "projectName", "filePath", "lineNumber",
                "column", "visible", "diagnostics" ) ) );
        List<String> statuses = SchemaTypes.enumOf( properties.get( "status" ) );
        assertTrue( statuses.containsAll( List.of( "OPENED", "ALREADY_OPEN", "NOT_OPENED", "FAILED" ) ),
                statuses.toString() );
        assertEquals( List.of( "integer", "null" ),
                SchemaTypes.alternatives( (Map<String, Object>) properties.get( "lineNumber" ) ) );
        assertEquals( List.of( "integer", "null" ),
                SchemaTypes.alternatives( (Map<String, Object>) properties.get( "column" ) ) );
        assertEquals( "boolean", ( (Map<String, Object>) properties.get( "visible" ) ).get( "type" ) );
    }

    @Test
    public void serverForwardsOpenFileArgumentsToTheEditorService() throws Exception
    {
        EclipseIntegrationsMcpServer server = new EclipseIntegrationsMcpServer();
        List<Object> captured = new ArrayList<>();
        EditorService stub = new EditorService()
        {
            @Override
            public OpenFileResponse openFile( String projectName, String filePath, Integer lineNumber, Integer column )
            {
                captured.add( projectName );
                captured.add( filePath );
                captured.add( lineNumber );
                captured.add( column );
                return OpenFileResponse.of( OpenFileResponse.Status.OPENED, projectName, filePath, lineNumber,
                        column, true );
            }
        };
        Field field = EclipseIntegrationsMcpServer.class.getDeclaredField( "editorService" );
        field.setAccessible( true );
        field.set( server, stub );

        OpenFileResponse response = server.openFile( "P", "src/A.java", "12", "3" );
        assertEquals( List.of( "P", "src/A.java", 12, 3 ), captured );
        assertEquals( Integer.valueOf( 12 ), response.lineNumber() );
        assertEquals( Integer.valueOf( 3 ), response.column() );

        captured.clear();
        server.openFile( "P", "src/A.java", null, null );
        assertEquals( Arrays.asList( "P", "src/A.java", null, null ), captured,
                "omitted line and column reach the service as null" );

        captured.clear();
        server.openFile( "P", "src/A.java", "  ", "" );
        assertEquals( Arrays.asList( "P", "src/A.java", null, null ), captured,
                "blank line and column reach the service as null" );
    }

    // ---- helpers ---------------------------------------------------------

    private void resetEditorPreferences()
    {
        store.setToDefault( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_POLICY );
        store.setToDefault( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_KEEP_MAX );
        store.setToDefault( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_BRING_TO_FRONT );
    }

    private void setPolicy( McpEditorPolicy policy )
    {
        store.setValue( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_POLICY, policy.name() );
    }

    private void setKeepAtMost( int max )
    {
        setPolicy( McpEditorPolicy.KEEP_AT_MOST_N );
        store.setValue( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_KEEP_MAX, max );
    }

    private IFile write( String path, String content ) throws CoreException
    {
        IFile file = project.getFile( path );
        if ( file.getParent() instanceof IFolder folder && !folder.exists() )
        {
            folder.create( IResource.NONE, true, monitor );
        }
        file.create( new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) ), true, monitor );
        return file;
    }

    private ContentRange selectionRange()
    {
        return service.readEditorSelection().returnedRange();
    }

    private IEditorPart editorOf( IFile file ) throws Exception
    {
        return ui( () -> page().findEditor( new FileEditorInput( file ) ) );
    }

    private int openEditorCount() throws Exception
    {
        return ui( () -> page().getEditorReferences().length );
    }

    private static IWorkbenchPage page()
    {
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
    }

    private interface UiRunnable
    {
        void run() throws Exception;
    }

    private static void ui( UiRunnable runnable )
    {
        ui( () -> {
            runnable.run();
            return null;
        } );
    }

    private static <T> T ui( Callable<T> callable )
    {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Exception> failure = new AtomicReference<>();
        Display.getDefault().syncExec( () -> {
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
}
