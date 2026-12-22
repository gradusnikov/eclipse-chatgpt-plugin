package com.github.gradusnikov.eclipse.assistai.mcp;

import java.util.Collections;
import java.util.List;

/**
 * Descriptor for MCP Server configuration
 */
public record McpServerDescriptor( String uid, 
                                   String name, 
                                   String command, 
                                   List<EnvironmentVariable> environmentVariables, 
                                   boolean enabled, 
                                   boolean builtIn,
                                   List<String> excludedTools )
{
    public McpServerDescriptor {
        if ( excludedTools == null )
        {
            excludedTools = Collections.emptyList();
        }
    }
    
    public enum Status
    {
        /** Turned off. */
        NOT_CONNECTED,
        STARTING,
        RUNNING,
        FAILED,
        /** Not started, because another server that is turned on has the same name. */
        NAME_CONFLICT
    }
    public record EnvironmentVariable( String name, String value ) {};
    
}
