package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.internal.WorkbenchPartReference;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.ITextEditor;

/**
 * Shows a file on an MCP tool's behalf - after an edit, or when
 * {@code EditorService.openFile} shows it - in the way the editor preferences ask for.
 * <p>
 * After an edit the edit is on disk before this runs, so the editor only shows the
 * change; {@code openFile} shows a file without editing it. Under
 * {@link McpEditorPolicy#KEEP_AT_MOST_N} this marks the editors it opened itself, and
 * closes the oldest of them once there are more than the limit. It never closes an
 * editor the user had open before this call, nor one the user changed (dirty) or pinned:
 * such an editor is handed back to the user and loses its mark.
 * <p>
 * The mark is the time of MCP's last show or edit of the editor, kept in the persisted
 * state of the editor's part in the workbench model. Eclipse saves that state with the
 * editors it restores at the next start, so the limit still applies to them after a
 * restart; and it goes away with the part when the editor is closed, whoever closes it.
 * <p>
 * Every method runs on the UI thread, inside the caller's {@code syncExec}.
 */
public class McpEditors
{
    private static final McpEditors SHARED = new McpEditors( McpEditorSettings::fromPreferences );

    /** The persisted-state key of the mark: the time of MCP's last show or edit of the editor, in milliseconds. */
    static final String MARK = "com.github.gradusnikov.eclipse.assistai.mcpEditorEditedAt";

    /** An editor this class opened, the page it lives on, and the time of its mark. */
    private record Tracked( IWorkbenchPage page, IEditorReference reference, long editedAt )
    {
    }

    /**
     * What showing a file did.
     *
     * @param editor  the editor showing the file, or null when none does
     * @param wasOpen whether that editor was already open before this call
     */
    public record Shown( IEditorPart editor, boolean wasOpen )
    {
        public static final Shown NONE = new Shown( null, false );

        /** @return whether an editor shows the file */
        public boolean visible()
        {
            return editor != null;
        }
    }

    private final Supplier<McpEditorSettings> settings;

    /**
     * @return the instance every editing service shares, so the limit counts the editors
     *         opened by all MCP servers together
     */
    public static McpEditors shared()
    {
        return SHARED;
    }

    /**
     * @param settings read at each use, so a preference change applies to the next edit
     */
    public McpEditors( Supplier<McpEditorSettings> settings )
    {
        this.settings = Objects.requireNonNull( settings );
    }

    /**
     * @return the current settings, or the defaults when none can be read
     */
    public McpEditorSettings settings()
    {
        McpEditorSettings current = null;
        try
        {
            current = settings.get();
        }
        catch ( RuntimeException e )
        {
            // A preference store that cannot be read must not fail an edit.
        }
        return current == null ? McpEditorSettings.defaults() : current;
    }

    /**
     * Shows a file on MCP's behalf and reveals a line in it, once. Called after an edit
     * and by {@code EditorService.openFile}, it opens an editor only when the policy
     * allows it, activates it only when bring-to-front is on, and applies the limit on
     * the editors MCP opened.
     *
     * @param file the file to show, edited or not
     * @param line the 1-based line to reveal; 0 or less reveals nothing
     * @return the editor showing the file, if any
     * @throws PartInitException when an editor cannot be opened
     */
    public Shown show( IFile file, int line ) throws PartInitException
    {
        IWorkbenchPage page = activePage();
        if ( page == null || file == null )
        {
            return Shown.NONE;
        }
        McpEditorSettings current = settings();

        // What is in front before this call; with bring-to-front off it stays there.
        IWorkbenchPart previousActive = page.getActivePart();
        IEditorPart previousTopEditor = page.getActiveEditor();
        IEditorPart editor = page.findEditor( new FileEditorInput( file ) );
        boolean wasOpen = editor != null;
        if ( editor == null )
        {
            if ( current.policy() == McpEditorPolicy.ONLY_IF_ALREADY_OPEN )
            {
                return Shown.NONE;
            }
            editor = IDE.openEditor( page, file, current.bringToFront() );
            if ( editor == null )
            {
                return Shown.NONE;
            }
            if ( !current.bringToFront() )
            {
                // Opened in the stack of the active editor, the new one takes the
                // activation all the same: give it back.
                restoreActivation( page, previousActive );
            }
        }
        else if ( current.bringToFront() )
        {
            page.activate( editor );
        }
        if ( current.bringToFront() )
        {
            editor.setFocus();
        }
        reveal( editor, line );
        if ( track( page, editor, wasOpen, current ) )
        {
            // Closing editors lets the workbench activate, and bring to top, whichever
            // editor it picks next: put back what this call means to leave in front.
            IWorkbenchPart intendedActive = current.bringToFront() ? editor : previousActive;
            IEditorPart intendedTop = current.bringToFront() ? editor : previousTopEditor;
            restoreFront( page, intendedActive, intendedTop );
            reassertFrontLater( page, editor, intendedActive, intendedTop );
        }
        return new Shown( editor, wasOpen );
    }

