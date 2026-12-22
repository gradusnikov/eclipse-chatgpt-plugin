package com.github.gradusnikov.eclipse.assistai.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.part.FileEditorInput;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The variables in the commands of external MCP servers, which are started on a background thread. */
public class EclipseVariableUtilitiesPDETest
{
    private final Display  display = PlatformUI.getWorkbench().getDisplay();
    private final IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject( "variables-test" );
    private final IFile    file    = project.getFile( "folder/file.txt" );

    @BeforeEach
    public void openAFile() throws Exception
    {
        project.create( null );
        project.open( null );
        project.getFolder( "folder" ).create( true, true, null );
        file.create( new ByteArrayInputStream( new byte[0] ), true, null );
        Exception[] error = new Exception[1];
        display.syncExec( () -> {
            try
            {
                window().getActivePage().openEditor( new FileEditorInput( file ), "org.eclipse.ui.DefaultTextEditor" );
            }
            catch ( Exception e )
            {
                error[0] = e;
            }
        } );
        assertNull( error[0] );
    }

    private static IWorkbenchWindow window()
    {
        return PlatformUI.getWorkbench().getWorkbenchWindows()[0];
    }

    @AfterEach
    public void delete() throws Exception
    {
        display.syncExec( () -> window().getActivePage().closeAllEditors( false ) );
        project.delete( true, true, null );
    }

    @Test
    public void theActiveResourceIsFoundFromAnyThread()
    {
        String variables = "run ${project_loc} ${container_loc} ${resource_loc}";
        String expected = "run " + project.getLocation().toOSString() + " " + file.getParent().getLocation().toOSString() + " "
                + file.getLocation().toOSString();

        assertNull( Display.getCurrent(), "this is about the threads that are not the UI thread" );
        assertEquals( expected, EclipseVariableUtilities.resolveEclipseVariables( variables ) );

        String[] onUi = new String[1];
        display.syncExec( () -> onUi[0] = EclipseVariableUtilities.resolveEclipseVariables( variables ) );
        assertEquals( expected, onUi[0] );
    }
}
