package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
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
 * Shows the file an MCP tool changed, in the way the editor preferences ask for.
 * <p>
 * An edit is on disk before this runs, so the editor only shows the change. Under
 * {@link McpEditorPolicy#KEEP_AT_MOST_N} this remembers the editors it opened itself,
 * newest last, and closes the oldest of them once there are more than the limit. It
 * never closes an editor the user had open before the edit, nor one the user changed
 * (dirty) or pinned: such an editor is handed back to the user and forgotten.
 * <p>
 * Every method runs on the UI thread, inside the caller's {@code syncExec}; the list
 * is touched only there, so it needs no locking.
 */
public class McpEditors
{
    private static final McpEditors SHARED = new McpEditors( McpEditorSettings::fromPreferences );

    /** An editor this class opened, and the page it lives on. */
    private record Tracked( IWorkbenchPage page, IEditorReference reference )
    {
    }

    /**
     * What showing a file did.
     *
     * @param editor  the editor showing the file, or null when none does
     * @param wasOpen whether that editor was already open before this edit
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
    private final List<Tracked>               opened = new ArrayList<>();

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
     * Shows an edited file and reveals a line in it, once. Opens an editor only when the
     * policy allows it, activates it only when bring-to-front is on, and applies the limit
     * on the editors MCP opened.
     *
     * @param file the file that changed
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
        forgetClosed();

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
        return reference instanceof IEditorReference editorReference && indexOf( editorReference ) >= 0;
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
            asReference( page, editor ).ifPresent( reference -> opened.add( new Tracked( page, reference ) ) );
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
     * @return how many editors this instance opened and still tracks; for tests
     */
    int trackedCount()
    {
        forgetClosed();
        return opened.size();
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
        int index = indexOf( reference.get() );
        if ( index >= 0 )
        {
            // Edited again: it becomes the newest.
            opened.add( opened.remove( index ) );
        }
        else if ( !wasOpen )
        {
            opened.add( new Tracked( page, reference.get() ) );
        }
        return trim( reference.get(), current.keepMax() );
    }

    /**
     * Closes the oldest tracked editors until at most {@code keepMax} remain. The editor
     * just shown is never closed; a dirty or pinned one is handed back to the user.
     */
    private boolean trim( IEditorReference current, int keepMax )
    {
        boolean closed = false;
        Iterator<Tracked> oldestFirst = opened.iterator();
        while ( opened.size() > keepMax && oldestFirst.hasNext() )
        {
            Tracked candidate = oldestFirst.next();
            IEditorReference reference = candidate.reference();
            if ( reference == current )
            {
                continue;
            }
            oldestFirst.remove();
            if ( reference.isDirty() || isPinned( reference ) )
            {
                continue;
            }
            closed |= candidate.page().closeEditors( new IEditorReference[] { reference }, false );
        }
        return closed;
    }

    /** Drops the editors that were closed since, by the user or otherwise. */
    private void forgetClosed()
    {
        opened.removeIf( tracked -> !Arrays.asList( tracked.page().getEditorReferences() ).contains( tracked.reference() ) );
    }

    private int indexOf( IEditorReference reference )
    {
        for ( int i = 0; i < opened.size(); i++ )
        {
            if ( opened.get( i ).reference() == reference )
            {
                return i;
            }
        }
        return -1;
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
