package com.github.gradusnikov.eclipse.assistai.mcp;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;

import org.eclipse.core.runtime.Platform;
import org.junit.jupiter.api.Test;
import org.osgi.framework.FrameworkUtil;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.skills.SkillRepository;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;

/** Runs in the server-only Tycho test application, with the server's own extensions and resources. */
class McpBundlePDETest
{
    @Test
    void serverWorksWithoutTheChat()
    {
        var bundle = FrameworkUtil.getBundle( McpServerRepository.class );
        assertEquals( "com.github.gradusnikov.eclipse.plugin.assistai.mcp", bundle.getSymbolicName() );
        assertThrows( ClassNotFoundException.class, () -> bundle.loadClass( "com.github.gradusnikov.eclipse.assistai.chat.ChatPlugin" ) );
        assertFalse( SkillRepository.forServer( "eclipse-coder", "" ).skills().isEmpty() );
        var repository = Activator.getDefault().make( McpServerRepository.class );
        assertTrue( repository.listConfiguredBuiltInServers().stream().anyMatch( server -> server.name().equals( "time" ) ) );
        assertNotNull( repository.makeImplementation( "time" ) );
        assertEquals( 8080, repository.getPreferenceStore().getDefaultInt( McpPreferenceConstants.ASSISTAI_MCP_HTTP_PORT ) );
        var pages = Platform.getExtensionRegistry().getConfigurationElementsFor( "org.eclipse.ui.preferencePages" );
        assertTrue( Arrays.stream( pages ).anyMatch( page -> bundle.getSymbolicName().equals( page.getContributor().getName() )
                && "com.github.gradusnikov.eclipse.assistai.preferences.OpenAIPreferencePage".equals( page.getAttribute( "id" ) ) ) );
    }
}
