package com.github.gradusnikov.eclipse.assistai.handlers;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.e4.ui.model.application.MApplication;
import org.eclipse.e4.ui.model.application.ui.MImperativeExpression;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IViewSite;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;

public class AssistAIMenuVisibilityPDETest
{
    private static final String CONTRIBUTION = "com.github.gradusnikov.eclipse.plugin.assistai.main.menucontribution.1";

    private static final StructuredSelection NOTHING = StructuredSelection.EMPTY;

    /** A part of the given type that answers only for its site's id and its adapter. */
    private static <T extends IWorkbenchPart> T part( Class<T> type, String id, Object adapter )
    {
        ClassLoader loader = AssistAIMenuVisibilityPDETest.class.getClassLoader();
        Object site = Proxy.newProxyInstance( loader, new Class<?>[] { IViewSite.class }, ( p, m, a ) -> "getId".equals( m.getName() ) ? id : null );
        return type.cast( Proxy.newProxyInstance( loader, new Class<?>[] { type }, ( p, m, a ) -> switch ( m.getName() )
        {
            case "getSite", "getViewSite" -> site;
            case "getAdapter" -> ( (Class<?>) a[0] ).isInstance( adapter ) ? adapter : null;
            case "hashCode" -> System.identityHashCode( p );
            default -> null;
        } ) );
    }

    @Test
    public void theMenuIsShownWhereThereIsCode()
    {
        ITextEditor textEditor = part( ITextEditor.class, "editor", null );
        IViewPart view = part( IViewPart.class, "some.view", null );
        var root = ResourcesPlugin.getWorkspace().getRoot();

        assertTrue( AssistAIMenuVisibility.isRelevant( textEditor, NOTHING ) );
        assertTrue( AssistAIMenuVisibility.isRelevant( part( IEditorPart.class, "multi.page", textEditor ), NOTHING ), "an editor with a text page" );
        assertTrue( AssistAIMenuVisibility.isRelevant( view, new StructuredSelection( root.getProject( "P" ).getFile( "a.txt" ) ) ) );
        assertTrue( AssistAIMenuVisibility.isRelevant( view, new StructuredSelection( JavaCore.create( root.getProject( "P" ) ) ) ) );
        assertTrue( AssistAIMenuVisibility.isRelevant( part( IViewPart.class, "org.eclipse.egit.ui.StagingView", null ), NOTHING ) );
    }

    @Test
    public void theMenuIsHiddenElsewhere()
    {
        IViewPart view = part( IViewPart.class, "org.eclipse.ui.console.ConsoleView", null );

        assertFalse( AssistAIMenuVisibility.isRelevant( view, NOTHING ) );
        assertFalse( AssistAIMenuVisibility.isRelevant( view, null ) );
        assertFalse( AssistAIMenuVisibility.isRelevant( view, new StructuredSelection( "a search match" ) ) );
        assertFalse( AssistAIMenuVisibility.isRelevant( part( IEditorPart.class, "image.editor", null ), NOTHING ) );
        assertFalse( AssistAIMenuVisibility.isRelevant( null, null ) );
    }

    @Test
    public void theWorkbenchAsksBeforeShowingTheMenu()
    {
        MApplication application = PlatformUI.getWorkbench().getService( MApplication.class );
        var contribution = application.getMenuContributions().stream().filter( menu -> CONTRIBUTION.equals( menu.getElementId() ) ).findFirst().orElse( null );
        assertNotNull( contribution, "the menu is not contributed at all" );

        var expression = assertInstanceOf( MImperativeExpression.class, contribution.getVisibleWhen() );
        assertTrue( expression.getContributionURI().endsWith( "/" + AssistAIMenuVisibility.class.getName() ), expression.getContributionURI() );
        assertNotNull( Activator.getDefault().make( AssistAIMenuVisibility.class ) );
    }
}
