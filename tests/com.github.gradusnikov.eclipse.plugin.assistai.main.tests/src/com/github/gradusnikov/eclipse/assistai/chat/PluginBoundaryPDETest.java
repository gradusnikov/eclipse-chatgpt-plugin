package com.github.gradusnikov.eclipse.assistai.chat;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.resources.ResourceCache;

/** Check the installed bundles, including class visibility, UI contributions and the shared workbench context. */
public class PluginBoundaryPDETest
{
    private final Bundle chat = FrameworkUtil.getBundle( ChatPlugin.class );
    private final Bundle mcp = FrameworkUtil.getBundle( Activator.class );

    @Test
    public void onlyTheChatCanSeeBothBundles() throws Exception
    {
        assertEquals( "com.github.gradusnikov.eclipse.plugin.assistai.main", chat.getSymbolicName() );
        assertEquals( "com.github.gradusnikov.eclipse.plugin.assistai.mcp", mcp.getSymbolicName() );
        assertSame( McpServerRepository.class, chat.loadClass( McpServerRepository.class.getName() ) );
        assertThrows( ClassNotFoundException.class, () -> mcp.loadClass( ChatPlugin.class.getName() ) );
        assertThrows( ClassNotFoundException.class, () -> mcp.loadClass( "com.github.gradusnikov.eclipse.assistai.view.ChatView" ) );
    }

    @Test
    public void contributionsAndResourcesAreOwnedByTheRightBundle() throws IOException
    {
        assertNotNull( chat.getEntry( "fragment.e4xmi" ) );
        assertNotNull( chat.getEntry( "prompts/system-prompt.md" ) );
        assertNull( mcp.getEntry( "fragment.e4xmi" ) );
        assertNull( mcp.getEntry( "prompts/system-prompt.md" ) );
        assertNull( chat.getEntry( "skills/eclipse-coder/eclipse-edit/SKILL.md" ) );
        try ( var stream = mcp.getEntry( "plugin.xml" ).openStream() )
        {
            String contributions = new String( stream.readAllBytes(), StandardCharsets.UTF_8 );
            assertFalse( contributions.contains( chat.getSymbolicName() ) );
            assertFalse( contributions.contains( ".chat." ) );
            assertTrue( contributions.contains( ".preferences.mcp.McpPreferenceInitializer" ) );
        }
    }

    @Test
    public void preferencesAreSeparateAndToolsShareTheSameCache()
    {
        ChatPlugin chatPlugin = ChatPlugin.getDefault();
        Activator serverPlugin = Activator.getDefault();
        assertNotSame( chatPlugin.getPreferenceStore(), serverPlugin.getPreferenceStore() );
        assertEquals( chat.getSymbolicName(), chatPlugin.getStateLocation().lastSegment() );
        assertSame( serverPlugin.getPreferenceStore(), chatPlugin.make( McpServerRepository.class ).getPreferenceStore() );
        assertSame( serverPlugin.make( ResourceCache.class ), chatPlugin.make( ResourceCache.class ) );
    }
}
