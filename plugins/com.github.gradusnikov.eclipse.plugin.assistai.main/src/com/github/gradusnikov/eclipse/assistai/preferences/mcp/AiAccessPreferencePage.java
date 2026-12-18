package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.StringFieldEditor;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants;

/** Which files the AI may not read, in any project. */
public class AiAccessPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage
{
    private static final int PATTERN_LINES = 12;

    public AiAccessPreferencePage()
    {
        super( GRID );
        setPreferenceStore( Activator.getDefault().getPreferenceStore() );
        setDescription( "Files matching these patterns are never given to the chat or to MCP clients. The patterns apply to every "
                + "project and use the .gitignore syntax, one per line. An ignore file in a project adds to them, and can "
                + "allow a file again with a pattern starting with '!'." );
    }

    @Override
    public void init( IWorkbench workbench )
    {
    }

    @Override
    protected void createFieldEditors()
    {
        StringFieldEditor patterns = new StringFieldEditor( PreferenceConstants.ASSISTAI_GLOBAL_EXCLUDE_PATTERNS, "&Exclude patterns:",
                StringFieldEditor.UNLIMITED, PATTERN_LINES, StringFieldEditor.VALIDATE_ON_KEY_STROKE, getFieldEditorParent() );
        addField( patterns );

        StringFieldEditor fileName = new StringFieldEditor( PreferenceConstants.ASSISTAI_IGNORE_FILENAME, "&Ignore file in a project:",
                getFieldEditorParent() );
        fileName.setEmptyStringAllowed( false );
        addField( fileName );
    }
}
