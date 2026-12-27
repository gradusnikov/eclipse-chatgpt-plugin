package com.github.gradusnikov.eclipse.assistai.mcp.servers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;

import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LaunchResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.services.JavaLaunchService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TestNGLaunchService;

/**
 * The declared shape of the workingDirectory argument on the Java application launch tools.
 * <p>
 * A caller runs the launched program in a folder inside the project by naming it relative to
 * the project; its name, type, optionality and position after vmArgs are part of the tool
 * contract clients read from {@code tools/list}.
 */
public class EclipseRunnerMcpServerPDETest
{
    @Test
    public void runJavaApplicationDeclaresWorkingDirectoryAsAnOptionalStringAfterVmArgs() throws Exception
    {
        assertWorkingDirectoryAfterVmArgs( "runJavaApplication" );
    }

    @Test
    public void debugJavaApplicationDeclaresWorkingDirectoryAsAnOptionalStringAfterVmArgs() throws Exception
    {
        assertWorkingDirectoryAfterVmArgs( "debugJavaApplication" );
    }

    @Test
    public void runJavaApplicationForwardsWorkingDirectoryAndTimeoutToTheService()
    {
        RecordingJavaLaunchService service = new RecordingJavaLaunchService();
        EclipseRunnerMcpServer server = serverWith( service );

        server.runJavaApplication( "Demo", "com.example.Main", null, null, "work", "45" );

        assertEquals( "work", service.workingDirectory );
        assertEquals( 45, service.timeout );
        assertEquals( "run", service.mode );
    }

    @Test
    public void debugJavaApplicationForwardsWorkingDirectoryAndTimeoutToTheService()
    {
        RecordingJavaLaunchService service = new RecordingJavaLaunchService();
        EclipseRunnerMcpServer server = serverWith( service );

        server.debugJavaApplication( "Demo", "com.example.Main", null, null, "work", null );

        assertEquals( "work", service.workingDirectory );
        assertEquals( 0, service.timeout );
        assertEquals( "debug", service.mode );
    }

    private static void assertWorkingDirectoryAfterVmArgs( String toolName ) throws Exception
    {
        Method toolMethod = null;
        Tool tool = null;
        for ( Method method : EclipseRunnerMcpServer.class.getDeclaredMethods() )
        {
            Tool candidate = method.getAnnotation( Tool.class );
            if ( candidate != null && toolName.equals( candidate.name() ) )
            {
                toolMethod = method;
                tool = candidate;
            }
        }
        assertNotNull( toolMethod );
        assertTrue( tool.description().contains( "workingDirectory" ),
                "the description must tell a caller the argument exists" );

        Parameter[] parameters = toolMethod.getParameters();
        assertEquals( 6, parameters.length );
        assertEquals( "projectName", parameters[0].getAnnotation( ToolParam.class ).name() );
        assertEquals( "mainClass", parameters[1].getAnnotation( ToolParam.class ).name() );
        assertEquals( "programArgs", parameters[2].getAnnotation( ToolParam.class ).name() );
        assertEquals( "vmArgs", parameters[3].getAnnotation( ToolParam.class ).name() );

        ToolParam workingDirectory = parameters[4].getAnnotation( ToolParam.class );
        assertEquals( "workingDirectory", workingDirectory.name() );
        assertEquals( "string", workingDirectory.type() );
        assertFalse( workingDirectory.required(), "workingDirectory is optional" );
        assertEquals( String.class, parameters[4].getType() );

        assertEquals( "timeout", parameters[5].getAnnotation( ToolParam.class ).name() );
    }

    private static EclipseRunnerMcpServer serverWith( JavaLaunchService service )
    {
        IEclipseContext context = EclipseContextFactory.create();
        context.set( JavaLaunchService.class, service );
        context.set( TestNGLaunchService.class, new TestNGLaunchService() );
        return ContextInjectionFactory.make( EclipseRunnerMcpServer.class, context );
    }

    /** Records the forwarded arguments and answers with a running response, starting nothing. */
    private static final class RecordingJavaLaunchService extends JavaLaunchService
    {
        private String workingDirectory;
        private int timeout;
        private String mode;

        @Override
        public LaunchResponse runJavaApplication( String projectName, String mainClass,
                String programArgs, String vmArgs, String workingDirectory, int timeout )
        {
            this.workingDirectory = workingDirectory;
            this.timeout = timeout;
            this.mode = "run";
            return LaunchResponse.running( "AssistAI-Recorded", "run", projectName, mainClass, null,
                    false, 0, LaunchResponse.ProcessOutput.EMPTY, LaunchResponse.ProcessOutput.EMPTY );
        }

        @Override
        public LaunchResponse debugJavaApplication( String projectName, String mainClass,
                String programArgs, String vmArgs, String workingDirectory, int timeout )
        {
            this.workingDirectory = workingDirectory;
            this.timeout = timeout;
            this.mode = "debug";
            return LaunchResponse.running( "AssistAI-Recorded", "debug", projectName, mainClass, null,
                    false, 0, LaunchResponse.ProcessOutput.EMPTY, LaunchResponse.ProcessOutput.EMPTY );
        }
    }
}
