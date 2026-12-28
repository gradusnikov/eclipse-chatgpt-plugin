package com.github.gradusnikov.eclipse.assistai.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;

/**
 * The confirmations the built-in servers declare.
 */
public class ToolConfirmationsPDETest
{
    /**
     * Pins which built-in tools ask first, and that each template names only parameters
     * the tool really has - a misspelt placeholder would otherwise render as
     * "(default)" and hide the very value the user is asked about.
     */
    @Test
    public void theBuiltInConfirmationsNameRealParameters()
    {
        Set<String> confirmed = new TreeSet<>();
        for ( Class<?> server : McpServerBuiltins.BUILT_IN_MCP_SERVERS )
        {
            for ( Method method : server.getDeclaredMethods() )
            {
                Tool tool = method.getAnnotation( Tool.class );
                if ( tool == null || tool.confirm().isBlank() )
                {
                    continue;
                }
                confirmed.add( tool.name() );
                Set<String> parameters = Arrays.stream( method.getParameters() ).map( ToolExecutor::toParamName ).collect( Collectors.toSet() );
                for ( String placeholder : ConfirmationGate.placeholders( tool.confirm() ) )
                {
                    assertTrue( parameters.contains( placeholder ), tool.name() + " confirms with unknown parameter {" + placeholder + "}" );
                }
                // A parameterless tool can name what it acts on only in the question itself.
                if ( method.getParameterCount() > 0 )
                {
                    assertFalse( ConfirmationGate.placeholders( tool.confirm() ).isEmpty(), tool.name() + " asks without naming what it acts on" );
                }
            }
        }
        assertEquals( new TreeSet<>( Set.of( "deleteFile", "gitDiscardChanges", "gitResetToRevision", "gitDeleteBranch", "gitDeleteTag",
                "gitPush", "restoreFileVersion", "deleteMonitor", "deleteTestNGLaunchConfiguration",
                "deleteProject", "deleteDirectory", "exportJar", "clearErrorLog" ) ), confirmed );
    }
}
