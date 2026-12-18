package com.github.gradusnikov.eclipse.assistai.handlers;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.e4.core.di.annotations.Evaluate;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.texteditor.ITextEditor;

/**
 * Shows the Assist AI popup menu only where its commands have something to work on.
 * <p>
 * The menu is contributed to every popup of the workbench, so without this it also turned
 * up in consoles, search results and the views of other plug-ins.
 */
public class AssistAIMenuVisibility
{
    /** The Git views, where "Git Comment" is used. */
    private static final String GIT_VIEW_PREFIX = "org.eclipse.egit.ui.";

    @Evaluate
    public boolean isVisible()
    {
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        IWorkbenchPage page = window == null ? null : window.getActivePage();
        return page != null && isRelevant( page.getActivePart(), page.getSelection() );
    }

    static boolean isRelevant( IWorkbenchPart part, ISelection selection )
    {
        if ( part instanceof IEditorPart )
        {
            return Adapters.adapt( part, ITextEditor.class ) != null;
        }
        if ( part != null && part.getSite() != null && part.getSite().getId() != null && part.getSite().getId().startsWith( GIT_VIEW_PREFIX ) )
        {
            return true;
        }
        return selection instanceof IStructuredSelection structured && !structured.isEmpty() && isCode( structured.getFirstElement() );
    }

    private static boolean isCode( Object element )
    {
        return Adapters.adapt( element, IJavaElement.class ) != null || Adapters.adapt( element, IResource.class ) != null
                || Adapters.adapt( element, IMarker.class ) != null;
    }
}