    /**
     * Checks the front once more after the events the close queued have run: in a
     * focused workbench window, focus moving out of a closed editor can activate another
     * editor after this call returns. Only an activation that landed on an editor MCP
     * opened is undone, so a part the user picked meanwhile is left alone.
     */
    private void reassertFrontLater( IWorkbenchPage page, IEditorPart shown, IWorkbenchPart intendedActive,
                                     IEditorPart intendedTop )
    {
        if ( page.getWorkbenchWindow() == null || page.getWorkbenchWindow().getShell() == null )
        {
            return;
        }
        page.getWorkbenchWindow().getShell().getDisplay().asyncExec( () -> {
            if ( page.getWorkbenchWindow().getShell() == null || page.getWorkbenchWindow().getShell().isDisposed() )
            {
                return;
            }
            IWorkbenchPart now = page.getActivePart();
            if ( now != intendedActive && now instanceof IEditorPart nowEditor && isMcpEditor( page, shown, nowEditor ) )
            {
                restoreFront( page, intendedActive, intendedTop );
            }
        } );
    }

    private boolean isMcpEditor( IWorkbenchPage page, IEditorPart shown, IEditorPart editor )
    {
        if ( editor == shown )
        {
            return true;
        }
        IWorkbenchPartReference reference = page.getReference( editor );
        return reference instanceof IEditorReference editorReference && markOf( editorReference ) != null;
    }

    /**
     * Puts a part back in front after editors were closed: the top editor first, so that
     * its tab is on top of its stack, then the active part, which may be a view.
     */
    private static void restoreFront( IWorkbenchPage page, IWorkbenchPart active, IEditorPart topEditor )
    {
        if ( topEditor != null && page.getActiveEditor() != topEditor && page.getReference( topEditor ) != null )
        {
            page.bringToTop( topEditor );
        }
        restoreActivation( page, active );
    }

    /**
     * Settles an editor that formatFile had to open and activate to run the editor's own
     * Format command. One it opened itself is closed again under
     * {@link McpEditorPolicy#ONLY_IF_ALREADY_OPEN}, or counted against the limit under
     * {@link McpEditorPolicy#KEEP_AT_MOST_N}; with bring-to-front off, the part that was
     * active before gets its activation back.
     *
     * @param page           the page the editor is on
     * @param editor         the editor the format ran in
     * @param wasOpen        whether the editor was open before the format
     * @param previousActive the part that was active before the format, or null
     */
    public void afterFormat( IWorkbenchPage page, IEditorPart editor, boolean wasOpen, IWorkbenchPart previousActive )
    {
        if ( page == null || editor == null )
        {
            return;
        }
        McpEditorSettings current = settings();
        if ( !wasOpen && current.policy() == McpEditorPolicy.ONLY_IF_ALREADY_OPEN && !editor.isDirty() )
        {
            page.closeEditor( editor, false );
        }
        else if ( !wasOpen && current.policy() == McpEditorPolicy.KEEP_AT_MOST_N )
        {
            // Not trimmed here: the reveal that follows the format counts it, and trims.
            asReference( page, editor ).ifPresent( this::mark );
        }
        if ( !current.bringToFront() && previousActive != editor )
        {
            restoreActivation( page, previousActive );
        }
    }

    private static void restoreActivation( IWorkbenchPage page, IWorkbenchPart previousActive )
    {
        if ( previousActive != null && page.getActivePart() != previousActive && page.getReference( previousActive ) != null )
        {
            page.activate( previousActive );
        }
    }

    /**
     * @return how many open editors carry MCP's mark; for tests
     */
    int trackedCount()
    {
        return tracked().size();
    }

    /** @return whether any editor was closed */
    private boolean track( IWorkbenchPage page, IEditorPart editor, boolean wasOpen, McpEditorSettings current )
    {
        if ( current.policy() != McpEditorPolicy.KEEP_AT_MOST_N )
        {
            return false;
        }
        Optional<IEditorReference> reference = asReference( page, editor );
        if ( reference.isEmpty() )
        {
            return false;
        }
        // A new editor gets its mark; one shown again gets a newer one, so it becomes
        // the newest. An editor the user had open stays theirs.
        if ( !wasOpen || markOf( reference.get() ) != null )
        {
            mark( reference.get() );
        }
        return trim( reference.get(), current.keepMax() );
    }

