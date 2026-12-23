package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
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
import com.github.gradusnikov.eclipse.assistai.mcp.results.SearchReplaceResponse;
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
        writeFixtureFiles();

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

    @Test
    public void searchAndReplaceWithoutProjectNamesReplacesInBothProjects() throws Exception
    {
        service.searchAndReplace( token, "replaced", new String[] { "*.java" } );

        assertEquals( "public class Alpha { String marker = \"replaced\"; }\n",
                text( projectA.getFile( "src/Alpha.java" ) ) );
        assertEquals( "public class Beta { String marker = \"replaced\"; }\n",
                text( projectB.getFile( "src/Beta.java" ) ) );
        assertEquals( notesContent(), text( projectA.getFile( "notes.txt" ) ) );
        assertEquals( notesContent(), text( projectB.getFile( "notes.txt" ) ) );
    }

    @Test
    public void searchAndReplaceProjectNamesLeavesOtherProjectsUntouched() throws Exception
    {
        byte[] betaBefore = bytes( projectB.getFile( "src/Beta.java" ) );
        byte[] notesBBefore = bytes( projectB.getFile( "notes.txt" ) );

        List<SearchService.SearchAndReplaceResult> results = service.searchAndReplace( token, "replaced",
                new String[0], projectA.getName() );

        assertEquals( 2, results.size() );
        assertTrue( results.stream()
                .allMatch( result -> projectA.getName().equals( result.file().getProject().getName() ) ) );
        assertTrue( results.stream().allMatch( result -> result.replacementsMade() == 1 ) );
        assertEquals( "public class Alpha { String marker = \"replaced\"; }\n",
                text( projectA.getFile( "src/Alpha.java" ) ) );
        assertEquals( "marker=replaced\n", text( projectA.getFile( "notes.txt" ) ) );
        assertArrayEquals( betaBefore, bytes( projectB.getFile( "src/Beta.java" ) ) );
        assertArrayEquals( notesBBefore, bytes( projectB.getFile( "notes.txt" ) ) );
    }

    @Test
    public void searchAndReplaceProjectNamesAndFileNamePatternsCombine() throws Exception
    {
        byte[] betaBefore = bytes( projectB.getFile( "src/Beta.java" ) );
        byte[] notesABefore = bytes( projectA.getFile( "notes.txt" ) );
        byte[] notesBBefore = bytes( projectB.getFile( "notes.txt" ) );

        List<SearchService.SearchAndReplaceResult> results = service.searchAndReplace( token, "replaced",
                new String[] { "*.java" }, projectA.getName() );

        assertEquals( 1, results.size() );
        assertEquals( projectA.getName(), results.get( 0 ).file().getProject().getName() );
        assertEquals( "src/Alpha.java", results.get( 0 ).file().getProjectRelativePath().toString() );
        assertEquals( 1, results.get( 0 ).replacementsMade() );
        assertEquals( "public class Alpha { String marker = \"replaced\"; }\n",
                text( projectA.getFile( "src/Alpha.java" ) ) );
        assertArrayEquals( betaBefore, bytes( projectB.getFile( "src/Beta.java" ) ) );
        assertArrayEquals( notesABefore, bytes( projectA.getFile( "notes.txt" ) ) );
        assertArrayEquals( notesBBefore, bytes( projectB.getFile( "notes.txt" ) ) );
    }

    @Test
    public void searchAndReplaceBlankProjectNamesReplacesWholeWorkspace() throws Exception
    {
        for ( String projectNames : Arrays.asList( null, "", "   ", "\t\n" ) )
        {
            writeFixtureFiles();

            service.searchAndReplace( token, "replaced", new String[] { "*.java" }, projectNames );

            assertEquals( "public class Alpha { String marker = \"replaced\"; }\n",
                    text( projectA.getFile( "src/Alpha.java" ) ), "projectNames=" + projectNames );
            assertEquals( "public class Beta { String marker = \"replaced\"; }\n",
                    text( projectB.getFile( "src/Beta.java" ) ), "projectNames=" + projectNames );
        }
    }

    @Test
    public void searchAndReplaceUnknownProjectNameIsRejectedBeforeChangingFiles() throws Exception
    {
        String missing = "MissingSearchProject_" + UUID.randomUUID().toString().replace( "-", "" );
        byte[] alphaBefore = bytes( projectA.getFile( "src/Alpha.java" ) );
        byte[] betaBefore = bytes( projectB.getFile( "src/Beta.java" ) );
        byte[] notesBefore = bytes( projectA.getFile( "notes.txt" ) );

        IllegalArgumentException error = assertThrows( IllegalArgumentException.class,
                () -> service.searchAndReplace( token, "replaced", new String[0],
                        projectA.getName() + ", " + missing ) );

        assertEquals( "No such project: " + missing + ". Use listProjects for the exact names.", error.getMessage() );
        assertArrayEquals( alphaBefore, bytes( projectA.getFile( "src/Alpha.java" ) ) );
        assertArrayEquals( betaBefore, bytes( projectB.getFile( "src/Beta.java" ) ) );
        assertArrayEquals( notesBefore, bytes( projectA.getFile( "notes.txt" ) ) );
    }

    @Test
    public void searchAndReplaceClosedProjectNameIsRejectedBeforeChangingFiles() throws Exception
    {
        byte[] alphaBefore = bytes( projectA.getFile( "src/Alpha.java" ) );
        byte[] betaBefore = bytes( projectB.getFile( "src/Beta.java" ) );

        projectB.close( monitor );

        IllegalArgumentException error = assertThrows( IllegalArgumentException.class,
                () -> service.searchAndReplace( token, "replaced", new String[0],
                        projectA.getName() + ", " + projectB.getName() ) );

        assertEquals( "Closed, so it cannot be built: " + projectB.getName() + ". Use listProjects for the exact names.",
                error.getMessage() );
        assertArrayEquals( alphaBefore, bytes( projectA.getFile( "src/Alpha.java" ) ) );
        projectB.open( monitor );
        assertArrayEquals( betaBefore, bytes( projectB.getFile( "src/Beta.java" ) ) );
    }

    @Test
    public void searchAndReplaceToolDeclaresAndForwardsProjectNames() throws Exception
    {
        Method method = EclipseIntegrationsMcpServer.class.getMethod( "searchAndReplace", String.class, String.class,
                String.class, String.class );
        Tool tool = method.getAnnotation( Tool.class );
        assertTrue( tool.description().contains( "projectNames" ) );
        List<String> parameterNames = Arrays.stream( method.getParameters() )
                .filter( parameter -> parameter.isAnnotationPresent( ToolParam.class ) )
                .map( parameter -> parameter.getAnnotation( ToolParam.class ).name() )
                .toList();
        assertEquals( List.of( "containingText", "replacementText", "fileNamePatterns", "projectNames" ),
                parameterNames );

        EclipseIntegrationsMcpServer server = new EclipseIntegrationsMcpServer();
        var field = EclipseIntegrationsMcpServer.class.getDeclaredField( "searchService" );
        field.setAccessible( true );
        field.set( server, service );
        byte[] betaBefore = bytes( projectB.getFile( "src/Beta.java" ) );

        SearchReplaceResponse response = server.searchAndReplace( token, "replaced", "*.java", projectA.getName() );

        assertEquals( 1, response.filesChanged() );
        assertEquals( 1, response.totalReplacements() );
        assertEquals( projectA.getName(), response.files().get( 0 ).projectName() );
        assertEquals( "src/Alpha.java", response.files().get( 0 ).filePath() );
        assertArrayEquals( betaBefore, bytes( projectB.getFile( "src/Beta.java" ) ) );
    }

    private static Method method( String name ) throws NoSuchMethodException
    {
        return EclipseIntegrationsMcpServer.class.getMethod( name, String.class, String.class, String.class, String.class );
    }

    private void writeFixtureFiles() throws CoreException
    {
        write( projectA, "src/Alpha.java", sourceContent( "Alpha" ) );
        write( projectA, "notes.txt", notesContent() );
        write( projectB, "src/Beta.java", sourceContent( "Beta" ) );
        write( projectB, "notes.txt", notesContent() );
    }

    private String sourceContent( String className )
    {
        return "public class " + className + " { String marker = \"" + token + "\"; }\n";
    }

    private String notesContent()
    {
        return "marker=" + token + "\n";
    }

    private static byte[] bytes( IFile file ) throws CoreException, IOException
    {
        try ( InputStream in = file.getContents() )
        {
            return in.readAllBytes();
        }
    }

    private static String text( IFile file ) throws CoreException, IOException
    {
        return new String( bytes( file ), StandardCharsets.UTF_8 );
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
        ByteArrayInputStream source = new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) );
        if ( file.exists() )
        {
            file.setContents( source, true, false, monitor );
        }
        else
        {
            file.create( source, true, monitor );
        }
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
