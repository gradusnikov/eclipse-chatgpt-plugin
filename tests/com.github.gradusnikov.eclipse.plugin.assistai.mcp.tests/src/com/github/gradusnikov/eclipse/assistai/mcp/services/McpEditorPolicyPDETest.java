package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.JavaRuntime;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.text.IDocument;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.internal.WorkbenchPartReference;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;
import com.github.gradusnikov.eclipse.assistai.resources.EditResult;
import com.github.gradusnikov.eclipse.assistai.resources.ResourceCache;
import com.github.gradusnikov.eclipse.assistai.tools.ResourceUtilities;

/**
 * The editor preferences for files changed by MCP tools, against the real workbench.
 * <p>
 * Unlike {@link CodeEditingServicePDETest}, whose UISynchronize runs on the test thread
 * (where there is no active workbench window, so no editor is ever involved), this one
 * runs the service's UI work on the display thread, as in the IDE.
 */
@SuppressWarnings( "restriction" )
public class McpEditorPolicyPDETest
{
    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private String                    projectName;
    private IProject                  project;
    private CodeEditingService        service;
    private ResourceCache             resourceCache;
    private IPreferenceStore          store;

    @BeforeEach
    public void beforeEach() throws CoreException
    {
        Assumptions.assumeTrue( PlatformUI.isWorkbenchRunning(), "editor policies need a workbench" );
        store = Activator.getDefault().getPreferenceStore();
        resetEditorPreferences();
        ui( () -> page().closeAllEditors( false ) );

        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        projectName = "McpEditorPolicyTest_" + UUID.randomUUID();
        project = root.getProject( projectName );
        IProjectDescription description = root.getWorkspace().newProjectDescription( projectName );
        description.setNatureIds( new String[] { JavaCore.NATURE_ID } );
        project.create( description, monitor );
        project.open( monitor );
        IFolder src = project.getFolder( "src" );
        src.create( IResource.NONE, true, monitor );
        IJavaProject javaProject = JavaCore.create( project );
        javaProject.setRawClasspath( new IClasspathEntry[] {
                JavaCore.newSourceEntry( src.getFullPath() ),
                JavaCore.newContainerEntry( new Path( JavaRuntime.JRE_CONTAINER ) ) },
                project.getFullPath().append( "bin" ), monitor );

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
            protected boolean isUIThread( Thread thread )
            {
                return Display.getDefault().getThread() == thread;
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
        } );
        resourceCache = ContextInjectionFactory.make( ResourceCache.class, context );
        context.set( ResourceCache.class, resourceCache );
        service = ContextInjectionFactory.make( CodeEditingService.class, context );
        // Its own instance per test; the marks it reads live on the editors, which
        // every test closes.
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
        ui( () -> {
            for ( IEditorReference reference : page().getEditorReferences() )
            {
                if ( reference instanceof WorkbenchPartReference partReference )
                {
                    partReference.setPinned( false );
                }
            }
            page().closeAllEditors( false );
        } );
        if ( resourceCache != null )
        {
            resourceCache.dispose();
        }
        if ( project != null && project.exists() )
        {
            project.delete( true, true, monitor );
        }
    }

    // ---- preferences -----------------------------------------------------

    @Test
    public void defaultsKeepTodaysBehaviour()
    {
        McpEditorSettings settings = McpEditorSettings.fromPreferences();

        assertEquals( McpEditorPolicy.KEEP_OPEN, settings.policy() );
        assertEquals( 10, settings.keepMax() );
        assertTrue( settings.bringToFront() );
        assertEquals( settings, McpEditorSettings.defaults() );
    }

    @Test
    public void unreadableValuesFallBackToTheDefaults()
    {
        assertEquals( McpEditorPolicy.KEEP_OPEN, McpEditorPolicy.parse( null ) );
        assertEquals( McpEditorPolicy.KEEP_OPEN, McpEditorPolicy.parse( "NO_SUCH_POLICY" ) );
        assertEquals( McpEditorPolicy.ONLY_IF_ALREADY_OPEN, McpEditorPolicy.parse( " ONLY_IF_ALREADY_OPEN " ) );
        assertEquals( McpEditorSettings.DEFAULT_KEEP_MAX, McpEditorSettings.clampKeepMax( 0 ) );
        assertEquals( McpEditorSettings.MAX_KEEP_MAX, McpEditorSettings.clampKeepMax( 1000 ) );
        assertEquals( McpEditorPolicy.KEEP_OPEN, new McpEditorSettings( null, 5, true ).policy() );
        assertEquals( McpEditorSettings.defaults(), new McpEditors( () -> null ).settings() );
        assertEquals( McpEditorSettings.defaults(), new McpEditors( () -> {
            throw new IllegalStateException( "no store" );
        } ).settings() );
    }

    // ---- KEEP_OPEN (default) ---------------------------------------------

    @Test
    public void byDefaultAnEditOpensTheFileOnceAndActivatesIt() throws Exception
    {
        IFile file = createFile( "a.txt" );
        AtomicInteger opened = new AtomicInteger();
        IPartListener2 listener = new IPartListener2()
        {
            @Override
            public void partOpened( IWorkbenchPartReference reference )
            {
                opened.incrementAndGet();
            }
        };
        ui( () -> page().addPartListener( listener ) );
        try
        {
            EditResult result = edit( "a.txt" );

            assertTrue( result.editorReveal().opened() );
            assertEquals( 1, opened.get(), "one edit opens one editor" );
            IEditorPart editor = editorOf( file );
            assertNotNull( editor );
            assertSame( editor, ui( () -> page().getActiveEditor() ) );
        }
        finally
        {
            ui( () -> page().removePartListener( listener ) );
        }
    }

    @Test
    public void keepOpenNeverClosesAnything() throws Exception
    {
        for ( int i = 0; i < 4; i++ )
        {
            createFile( "f" + i + ".txt" );
            edit( "f" + i + ".txt" );
        }
        assertEquals( 4, openEditorCount() );
    }

    @Test
    public void byDefaultGenerateCodeDiffOpensAndActivatesTheFile() throws Exception
    {
        IFile file = createFile( "a.txt" );

        String diff = service.generateCodeDiff( projectName, "a.txt", "changed\nline 2\n", 3 );

        assertTrue( diff.contains( "+changed" ) );
        IEditorPart editor = editorOf( file );
        assertNotNull( editor, "the Chat view's diff shows the file, as it always did" );
        assertSame( editor, ui( () -> page().getActiveEditor() ) );
    }

    @Test
    public void byDefaultOrganizeImportsOpensTheFileEvenWhenNothingChanges() throws Exception
    {
        IFile file = createFile( "src/Clean.java", "public class Clean {}\n" );

        EditResult result = service.organizeImports( projectName, "src/Clean.java" );

        assertTrue( result.edits().isEmpty() );
        assertTrue( result.editorReveal().opened() );
        assertNotNull( editorOf( file ) );
    }

    @Test
    public void onlyIfAlreadyOpenAppliesToGenerateCodeDiff() throws Exception
    {
        setPolicy( McpEditorPolicy.ONLY_IF_ALREADY_OPEN );
        IFile file = createFile( "a.txt" );

        service.generateCodeDiff( projectName, "a.txt", "changed\nline 2\n", 3 );

        assertNull( editorOf( file ) );
    }

    // ---- ONLY_IF_ALREADY_OPEN --------------------------------------------

    @Test
    public void onlyIfAlreadyOpenDoesNotOpenAClosedFile() throws Exception
    {
        setPolicy( McpEditorPolicy.ONLY_IF_ALREADY_OPEN );
        IFile file = createFile( "a.txt" );

        EditResult result = edit( "a.txt" );

        assertEquals( EditResult.EditStatus.APPLIED, result.status() );
        assertFalse( result.editorReveal().opened(), "no editor shows the change, and the result says so" );
        assertNull( editorOf( file ) );
        assertEquals( 0, openEditorCount() );
        assertEquals( "changed\nline 2\n", ResourceUtilities.readFileContent( file ) );
    }

    @Test
    public void onlyIfAlreadyOpenRefreshesAnOpenEditor() throws Exception
    {
        setPolicy( McpEditorPolicy.ONLY_IF_ALREADY_OPEN );
        IFile file = createFile( "a.txt" );
        IEditorPart editor = open( file, true );

        EditResult result = edit( "a.txt" );

        assertTrue( result.editorReveal().opened() );
        assertSame( editor, editorOf( file ) );
        assertEquals( "changed\nline 2\n", documentOf( editor ) );
        assertFalse( ui( editor::isDirty ) );
    }

    // ---- KEEP_AT_MOST_N --------------------------------------------------

    @Test
    public void keepAtMostTwoClosesTheOldestEditorsMcpOpened() throws Exception
    {
        setKeepAtMost( 2 );
        IFile mine = createFile( "mine.txt" );
        open( mine, true );
        IFile[] files = new IFile[ 4 ];
        for ( int i = 0; i < files.length; i++ )
        {
            files[ i ] = createFile( "f" + i + ".txt" );
            edit( "f" + i + ".txt" );
        }

        assertNull( editorOf( files[ 0 ] ) );
        assertNull( editorOf( files[ 1 ] ) );
        assertNotNull( editorOf( files[ 2 ] ) );
        assertNotNull( editorOf( files[ 3 ] ) );
        assertNotNull( editorOf( mine ), "an editor the user opened is never closed" );
        assertEquals( 3, openEditorCount() );
        assertEquals( 2, ui( service.editors::trackedCount ) );
    }

    @Test
    public void editingATrackedFileAgainMakesItTheNewest() throws Exception
    {
        setKeepAtMost( 2 );
        IFile a = createFile( "a.txt" );
        IFile b = createFile( "b.txt" );
        IFile c = createFile( "c.txt" );

        edit( "a.txt" );
        edit( "b.txt" );
        edit( "a.txt", "again\n" );
        edit( "c.txt" );

        assertNotNull( editorOf( a ) );
        assertNull( editorOf( b ), "b is now the oldest" );
        assertNotNull( editorOf( c ) );
    }

    @Test
    public void keepAtMostNeverClosesADirtyEditor() throws Exception
    {
        setKeepAtMost( 1 );
        IFile a = createFile( "a.txt" );
        createFile( "b.txt" );

        edit( "a.txt" );
        IEditorPart editorA = editorOf( a );
        ui( () -> {
            ITextEditor text = (ITextEditor) editorA;
            text.getDocumentProvider().getDocument( text.getEditorInput() ).replace( 0, 0, "typed by the user " );
        } );
        assertTrue( ui( editorA::isDirty ) );

        edit( "b.txt" );

        assertSame( editorA, editorOf( a ), "unsaved work is never closed" );
        assertEquals( 1, ui( service.editors::trackedCount ), "and it is handed back to the user" );
        assertNull( persistedMarkOf( a ), "so it is the user's after a restart too" );
    }

    @Test
    public void keepAtMostNeverClosesAPinnedEditor() throws Exception
    {
        setKeepAtMost( 1 );
        IFile a = createFile( "a.txt" );
        createFile( "b.txt" );

        edit( "a.txt" );
        IEditorPart editorA = editorOf( a );
        ui( () -> ( (WorkbenchPartReference) page().getReference( editorA ) ).setPinned( true ) );

        edit( "b.txt" );

        assertSame( editorA, editorOf( a ) );
    }

    @Test
    public void anEditorTheUserClosedIsForgotten() throws Exception
    {
        setKeepAtMost( 2 );
        IFile a = createFile( "a.txt" );
        IFile b = createFile( "b.txt" );
        IFile c = createFile( "c.txt" );

        edit( "a.txt" );
        edit( "b.txt" );
        IEditorPart editorA = editorOf( a );
        ui( () -> page().closeEditor( editorA, false ) );
        edit( "c.txt" );

        assertNotNull( editorOf( b ), "a closed slot is free again" );
        assertNotNull( editorOf( c ) );
    }

    @Test
    public void theLimitStillCountsEditorsOpenedBeforeARestart() throws Exception
    {
        setKeepAtMost( 2 );
        IFile a = createFile( "a.txt" );
        IFile b = createFile( "b.txt" );
        IFile c = createFile( "c.txt" );
        edit( "a.txt" );
        edit( "b.txt" );

        // A restart starts with nothing in memory; the marks are in the restored parts.
        service.editors = new McpEditors( McpEditorSettings::fromPreferences );
        edit( "c.txt" );

        assertNull( editorOf( a ), "opened by MCP before, so still counted, and the oldest" );
        assertNotNull( editorOf( b ) );
        assertNotNull( editorOf( c ) );
        assertEquals( 2, ui( service.editors::trackedCount ) );
    }

    @Test
    public void restoredMarksKeepTheirOrder() throws Exception
    {
        setKeepAtMost( 3 );
        IFile x = createFile( "x.txt" );
        IFile y = createFile( "y.txt" );
        IFile z = createFile( "z.txt" );
        createFile( "new.txt" );
        // As Eclipse restores them: open, with the marks saved in their parts' state,
        // whose order differs from the order the editors were opened in.
        markAsRestored( open( x, false ), 3_000L );
        markAsRestored( open( y, false ), 1_000L );
        markAsRestored( open( z, false ), 2_000L );

        edit( "new.txt" );

        assertNull( editorOf( y ), "y has the oldest mark" );
        assertNotNull( editorOf( x ) );
        assertNotNull( editorOf( z ) );
        assertEquals( 3, ui( service.editors::trackedCount ) );
    }

    @Test
    public void theMarkIsInThePartsPersistedState() throws Exception
    {
        setKeepAtMost( 5 );
        IFile a = createFile( "a.txt" );
        IFile mine = createFile( "mine.txt" );
        open( mine, true );
        edit( "a.txt" );
        edit( "mine.txt" );

        assertNotNull( persistedMarkOf( a ), "Eclipse saves the part's persisted state with the editor" );
        assertNull( persistedMarkOf( mine ), "an editor the user opened is not MCP's" );
    }

    // ---- bring to front --------------------------------------------------

    @Test
    public void withoutBringToFrontANewEditorDoesNotTakeTheFocus() throws Exception
    {
        store.setValue( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_BRING_TO_FRONT, false );
        IFile mine = createFile( "mine.txt" );
        IEditorPart active = open( mine, true );
        IFile other = createFile( "other.txt" );

        EditResult result = edit( "other.txt" );

        assertTrue( result.editorReveal().opened() );
        assertNotNull( editorOf( other ) );
        assertSame( active, ui( () -> page().getActiveEditor() ) );
        assertSame( active, ui( () -> page().getActivePart() ) );
    }

    @Test
    public void withoutBringToFrontAnOpenEditorIsRefreshedInPlace() throws Exception
    {
        store.setValue( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_BRING_TO_FRONT, false );
        IFile other = createFile( "other.txt" );
        IEditorPart otherEditor = open( other, false );
        IFile mine = createFile( "mine.txt" );
        IEditorPart active = open( mine, true );

        edit( "other.txt" );

        assertSame( active, ui( () -> page().getActiveEditor() ) );
        assertEquals( "changed\nline 2\n", documentOf( otherEditor ) );
    }

    @Test
    public void withoutBringToFrontClosingTheOldestKeepsTheUsersEditorInFront() throws Exception
    {
        // As seen live: N=2 and three files created while the user works in an editor.
        // The close of the first one let the workbench activate the newest instead.
        setKeepAtMost( 2 );
        store.setValue( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_BRING_TO_FRONT, false );
        IEditorPart mine = open( createFile( "mine.txt" ), true );

        for ( String name : new String[] { "test3.txt", "test4.txt", "test5.txt" } )
        {
            assertEquals( EditResult.EditStatus.APPLIED,
                    service.createFileAndOpen( projectName, name, "created\n" ).status() );
        }

        assertNull( editorOf( project.getFile( "test3.txt" ) ) );
        assertNotNull( editorOf( project.getFile( "test4.txt" ) ) );
        assertNotNull( editorOf( project.getFile( "test5.txt" ) ) );
        assertSame( mine, ui( () -> page().getActivePart() ), "the user's editor keeps the activation" );
        assertSame( mine, ui( () -> page().getActiveEditor() ), "and stays the top editor" );
        assertTrue( ui( () -> page().isPartVisible( mine ) ), "with its tab on top of its stack" );
    }

    @Test
    public void withBringToFrontClosingTheOldestLeavesTheLastEditedFileInFront() throws Exception
    {
        setKeepAtMost( 2 );
        open( createFile( "mine.txt" ), true );

        for ( String name : new String[] { "test3.txt", "test4.txt", "test5.txt" } )
        {
            service.createFileAndOpen( projectName, name, "created\n" );
        }

        IEditorPart last = editorOf( project.getFile( "test5.txt" ) );
        assertNull( editorOf( project.getFile( "test3.txt" ) ) );
        assertSame( last, ui( () -> page().getActivePart() ) );
        assertSame( last, ui( () -> page().getActiveEditor() ) );
    }

    // ---- formatFile through the editor's own command -----------------------

    @Test
    public void formatClosesTheEditorItOpenedWhenOnlyOpenEditorsAreUpdated() throws Exception
    {
        setPolicy( McpEditorPolicy.ONLY_IF_ALREADY_OPEN );
        IFile file = createFile( "src/Messy.java", "public class Messy{int x;}\n" );

        service.formatUsingRegisteredEditor( file );

        assertNull( editorOf( file ), "the editor was opened only to run its Format command" );
        assertTrue( ResourceUtilities.readFileContent( file ).contains( "public class Messy {" ) );
    }

    @Test
    public void formatCountsTheEditorItOpenedAgainstTheLimit() throws Exception
    {
        setKeepAtMost( 1 );
        IFile file = createFile( "src/Messy.java", "public class Messy{int x;}\n" );

        service.formatUsingRegisteredEditor( file );

        assertNotNull( editorOf( file ) );
        assertEquals( 1, ui( service.editors::trackedCount ) );
        createFile( "b.txt" );
        edit( "b.txt" );
        assertNull( editorOf( file ), "it was MCP's, so the limit closes it" );
    }

    @Test
    public void formatKeepsAnEditorTheUserHadOpen() throws Exception
    {
        setPolicy( McpEditorPolicy.ONLY_IF_ALREADY_OPEN );
        IFile file = createFile( "src/Messy.java", "public class Messy{int x;}\n" );
        IEditorPart editor = open( file, true );

        service.formatUsingRegisteredEditor( file );

        assertSame( editor, editorOf( file ) );
    }

    @Test
    public void formatWithoutBringToFrontGivesTheActivationBack() throws Exception
    {
        store.setValue( McpPreferenceConstants.ASSISTAI_MCP_EDITOR_BRING_TO_FRONT, false );
        IEditorPart active = open( createFile( "mine.txt" ), true );
        IFile file = createFile( "src/Messy.java", "public class Messy{int x;}\n" );

        service.formatUsingRegisteredEditor( file );

        assertNotNull( editorOf( file ), "KEEP_OPEN keeps the editor the format opened" );
        assertSame( active, ui( () -> page().getActivePart() ) );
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

    private IFile createFile( String path ) throws CoreException
    {
        return createFile( path, "line 1\nline 2\n" );
    }

    private IFile createFile( String path, String content ) throws CoreException
    {
        IFile file = project.getFile( path );
        file.create( new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) ), true, monitor );
        return file;
    }

    private EditResult edit( String path )
    {
        return edit( path, "changed\n" );
    }

    private EditResult edit( String path, String firstLine )
    {
        EditResult result = service.replaceLines( projectName, path, firstLine, 1, 1, IResource.NULL_STAMP, false );
        assertEquals( EditResult.EditStatus.APPLIED, result.status(), () -> String.valueOf( result.diagnostics() ) );
        return result;
    }

    private IEditorPart open( IFile file, boolean activate ) throws Exception
    {
        return ui( () -> IDE.openEditor( page(), file, activate ) );
    }

    private IEditorPart editorOf( IFile file ) throws Exception
    {
        return ui( () -> page().findEditor( new FileEditorInput( file ) ) );
    }

    /** @return the mark as the part's persisted state holds it, or null */
    private String persistedMarkOf( IFile file ) throws Exception
    {
        return ui( () -> {
            IEditorPart editor = page().findEditor( new FileEditorInput( file ) );
            MPart part = editor == null ? null : McpEditors.partOf( (IEditorReference) page().getReference( editor ) );
            return part == null ? null : part.getPersistedState().get( McpEditors.MARK );
        } );
    }

    private void markAsRestored( IEditorPart editor, long editedAt ) throws Exception
    {
        ui( () -> McpEditors.partOf( (IEditorReference) page().getReference( editor ) ).getPersistedState()
                .put( McpEditors.MARK, Long.toString( editedAt ) ) );
    }

    private int openEditorCount() throws Exception
    {
        return ui( () -> page().getEditorReferences().length );
    }

    private String documentOf( IEditorPart editor ) throws Exception
    {
        return ui( () -> {
            ITextEditor text = (ITextEditor) editor;
            IDocument document = text.getDocumentProvider().getDocument( text.getEditorInput() );
            return document.get();
        } );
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
