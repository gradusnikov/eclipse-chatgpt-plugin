
package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.texteditor.ITextEditor;

import com.github.gradusnikov.eclipse.assistai.mcp.results.Diagnostic;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.OpenFileResponse;
import com.github.gradusnikov.eclipse.assistai.resources.ContentRange;
import com.github.gradusnikov.eclipse.assistai.resources.ResourceDescriptor;
import com.github.gradusnikov.eclipse.assistai.resources.ResourceReadResult;
import com.github.gradusnikov.eclipse.assistai.resources.ResourceVersion;
import com.github.gradusnikov.eclipse.assistai.resources.SourceOrigin;
import com.github.gradusnikov.eclipse.assistai.services.AiIgnoreService;
import com.github.gradusnikov.eclipse.assistai.tools.ResourceUtilities;
import com.github.gradusnikov.eclipse.assistai.tools.UISynchronizeCallable;

import jakarta.inject.Inject;



/**
 * Service interface for editor-related operations including
 * retrieving the current file and selection.
 */
@Creatable
public class EditorService 
{
    @Inject
    ILog logger;
    
    @Inject
    UISynchronizeCallable uiSync;
    
    @Inject
    AiIgnoreService aiIgnoreService;
    
    /** Shows files as the editor preferences ask; shared by every instance. */
    McpEditors editors = McpEditors.shared();

    public Optional<IFile> getCurrentlyOpenedFile()
    {
        return getActiveEditor().map( IEditorPart::getEditorInput )
                         .filter( editorInput -> editorInput instanceof IFileEditorInput )
                         .map( IFileEditorInput.class::cast )
                         .map( IFileEditorInput::getFile )
                         .filter( Predicate.not( aiIgnoreService::isExcluded ) );
    }
    
    
    
