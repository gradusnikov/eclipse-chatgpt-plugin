package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.chat.ChatPlugin;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerDescriptor;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerRepository;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;

/** The chat's MCP servers as the running plug-in puts them together, with its real settings. */
@Timeout( 120 )
public class ChatMcpWiringPDETest
{
    @Test
    public void theChatFollowsTheSettingsOfTheServers() throws Exception
    {
        var store = Activator.getDefault().getPreferenceStore();
        String before = store.getString( McpPreferenceConstants.ASSISTAI_DEFINED_MCP_SERVERS );
        InMemoryMcpClientRetistry clients = ChatPlugin.getDefault().make( InMemoryMcpClientRetistry.class );
        try
        {
            assertTrue( clients.listTools().containsKey( "time" ), clients.listTools().keySet().toString() );
            CountDownLatch restarted = new CountDownLatch( 1 );
            clients.setStatusListener( () -> {
                if ( !clients.listTools().containsKey( "time" ) )
                {
                    restarted.countDown();
                }
            } );

            // What the MCP Servers page does, which knows nothing of the chat.
            McpServerRepository repository = Activator.getDefault().make( McpServerRepository.class );
            McpServerDescriptor time = repository.listConfiguredBuiltInServers().stream().filter( server -> server.name().equals( "time" ) )
                    .findFirst().orElseThrow();
            repository.save( new McpServerDescriptor( time.uid(), time.name(), time.command(), time.environmentVariables(), false, true,
                    new ArrayList<>( List.of() ) ) );

            assertTrue( restarted.await( 60, TimeUnit.SECONDS ), "the chat did not notice the change" );
            assertFalse( clients.listTools().containsKey( "time" ), "a server that was turned off is still offered to the chat" );
        }
        finally
        {
            clients.setStatusListener( null );
            store.setValue( McpPreferenceConstants.ASSISTAI_DEFINED_MCP_SERVERS, before );
        }
    }

    @Test
    public void thePresentersOfBothSidesCanBeCreated()
    {
        assertNotNull( ChatPlugin.getDefault().getExternalMcpServersPresenter() );
        assertNotNull( ChatPlugin.getDefault().getModelsPreferencePresenter() );
        assertNotNull( ChatPlugin.getDefault().getPromptsPreferencePresenter() );
        assertNotNull( Activator.getDefault().getMCPServerPreferencePresenter() );
        assertNotNull( Activator.getDefault().getHttpMcpServerPreferencePresenter() );
    }
}