    /**
     * Closes the oldest marked editors until at most {@code keepMax} remain. The editor
     * just shown is never closed; a dirty or pinned one is handed back to the user.
     */
    private boolean trim( IEditorReference current, int keepMax )
    {
        boolean closed = false;
        List<Tracked> oldestFirst = tracked();
        int remaining = oldestFirst.size();
        for ( Tracked candidate : oldestFirst )
        {
            if ( remaining <= keepMax )
            {
                break;
            }
            IEditorReference reference = candidate.reference();
            if ( reference == current )
            {
                continue;
            }
            remaining--;
            if ( reference.isDirty() || isPinned( reference ) )
            {
                unmark( reference );
                continue;
            }
            closed |= candidate.page().closeEditors( new IEditorReference[] { reference }, false );
        }
        return closed;
    }

    /**
     * @return the open editors that carry MCP's mark, in every window, oldest first. An
     *         editor closed since, by the user or otherwise, is no longer among them: its
     *         part, and so its mark, is gone.
     */
    private static List<Tracked> tracked()
    {
        List<Tracked> tracked = new ArrayList<>();
        if ( !PlatformUI.isWorkbenchRunning() )
        {
            return tracked;
        }
        for ( IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows() )
        {
            for ( IWorkbenchPage page : window.getPages() )
            {
                for ( IEditorReference reference : page.getEditorReferences() )
                {
                    Long editedAt = markOf( reference );
                    if ( editedAt != null )
                    {
                        tracked.add( new Tracked( page, reference, editedAt ) );
                    }
                }
            }
        }
        tracked.sort( Comparator.comparingLong( Tracked::editedAt ) );
        return tracked;
    }

    /**
     * Marks an editor as MCP's, newer than every other mark: the clock, or one past the
     * newest mark when the clock is behind it (two edits in the same millisecond, or a
     * clock set back since an earlier session).
     */
    private void mark( IEditorReference reference )
    {
        MPart part = partOf( reference );
        if ( part == null )
        {
            return;
        }
        long editedAt = System.currentTimeMillis();
        List<Tracked> tracked = tracked();
        if ( !tracked.isEmpty() )
        {
            editedAt = Math.max( editedAt, tracked.get( tracked.size() - 1 ).editedAt() + 1 );
        }
        part.getPersistedState().put( MARK, Long.toString( editedAt ) );
    }

    private static void unmark( IEditorReference reference )
    {
        MPart part = partOf( reference );
        if ( part != null )
        {
            part.getPersistedState().remove( MARK );
        }
    }

    /** @return the time of MCP's last edit in this editor, or null when it is not MCP's */
    static Long markOf( IEditorReference reference )
    {
        MPart part = partOf( reference );
        String value = part == null ? null : part.getPersistedState().get( MARK );
        if ( value == null )
        {
            return null;
        }
        try
        {
            return Long.valueOf( value );
        }
        catch ( NumberFormatException e )
        {
            return null;
        }
    }

    /**
     * @return the part of an editor in the workbench model, also for an editor Eclipse
     *         restored and has not created yet, or null when there is none
     */
    @SuppressWarnings( "restriction" )
    static MPart partOf( IEditorReference reference )
    {
        return reference instanceof WorkbenchPartReference partReference ? partReference.getModel() : null;
    }

    private static Optional<IEditorReference> asReference( IWorkbenchPage page, IEditorPart editor )
    {
        IWorkbenchPartReference reference = page.getReference( editor );
        return reference instanceof IEditorReference editorReference ? Optional.of( editorReference ) : Optional.empty();
    }

    @SuppressWarnings( "restriction" )
    private static boolean isPinned( IEditorReference reference )
    {
        return reference instanceof WorkbenchPartReference partReference && partReference.isPinned();
    }

    /**
     * Places the caret at the start of a line and scrolls to it, without activating the
     * editor.
     */
    private static void reveal( IEditorPart editor, int line )
    {
        // Only a text editor itself, as before: a multi-page editor is left on its page.
        if ( !( editor instanceof ITextEditor textEditor ) || line <= 0 || textEditor.getDocumentProvider() == null )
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
            int zeroBased = Math.min( line - 1, document.getNumberOfLines() - 1 );
            textEditor.selectAndReveal( document.getLineOffset( zeroBased ), 0 );
        }
        catch ( BadLocationException e )
        {
            // The document changed under us; the edit itself is done.
        }
    }

    private static IWorkbenchPage activePage()
    {
        if ( !PlatformUI.isWorkbenchRunning() )
        {
            return null;
        }
        return Optional.ofNullable( PlatformUI.getWorkbench() ).map( IWorkbench::getActiveWorkbenchWindow )
                .map( IWorkbenchWindow::getActivePage ).orElse( null );
    }
}
