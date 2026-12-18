package com.github.gradusnikov.eclipse.assistai.mcp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.Test;

public class McpServerRepositoryPDETest
{
    private final McpServerRepository repository = new McpServerRepository( new McpServerBuiltins(), ILog.of( getClass() ) );

    @Test
    public void everyToolAServerOffersCanBeTurnedOff()
    {
        List<String> tools = repository.listToolsForServer( "eclipse-coder" );

        assertTrue( tools.containsAll( List.of( "createFile", "listOperations", "getOperationStatus", "cancelOperation" ) ), tools.toString() );
    }

    @Test
    public void aServerWithoutLongRunningToolsHasNoOperationTools()
    {
        assertFalse( repository.listToolsForServer( "time" ).contains( "listOperations" ) );
    }
}
