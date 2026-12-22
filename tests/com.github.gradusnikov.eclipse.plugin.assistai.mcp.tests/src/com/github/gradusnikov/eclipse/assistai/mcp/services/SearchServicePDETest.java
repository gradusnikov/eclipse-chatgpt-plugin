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
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.jdt.core.JavaCore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.results.SearchResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.servers.EclipseIntegrationsMcpServer;
import com.github.gradusnikov.eclipse.assistai.services.AiIgnoreService;

public class SearchServicePDETest
{
    private final IWorkspace workspace = ResourcesPlugin.getWorkspace();
    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private final List<IProject> projects = new ArrayList<>();

    private IProject projectA;
    private IProject projectB;
    private String token;
    private SearchService service;

    @BeforeEach
    public void beforeEach() throws Exception
    {
        token = "SEARCH_SCOPE_TOKEN_" + UUID.randomUUID().toString().replace( "-", "" );
        projectA = createJavaProject( "SearchScopeA" );
        projectB = createJavaProject( "SearchScopeB" );
        write( projectA, "src/Alpha.java", "public class Alpha { String marker = \"" + token + "\"; }\n" );
        write( projectA, "notes.txt", "marker=" + token + "\n" );
        write( projectB, "src/Beta.java", "public class Beta { String marker = \"" + token + "\"; }\n" );
        write( projectB, "notes.txt", "marker=" + token + "\n" );

        IEclipseContext context = EclipseContextFactory.create();
        context.set( ILog.class, Activator.getDefault().getLog() );
        context.set( AiIgnoreService.class, ContextInjectionFactory.make( AiIgnoreService.class, context ) );
        service = ContextInjectionFactory.make( SearchService.class, context );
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
    public void searchWithoutProjectNamesFindsMatchesInBothProjects()
    {
        assertEquals( allLocations(), locations( service.fileSearch( token ) ) );
    }

    @Test
    public void projectNamesNarrowsFileSearch()
    {
        assertEquals( projectALocations(), locations( service.fileSearch( token, new String[0], projectA.getName() ) ) );
    }

    @Test
    public void fileSearchRegExpUsesProjectNamesScope()
    {
        assertEquals( allLocations(), locations( service.fileSearchRegExp( token ) ) );
        assertEquals( projectBLocations(), locations( service.fileSearchRegExp( token, new String[0], projectB.getName() ) ) );
    }

    @Test
    public void projectNamesAndFileNamePatternsCombine()
    {
        assertEquals( List.of( projectA.getName() + "/src/Alpha.java" ),
                locations( service.fileSearch( token, new String[] { "*.java" }, projectA.getName() ) ) );
        assertEquals( List.of( projectA.getName() + "/src/Alpha.java", projectB.getName() + "/src/Beta.java" ),
                locations( service.fileSearch( token, new String[] { "*.java" }, null ) ) );
    }

    @Test
    public void blankProjectNamesSearchWholeWorkspace()
    {
        for ( String projectNames : Arrays.asList( null, "", "   ", "\t\n" ) )
        {
            assertEquals( allLocations(), locations( service.fileSearch( token, new String[0], projectNames ) ),
                    "projectNames=" + projectNames );
        }
    }

    @Test
    public void projectNamesAreTrimmedDeduplicatedAndSkipEmptyEntries()
    {
        List<SearchService.SearchResult> once = service.fileSearch( token, new String[0], projectA.getName() );
        List<SearchService.SearchResult> padded = service.fileSearch( token, new String[0],
                " , " + projectA.getName() + " , , " + projectA.getName() + " , " );

        assertEquals( locations( once ), locations( padded ) );
        assertEquals( projectALocations(), locations( padded ) );

        IllegalArgumentException error = assertThrows( IllegalArgumentException.class,
                () -> service.fileSearch( token, new String[0], " , " ) );
        assertEquals( "projectNames names no project: ' , '.", error.getMessage() );
    }

    @Test
    public void unknownProjectNameIsRejected()
    {
        String missing = "MissingSearchProject_" + UUID.randomUUID().toString().replace( "-", "" );
        IllegalArgumentException error = assertThrows( IllegalArgumentException.class,
                () -> service.fileSearch( token, new String[0], projectA.getName() + ", " + missing ) );

        assertEquals( "No such project: " + missing + ". Use listProjects for the exact names.", error.getMessage() );
    }

    @Test
    public void closedProjectNameIsRejected() throws CoreException
    {
        projectB.close( monitor );

        IllegalArgumentException error = assertThrows( IllegalArgumentException.class,
                () -> service.fileSearch( token, new String[0], projectB.getName() ) );

        assertEquals( "Closed, so it cannot be built: " + projectB.getName() + ". Use listProjects for the exact names.",
                error.getMessage() );
    }

    @Test
    public void toolsDeclareProjectNamesFilter() throws Exception
    {
        for ( String methodName : List.of( "fileSearch", "fileSearchRegExp" ) )
        {
            Method method = method( methodName );
            Tool tool = method.getAnnotation( Tool.class );
            assertTrue( tool.description().contains( "projectNames" ), methodName );
            List<String> parameterNames = Arrays.stream( method.getParameters() )
                    .filter( parameter -> parameter.isAnnotationPresent( ToolParam.class ) )
                    .map( parameter -> parameter.getAnnotation( ToolParam.class ).name() )
                    .toList();
            assertEquals( List.of( methodName.equals( "fileSearch" ) ? "containingText" : "pattern",
                    "fileNamePatterns", "projectNames", "maxResults" ), parameterNames );
        }
    }

    @Test
    public void toolsForwardProjectNamesAndFileNamePatternsToSearchService() throws Exception
    {
        EclipseIntegrationsMcpServer server = new EclipseIntegrationsMcpServer();
        var field = EclipseIntegrationsMcpServer.class.getDeclaredField( "searchService" );
        field.setAccessible( true );
        field.set( server, service );

        SearchResponse search = server.fileSearch( token, null, projectA.getName(), null );
        assertEquals( 2, search.totalMatches() );
        assertEquals( 2, search.filesMatched() );
        assertTrue( search.matches().stream().allMatch( match -> projectA.getName().equals( match.projectName() ) ) );

        SearchResponse regex = server.fileSearchRegExp( token, "*.java", projectA.getName(), null );
        assertEquals( 1, regex.totalMatches() );
        assertTrue( regex.matches().stream().allMatch( match -> projectA.getName().equals( match.projectName() )
                && "src/Alpha.java".equals( match.filePath() ) ) );
    }

    private static Method method( String name ) throws NoSuchMethodException
    {
        return EclipseIntegrationsMcpServer.class.getMethod( name, String.class, String.class, String.class, String.class );
    }

    private IProject createJavaProject( String name ) throws CoreException
    {
        IProject project = workspace.getRoot().getProject( name + "_" + UUID.randomUUID().toString().replace( "-", "" ) );
        project.create( monitor );
        project.open( monitor );
        IProjectDescription description = project.getDescription();
        description.setNatureIds( new String[] { JavaCore.NATURE_ID } );
        project.setDescription( description, monitor );
        project.getFolder( "src" ).create( true, true, monitor );
        projects.add( project );
        return project;
    }

    private void write( IProject project, String path, String content ) throws CoreException
    {
        IFile file = project.getFile( path );
        file.create( new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) ), true, monitor );
    }

    private List<String> allLocations()
    {
        return List.of(
                projectA.getName() + "/notes.txt",
                projectA.getName() + "/src/Alpha.java",
                projectB.getName() + "/notes.txt",
                projectB.getName() + "/src/Beta.java" );
    }

    private List<String> projectALocations()
    {
        return List.of( projectA.getName() + "/notes.txt", projectA.getName() + "/src/Alpha.java" );
    }

    private List<String> projectBLocations()
    {
        return List.of( projectB.getName() + "/notes.txt", projectB.getName() + "/src/Beta.java" );
    }

    private static List<String> locations( List<SearchService.SearchResult> results )
    {
        return results.stream()
                .map( result -> result.file().getProject().getName() + "/"
                        + result.file().getProjectRelativePath().toString() )
                .sorted()
                .toList();
    }
}
