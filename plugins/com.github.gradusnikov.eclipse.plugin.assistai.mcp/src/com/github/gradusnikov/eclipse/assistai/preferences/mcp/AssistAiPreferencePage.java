package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.FileFieldEditor;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

import com.github.gradusnikov.eclipse.assistai.Activator;

/** The page the other AssistAI pages are under, with the settings that fit none of them. */
public class AssistAiPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage
{
    public AssistAiPreferencePage()
    {
        super( GRID );
        setPreferenceStore( Activator.getDefault().getPreferenceStore() );
        setDescription( "AssistAI offers the IDE to AI agents over MCP. See the pages below for the servers, their tools and the files they may read." );
    }

    @Override
    public void init( IWorkbench workbench )
    {
    }

    @Override
    protected void createFieldEditors()
    {
        FileFieldEditor memoryFile = new FileFieldEditor( McpPreferenceConstants.ASSISTAI_MEMORY_STORE_PROJECT, "&Memory store file:",
                getFieldEditorParent() );
        memoryFile.setEmptyStringAllowed( true );
        memoryFile.setFileExtensions( new String[] { "*.json", "*.*" } );
        addField( memoryFile );
    }
}
