package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.results.FileListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.servers.EclipseIntegrationsMcpServer;
import com.github.gradusnikov.eclipse.assistai.services.AiIgnoreService;

public class ResourceServiceFindFilesPDETest
{
    private static final String JAVA_A  = "FindFilesScopeAlpha.java";
    private static final String JAVA_B  = "FindFilesScopeBeta.java";
    private static final String TEXT_A  = "FindFilesScopeAlpha.txt";
    private static final String TEXT_B  = "FindFilesScopeBeta.txt";

    private final IWorkspace         workspace = ResourcesPlugin.getWorkspace();
    private final NullProgressMonitor monitor  = new NullProgressMonitor();
    private final List<IProject>     projects  = new ArrayList<>();

    private IProject        projectA;
    private IProject        projectB;
    private ResourceService service;

    @BeforeEach
    public void beforeEach() throws Exception
    {
        projectA = createProject( "FindFilesScopeA" );
        projectB = createProject( "FindFilesScopeB" );
        write( projectA, JAVA_A, "class FindFilesScopeAlpha {}\n" );
        write( projectA, TEXT_A, "alpha\n" );
        write( projectB, JAVA_B, "class FindFilesScopeBeta {}\n" );
        write( projectB, TEXT_B, "beta\n" );

        IEclipseContext context = EclipseContextFactory.create();
        context.set( ILog.class, Activator.getDefault().getLog() );
        context.set( AiIgnoreService.class, ContextInjectionFactory.make( AiIgnoreService.class, context ) );
        service = ContextInjectionFactory.make( ResourceService.class, context );
    }

    @AfterEach
    public void afterEach() throws CoreException
    {
        for ( IProject project : projects )
        {
            if ( project.exists() )
            {
                project.delete( true, true, monitor );
            }
        }
        projects.clear();
    }

    @Test
    public void findFilesWithoutProjectNamesFindsMatchesInBothProjects()
    {
        List<String> expected = List.of( location( projectA, JAVA_A ), location( projectB, JAVA_B ) );

        assertEquals( expected,
                locations( service.findFiles( new String[] { "FindFilesScope*.java" }, null, null ) ) );
        assertEquals( expected,
                locations( service.findFiles( new String[] { "FindFilesScope*.java" }, null ) ) );
    }

    @Test
    public void findFilesProjectNamesNarrowsToTheNamedProject()
    {
        assertEquals( List.of( location( projectA, JAVA_A ), location( projectA, TEXT_A ) ),
                locations( service.findFiles( new String[] { "FindFilesScope*" }, projectA.getName(), null ) ) );
        assertEquals( List.of( location( projectB, JAVA_B ), location( projectB, TEXT_B ) ),
                locations( service.findFiles( new String[] { "FindFilesScope*" }, projectB.getName(), null ) ) );
    }

    @Test
    public void findFilesProjectNamesAndFileNamePatternsCombine()
    {
        assertEquals( List.of( location( projectA, JAVA_A ) ),
                locations( service.findFiles( new String[] { "FindFilesScope*.java" }, projectA.getName(), null ) ) );
        assertEquals( List.of( location( projectA, JAVA_A ), location( projectB, JAVA_B ) ),
                locations( service.findFiles( new String[] { "FindFilesScope*.java" }, null, null ) ) );
    }

    @Test
    public void findFilesBlankProjectNamesSearchWholeWorkspace()
    {
        List<String> expected = List.of( location( projectA, JAVA_A ), location( projectB, JAVA_B ) );

        for ( String projectNames : Arrays.asList( null, "", "   ", "\t\n" ) )
        {
            assertEquals( expected,
                    locations( service.findFiles( new String[] { "FindFilesScope*.java" }, projectNames, null ) ),
                    "projectNames=" + projectNames );
        }
    }

    @Test
    public void findFilesProjectNamesAreTrimmedDeduplicatedAndSkipEmptyEntries()
    {
        assertEquals( List.of( location( projectA, JAVA_A ) ),
                locations( service.findFiles( new String[] { "FindFilesScope*.java" },
                        " , " + projectA.getName() + " , , " + projectA.getName() + " , ", null ) ) );

        IllegalArgumentException error = assertThrows( IllegalArgumentException.class,
                () -> service.findFiles( new String[] { "FindFilesScope*.java" }, " , ", null ) );
        assertEquals( "projectNames names no project: ' , '.", error.getMessage() );
    }

    @Test
    public void findFilesUnknownProjectNameIsRejected()
    {
        String missing = "MissingFindFilesProject_" + UUID.randomUUID().toString().replace( "-", "" );
        IllegalArgumentException error = assertThrows( IllegalArgumentException.class,
                () -> service.findFiles( new String[] { "FindFilesScope*" }, projectA.getName() + ", " + missing,
                        null ) );

        assertEquals( "No such project: " + missing + ". Use listProjects for the exact names.", error.getMessage() );
    }

    @Test
    public void findFilesClosedProjectNameIsRejected() throws CoreException
    {
        projectB.close( monitor );

        IllegalArgumentException error = assertThrows( IllegalArgumentException.class,
                () -> service.findFiles( new String[] { "FindFilesScope*" },
                        projectA.getName() + ", " + projectB.getName(), null ) );

        assertEquals( "Closed, so it cannot be built: " + projectB.getName() + ". Use listProjects for the exact names.",
                error.getMessage() );
    }

    @Test
    public void findFilesToolDeclaresAndForwardsProjectNames() throws Exception
    {
        Method method = EclipseIntegrationsMcpServer.class.getMethod( "findFiles", String.class, String.class,
                String.class );
        Tool tool = method.getAnnotation( Tool.class );
        assertTrue( tool.description().contains( "projectNames" ) );
        List<String> parameterNames = Arrays.stream( method.getParameters() )
                .filter( parameter -> parameter.isAnnotationPresent( ToolParam.class ) )
                .map( parameter -> parameter.getAnnotation( ToolParam.class ).name() )
                .toList();
        assertEquals( List.of( "fileNamePatterns", "projectNames", "maxResults" ), parameterNames );

        EclipseIntegrationsMcpServer server = new EclipseIntegrationsMcpServer();
        var field = EclipseIntegrationsMcpServer.class.getDeclaredField( "resourceService" );
        field.setAccessible( true );
        field.set( server, service );

        FileListResponse scoped = server.findFiles( "FindFilesScope*", projectA.getName(), null );
        assertEquals( 2, scoped.totalFiles() );
        assertTrue( scoped.files().stream().allMatch( file -> projectA.getName().equals( file.projectName() ) ) );

        FileListResponse unscoped = server.findFiles( "FindFilesScope*.java", null, null );
        assertEquals( 2, unscoped.totalFiles() );
        assertEquals( List.of( JAVA_A, JAVA_B ), unscoped.files().stream()
                .map( FileListResponse.WorkspaceFile::filePath )
                .sorted()
                .toList() );
    }

    private IProject createProject( String baseName ) throws CoreException
    {
        IProject project = workspace.getRoot()
                .getProject( baseName + "_" + UUID.randomUUID().toString().replace( "-", "" ) );
        project.create( monitor );
        project.open( monitor );
        projects.add( project );
        return project;
    }

    private void write( IProject project, String path, String content ) throws CoreException
    {
        IFile file = project.getFile( path );
        file.create( new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) ), true, monitor );
    }

    private static String location( IProject project, String file )
    {
        return project.getName() + "/" + file;
    }

    private static List<String> locations( List<String> workspacePaths )
    {
        return workspacePaths.stream()
                .map( path -> path.startsWith( "/" ) ? path.substring( 1 ) : path )
                .sorted()
                .toList();
    }
}
