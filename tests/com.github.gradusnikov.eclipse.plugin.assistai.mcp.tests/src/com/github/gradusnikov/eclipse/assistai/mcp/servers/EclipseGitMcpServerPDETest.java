package com.github.gradusnikov.eclipse.assistai.mcp.servers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;

import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;

/**
 * The declared shape of the gitAdd, gitReset and gitRemove tools.
 * <p>
 * {@code repoRelative} lets a caller reach repository-root paths outside every Eclipse
 * project, so its name, type, optionality and position after {@code filePattern} are
 * part of the contract clients read from {@code tools/list}.
 */
public class EclipseGitMcpServerPDETest
{
    @Test
    public void gitAddDeclaresRepoRelativeAsAnOptionalBooleanAfterFilePattern() throws Exception
    {
        assertRepoRelativeFollowsFilePattern( "gitAdd" );
    }

    @Test
    public void gitResetDeclaresRepoRelativeAsAnOptionalBooleanAfterFilePattern() throws Exception
    {
        assertRepoRelativeFollowsFilePattern( "gitReset" );
    }

    @Test
    public void gitRemoveDeclaresRepoRelativeAsAnOptionalBooleanAfterFilePattern() throws Exception
    {
        assertRepoRelativeFollowsFilePattern( "gitRemove" );
    }

    private static void assertRepoRelativeFollowsFilePattern( String toolName ) throws Exception
    {
        Method toolMethod = null;
        for ( Method method : EclipseGitMcpServer.class.getDeclaredMethods() )
        {
            Tool tool = method.getAnnotation( Tool.class );
            if ( tool != null && toolName.equals( tool.name() ) )
            {
                toolMethod = method;
            }
        }
        assertNotNull( toolMethod );

        Parameter[] parameters = toolMethod.getParameters();
        assertEquals( 3, parameters.length );
        assertEquals( "projectName", parameters[0].getAnnotation( ToolParam.class ).name() );
        assertEquals( "filePattern", parameters[1].getAnnotation( ToolParam.class ).name() );

        ToolParam repoRelative = parameters[2].getAnnotation( ToolParam.class );
        assertEquals( "repoRelative", repoRelative.name() );
        assertEquals( "boolean", repoRelative.type() );
        assertFalse( repoRelative.required() );
        assertEquals( String.class, parameters[2].getType() );
    }
}