    /**
     * Reads the file the user is currently looking at.
     * <p>
     * The content is exact. It used to be wrapped in a {@code # Currently Opened File}
     * heading and a {@code === PROJECT: … FILE: … ===} banner with every line
     * zero-padded and numbered, and that decorated text was what went into the
     * resource cache - so the same file cached from a chat attachment and cached from
     * here had two different shapes. The cache stores exact content now; the banner
     * only repeated the uri, name and version the &lt;resources&gt; element already
     * carries as attributes.
     * <p>
     * Having no editor open is a state of the workbench, not a failure of this call,
     * so it comes back as a FAILED result carrying a code rather than as an exception
     * or a string beginning with "Error:".
     */
    public ResourceReadResult readCurrentlyOpenedFile()
    {
        return uiSync.syncCall( () -> {
            Optional<IFile> opened = getCurrentlyOpenedFile();
            if ( opened.isEmpty() )
            {
                return ResourceReadResult.failed( null, null, Diagnostic.fatal(
                        DiagnosticCode.RESOURCE_NOT_FOUND,
                        "No workspace file is open in the active editor, or the open file is excluded"
                                + " from AI processing by .aiignore." ) );
            }

            IFile file = opened.get();
            try
            {
                List<String> lines = ResourceUtilities.readFileLines( file );
                StringBuilder content = new StringBuilder();
                for ( String line : lines )
                {
                    content.append( line ).append( "\n" );
                }

                return new ResourceReadResult(
                        ResourceReadResult.ReadStatus.OK,
                        ResourceDescriptor.fromWorkspaceFile( file, "getCurrentlyOpenedFile" ).uri().toString(),
                        file.getProject().getName(),
                        file.getProjectRelativePath().toString(),
                        ResourceUtilities.getLanguageForFile( file ),
                        ResourceVersion.of( file ),
                        new ContentRange( 1, 1, Math.max( 1, lines.size() ), 1 ),
                        lines.size(),
                        content.toString(),
                        SourceOrigin.WORKSPACE_SOURCE,
                        false,
                        false,
                        List.of(),
                        Diagnostic.none() );
            }
            catch ( IOException | CoreException e )
            {
                logger.error( "Could not read the open editor's file", e );
                return ResourceReadResult.failed( file.getProject().getName(),
                        file.getProjectRelativePath().toString(),
                        Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR, "Error reading file: " + e.getMessage() ) );
            }
        });
    }

    /**
     * Reads what the user has selected in the active editor.
     * <p>
     * A selection is a range read of the open file, so it is the same
     * {@link ResourceReadResult} its sibling {@link #readCurrentlyOpenedFile()}
     * returns, with {@code returnedRange} carrying the start and end - line
     * <em>and</em> column, which the old rendering could not express at all.
     * <p>
     * That field replaces the arithmetic that produced two off-by-one errors at once:
     * 1-based line numbers were handed to a formatter whose contract was 0-based and
     * which then printed {@code i + 1}, so the excerpt was shifted by one line and
     * labelled with numbers shifted by one again - and a selection touching the file's
     * last line made {@code to == lines.size()} and threw
     * {@code IllegalArgumentException("Illegal line range")} instead of returning
     * anything.
     * <p>
     * Having no editor open is a state of the workbench, and having nothing selected is
     * an ordinary answer: the first is a FAILED result carrying a code, the second an
     * OK result whose {@code returnedRange} is zero-width and whose content is empty.
     * Neither is an exception, which is what the caret case used to be.
     */
    public ResourceReadResult readEditorSelection()
    {
        return uiSync.syncCall( () -> {
            Optional<ITextEditor> activeTextEditor = getActiveTextEditor();
            if ( activeTextEditor.isEmpty() )
            {
                return ResourceReadResult.failed( null, null, Diagnostic.fatal(
                        DiagnosticCode.RESOURCE_NOT_FOUND,
                        "No text editor is active, so there is no selection to read." ) );
            }

            Optional<IFile> opened = getCurrentlyOpenedFile();
            if ( opened.isEmpty() )
            {
                return ResourceReadResult.failed( null, null, Diagnostic.fatal(
                        DiagnosticCode.RESOURCE_NOT_FOUND,
                        "No workspace file is open in the active editor, or the open file is excluded"
                                + " from AI processing by .aiignore." ) );
            }

            ITextEditor textEditor = activeTextEditor.get();
            IFile file = opened.get();
            IDocument document = textEditor.getDocumentProvider().getDocument( textEditor.getEditorInput() );
            ISelection selection = textEditor.getSelectionProvider().getSelection();

            if ( document == null || !( selection instanceof ITextSelection textSelection ) )
            {
                return ResourceReadResult.failed( file.getProject().getName(),
                        file.getProjectRelativePath().toString(), Diagnostic.fatal(
                                DiagnosticCode.RESOURCE_NOT_ACCESSIBLE,
                                "The active editor holds no text document or no text selection." ) );
            }

            try
            {
                // Clamped rather than trusted: an editor with nothing selected reports
                // offset -1, and the caret case must produce a zero-width range rather
                // than a BadLocationException.
                int offset = Math.min( Math.max( 0, textSelection.getOffset() ), document.getLength() );
                int length = Math.max( 0, Math.min( textSelection.getLength(), document.getLength() - offset ) );

                ContentRange range = ContentRange.of( document, offset, length );
                String selectedText = document.get( offset, length );
                int totalLines = document.getNumberOfLines();
                boolean wholeFile = length == document.getLength();

                return new ResourceReadResult(
                        wholeFile ? ResourceReadResult.ReadStatus.OK : ResourceReadResult.ReadStatus.PARTIAL,
                        ResourceDescriptor.fromWorkspaceFile( file, "getEditorSelection" ).uri().toString(),
                        file.getProject().getName(),
                        file.getProjectRelativePath().toString(),
                        ResourceUtilities.getLanguageForFile( file ),
                        ResourceVersion.of( file ),
                        range,
                        totalLines,
                        selectedText,
                        SourceOrigin.WORKSPACE_SOURCE,
                        false,
                        // The selection came back whole. "truncated" means less was
                        // returned than was asked for, not "this is a subset of the
                        // file" - status = PARTIAL already says that.
                        false,
                        List.of(),
                        Diagnostic.none() );
            }
            catch ( BadLocationException e )
            {
                logger.error( "Could not resolve the editor selection", e );
                return ResourceReadResult.failed( file.getProject().getName(),
                        file.getProjectRelativePath().toString(), Diagnostic.fatal(
                                DiagnosticCode.INVALID_RANGE,
                                "The editor selection does not resolve against the document: " + e.getMessage() ) );
            }
        } );
    }

    /**
     * Shows a workspace file in an editor, optionally at a 1-based line and column.
     * <p>
     * Validation happens first, in the style of the reading and editing tools, and
     * touches no editor: the project must exist and be open, the path must stay inside
     * it, name an existing file that is not excluded by {@code .aiignore}/{@code .noai},
     * and a requested line and column must address a position in the file. The show
     * itself runs on the UI thread through {@link McpEditors}, so the MCP editor
     * preferences decide whether an editor opens, count these editors against their
     * limit and say whether the shown editor is activated. Nothing is read back: the
     * result says what happened to the editor and where the caret was placed, not the
     * file's content.
     * <p>
     * The statuses are the outcomes a caller branches on: {@code OPENED} opened an
     * editor, {@code ALREADY_OPEN} found one showing the file, {@code NOT_OPENED} did
     * not show it because the policy opens none, and {@code FAILED} carries a coded
     * diagnostic.
     *
     * @param lineNumber 1-based line to reveal, or null to leave the position alone
     * @param column 1-based column on {@code lineNumber} to place the caret at, or
     *            null for the start of the line; requires {@code lineNumber}
     */
    public OpenFileResponse openFile( String projectName, String filePath, Integer lineNumber, Integer column )
    {
        if ( projectName == null || projectName.isBlank() )
        {
            return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                    Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR, "projectName is required." ) );
        }
        if ( filePath == null || filePath.isBlank() )
        {
            return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                    Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR, "filePath is required." ) );
        }
        if ( column != null && lineNumber == null )
        {
            return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                    Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                            "column is 1-based within lineNumber, so lineNumber is required as well." ) );
        }

        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject( projectName );
        if ( project == null || !project.exists() )
        {
            return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                    Diagnostic.fatal( DiagnosticCode.PROJECT_NOT_FOUND,
                            "Project '" + projectName + "' not found. Use listProjects to see the workspace." ) );
        }
        if ( !project.isOpen() )
        {
            return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                    Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE,
                            "Project '" + projectName + "' is closed. Call openProject on its directory first." ) );
        }

        String relativePath = projectRelativePath( filePath );
        if ( relativePath == null )
        {
            return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                    Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                            "filePath must be a path relative to project '" + projectName + "' that stays inside it: "
                                    + filePath ) );
        }
        IResource resource = project.findMember( relativePath );
        if ( resource == null || !resource.exists() )
        {
            return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                    Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_FOUND,
                            "File '" + filePath + "' does not exist in project '" + projectName + "'." ) );
        }
        if ( !( resource instanceof IFile file ) )
        {
            return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                    Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                            "'" + filePath + "' is not a file in project '" + projectName + "'." ) );
        }
        if ( aiIgnoreService.isExcluded( file ) )
        {
            return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                    Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE,
                            "'" + filePath + "' is excluded from AI processing by .aiignore." ) );
        }

        if ( lineNumber != null )
        {
            List<String> lines;
            try
            {
                lines = ResourceUtilities.readFileLines( file );
            }
            catch ( IOException | CoreException e )
            {
                logger.error( "Could not read '" + filePath + "' to validate the line and column", e );
                return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                        Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR, "Error reading file: " + e.getMessage() ) );
            }
            int lineCount = lines.size();
            if ( lineNumber < 1 || lineNumber > lineCount )
            {
                return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                        Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                                "Line " + lineNumber + " is outside '" + filePath + "', which has " + lineCount
                                        + " line(s)." ) );
            }
            if ( column != null )
            {
                int lineLength = lines.get( lineNumber - 1 ).length();
                if ( column < 1 || column > lineLength + 1 )
                {
                    return OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                            Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                                    "Column " + column + " is outside line " + lineNumber + " of '" + filePath
                                            + "', which has " + lineLength + " character(s), so columns 1 to "
                                            + ( lineLength + 1 ) + " address it." ) );
                }
            }
        }

        return showInEditor( file, projectName, filePath, lineNumber, column );
    }

    private OpenFileResponse showInEditor( IFile file, String projectName, String filePath, Integer lineNumber,
                                           Integer column )
    {
        int line = lineNumber == null ? 0 : lineNumber;
        // A UISynchronize whose display is gone returns without running the task;
        // the result is then this failure, never null.
        AtomicReference<OpenFileResponse> outcome = new AtomicReference<>( OpenFileResponse.failed(
                projectName, filePath, lineNumber, column,
                Diagnostic.fatal( DiagnosticCode.EDITOR_OPEN_FAILED,
                        "The workbench UI is not available, so the file could not be shown in an editor." ) ) );
        try
        {
            uiSync.syncExec( () -> {
                try
                {
                    McpEditors.Shown shown = editors.show( file, line );
                    if ( shown.visible() && lineNumber != null )
                    {
                        selectAndReveal( shown.editor(), lineNumber, column == null ? 1 : column );
                    }
                    OpenFileResponse.Status status = !shown.visible() ? OpenFileResponse.Status.NOT_OPENED
                            : shown.wasOpen() ? OpenFileResponse.Status.ALREADY_OPEN
                            : OpenFileResponse.Status.OPENED;
                    outcome.set( OpenFileResponse.of( status, projectName, filePath, lineNumber, column,
                            shown.visible() ) );
                }
                catch ( PartInitException e )
                {
                    logger.error( "Could not open an editor for '" + filePath + "'", e );
                    outcome.set( OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                            Diagnostic.fatal( DiagnosticCode.EDITOR_OPEN_FAILED,
                                    "The file could not be shown in an editor: " + e.getMessage() ) ) );
                }
            } );
        }
        catch ( RuntimeException e )
        {
            logger.error( "Could not show '" + filePath + "' in an editor", e );
            outcome.set( OpenFileResponse.failed( projectName, filePath, lineNumber, column,
                    Diagnostic.fatal( DiagnosticCode.EDITOR_OPEN_FAILED,
                            "The file could not be shown in an editor: " + e.getMessage() ) ) );
        }
        return outcome.get();
    }

    /**
     * Normalizes a file path relative to the project, or returns null when it is
     * absolute, drive-qualified or escapes the project - the same rules the launch
     * tools apply to a working directory.
     */
    private static String projectRelativePath( String filePath )
    {
        String inputPath = filePath.trim().replace( '\\', '/' );
        try
        {
            Path normalizedPath = Path.of( inputPath ).normalize();
            String normalized = normalizedPath.toString().replace( '\\', '/' );
            if ( inputPath.isBlank() || normalizedPath.isAbsolute() || normalizedPath.getRoot() != null
                    || normalized.isEmpty() || normalized.equals( ".." ) || normalized.startsWith( "../" )
                    || inputPath.matches( "^[A-Za-z]:.*" ) )
            {
                return null;
            }
            return normalized;
        }
        catch ( InvalidPathException e )
        {
            return null;
        }
    }

    /**
     * Places the caret at a 1-based line and column in a text editor. The line start
     * was already revealed by {@link McpEditors#show(IFile, int)}; a column the editor
     * document no longer holds leaves the caret there.
     */
    private static void selectAndReveal( IEditorPart editor, int line, int column )
    {
        // Only a text editor itself, as McpEditors.reveal: a multi-page editor is left on its page.
        if ( !( editor instanceof ITextEditor textEditor ) || textEditor.getDocumentProvider() == null )
        {
            return;
        }
        IDocument document = textEditor.getDocumentProvider().getDocument( textEditor.getEditorInput() );
        if ( document == null )
        {
            return;
        }
        try
        {
            textEditor.selectAndReveal( document.getLineOffset( line - 1 ) + column - 1, 0 );
        }
        catch ( BadLocationException e )
        {
            // The document changed after validation; the line start is still revealed.
        }
    }
    
    
    public Optional<IEditorPart> getActiveEditor()
    {
        return Optional.ofNullable( PlatformUI.getWorkbench() )
                       .map( IWorkbench::getActiveWorkbenchWindow )
                       .map( IWorkbenchWindow::getActivePage)
                       .map( IWorkbenchPage::getActiveEditor);
    }
    
    /**
     * Gets the code before the cursor in the currently active editor.
     * 
     * @return The code before the cursor, or empty string if not available
     */
    public String getCodeBeforeCursor()
    {
        return getActiveTextEditor()
                .map(editor -> {
                    IDocument document = editor.getDocumentProvider().getDocument(editor.getEditorInput());
                    ISelection selection = editor.getSelectionProvider().getSelection();
                    
                    if (document != null && selection instanceof ITextSelection)
                    {
                        ITextSelection textSelection = (ITextSelection) selection;
                        int offset = textSelection.getOffset();
                        
                        try
                        {
                            return document.get(0, offset);
                        }
                        catch (Exception e)
                        {
                            logger.error("Error getting code before cursor", e);
                        }
                    }
                    return "";
                })
                .orElse("");
    }
    
    /**
     * Gets the code after the cursor in the currently active editor.
     * 
     * @return The code after the cursor, or empty string if not available
     */
    public String getCodeAfterCursor()
    {
        return getActiveTextEditor()
                .map(editor -> {
                    IDocument document = editor.getDocumentProvider().getDocument(editor.getEditorInput());
                    ISelection selection = editor.getSelectionProvider().getSelection();
                    
                    if (document != null && selection instanceof ITextSelection)
                    {
                        ITextSelection textSelection = (ITextSelection) selection;
                        int offset = textSelection.getOffset();
                        int length = document.getLength();
                        
                        try
                        {
                            return document.get(offset, length - offset);
                        }
                        catch (Exception e)
                        {
                            logger.error("Error getting code after cursor", e);
                        }
                    }
                    return "";
                })
                .orElse("");
    }
    
    /**
     * Gets the current cursor line number (1-based).
     * 
     * @return The line number as a string, or empty string if not available
     */
    public String getCursorLine()
    {
        return getActiveTextEditor()
                .map(editor -> {
                    IDocument document = editor.getDocumentProvider().getDocument(editor.getEditorInput());
                    ISelection selection = editor.getSelectionProvider().getSelection();
                    
                    if (document != null && selection instanceof ITextSelection)
                    {
                        ITextSelection textSelection = (ITextSelection) selection;
                        try
                        {
                            // getLine() returns 0-based line number, so add 1
                            int line = document.getLineOfOffset(textSelection.getOffset()) + 1;
                            return String.valueOf(line);
                        }
                        catch (Exception e)
                        {
                            logger.error("Error getting cursor line", e);
                        }
                    }
                    return "";
                })
                .orElse("");
    }
    
    /**
     * Gets the current cursor column number (1-based).
     * 
     * @return The column number as a string, or empty string if not available
     */
    public String getCursorColumn()
    {
        return getActiveTextEditor()
                .map(editor -> {
                    IDocument document = editor.getDocumentProvider().getDocument(editor.getEditorInput());
                    ISelection selection = editor.getSelectionProvider().getSelection();
                    
                    if (document != null && selection instanceof ITextSelection)
                    {
                        ITextSelection textSelection = (ITextSelection) selection;
                        try
                        {
                            int offset = textSelection.getOffset();
                            int lineOffset = document.getLineInformationOfOffset(offset).getOffset();
                            // Column is 1-based
                            int column = offset - lineOffset + 1;
                            return String.valueOf(column);
                        }
                        catch (Exception e)
                        {
                            logger.error("Error getting cursor column", e);
                        }
                    }
                    return "";
                })
                .orElse("");
    }
    
    /**
     * Gets the active text editor.
     * 
     * @return Optional containing the active ITextEditor, or empty if not available
     */
    private Optional<ITextEditor> getActiveTextEditor()
    {
        return getActiveEditor()
                .flatMap( editor -> Adapters.of( editor, ITextEditor.class ) );
    }

}
