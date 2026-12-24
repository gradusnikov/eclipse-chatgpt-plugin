package com.github.gradusnikov.eclipse.plugin.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.egit.core.op.ConnectProviderOperation;
import org.eclipse.egit.core.project.RepositoryMapping;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.storage.file.FileBasedConfig;
import org.eclipse.jgit.util.FS;
import org.eclipse.jgit.util.SystemReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.GitConfigResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.GitResponsesPDETest;
import com.github.gradusnikov.eclipse.assistai.mcp.servers.EclipseGitMcpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.services.EditorService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.GitService;
import com.github.gradusnikov.eclipse.assistai.tools.UISynchronizeCallable;

/**
 * {@link GitService#gitConfig(String, String, String, boolean)} and the {@code gitConfig}
 * tool against a real repository. Keys are unique per test so a value in the host's
 * user/global configuration can never interfere, and the tests never write outside the
 * repository's own local configuration.
 */
public class GitServiceConfigPDETest
{
    private static final String TEST_PROJECT_NAME = "GitConfigTestProject";
    private static final NullProgressMonitor monitor = new NullProgressMonitor();

    private Path root;
    private File repoDir;
    private File baseConfigFile;
    private SystemReader originalSystemReader;
    private IProject project;
    private Git git;
    private GitService service;
    private EclipseGitMcpServer server;
    private final List<String> createdKeys = new ArrayList<>();

    @BeforeEach
    public void beforeEach() throws Exception
    {
        root = Files.createTempDirectory( "assistai-git-config" );
        baseConfigFile = root.resolve( "base.gitconfig" ).toFile();
        Files.writeString( baseConfigFile.toPath(), "", StandardCharsets.UTF_8 );
        originalSystemReader = SystemReader.getInstance();
        SystemReader.setInstance( new SystemReader.Delegate( originalSystemReader )
        {
            @Override
            public FileBasedConfig openUserConfig( Config parent, FS fs )
            {
                return new FileBasedConfig( parent, baseConfigFile, fs );
            }
        } );
        repoDir = root.resolve( "repo" ).toFile();
        repoDir.mkdirs();

        git = Git.init().setDirectory( repoDir ).setInitialBranch( "master" ).call();
        // The fixture must materialize the same bytes on every host, whatever the global core.autocrlf says.
        StoredConfig config = git.getRepository().getConfig();
        config.setString( "core", null, "autocrlf", "false" );
        config.setString( "core", null, "eol", "lf" );
        config.save();
        git.getRepository().updateRef( Constants.HEAD ).link( Constants.R_HEADS + "master" );
        Files.writeString( new File( repoDir, "README.md" ).toPath(), "# Repository\n", StandardCharsets.UTF_8 );
        commitAll( "Initial commit" );

        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        project = workspace.getRoot().getProject( TEST_PROJECT_NAME );
        if ( project.exists() )
        {
            project.delete( true, true, monitor );
        }
        IProjectDescription description = workspace.newProjectDescription( TEST_PROJECT_NAME );
        description.setLocation( IPath.fromOSString( repoDir.getAbsolutePath() ) );
        project.create( description, monitor );
        project.open( monitor );
        new ConnectProviderOperation( project, git.getRepository().getDirectory() ).execute( monitor );
        project.refreshLocal( IResource.DEPTH_INFINITE, monitor );

        IEclipseContext context = EclipseContextFactory.create();
        context.set( ILog.class, Activator.getDefault().getLog() );
        context.set( UISynchronize.class, new UISynchronize()
        {
            @Override
            public void syncExec( Runnable runnable )
            {
                runnable.run();
            }

            @Override
            public void asyncExec( Runnable runnable )
            {
                runnable.run();
            }

            @Override
            protected boolean dispatchEvents()
            {
                return true;
            }

            @Override
            protected void showBusyWhile( Runnable runnable )
            {
                runnable.run();
            }

            @Override
            protected boolean isUIThread( Thread thread )
            {
                return true;
            }
        } );
        context.set( UISynchronizeCallable.class, ContextInjectionFactory.make( UISynchronizeCallable.class, context ) );
        context.set( EditorService.class, ContextInjectionFactory.make( EditorService.class, context ) );
        service = ContextInjectionFactory.make( GitService.class, context );
        context.set( GitService.class, service );
        server = ContextInjectionFactory.make( EclipseGitMcpServer.class, context );
    }

    @AfterEach
    public void afterEach() throws Exception
    {
        if ( originalSystemReader != null )
        {
            SystemReader.setInstance( originalSystemReader );
            originalSystemReader = null;
        }
        if ( service != null )
        {
            for ( String key : createdKeys )
            {
                try
                {
                    service.gitConfig( TEST_PROJECT_NAME, key, null, true );
                }
                catch ( RuntimeException e )
                {
                    // Best effort: the repository is deleted below in any case.
                }
            }
        }
        createdKeys.clear();
        if ( git != null )
        {
            git.close();
        }
        if ( project != null && project.exists() )
        {
            // Let whatever EGit/resource-change jobs the unmap or earlier operations
            // queued actually finish before the project disappears underneath them.
            GitResponsesPDETest.waitForPendingJobsAndUnmapToAvoidExceptions( project );

            for ( int attempt = 0; attempt < 5; attempt++ )
            {
                try
                {
                    project.delete( true, true, monitor );
                    break;
                }
                catch ( Exception e )
                {
                    if ( attempt == 4 )
                    {
                        throw e;
                    }
                    Thread.sleep( 500 );
                }
            }
        }
        if ( root != null )
        {
            deleteRecursively( root );
        }
    }

    private void commitAll( String message ) throws Exception
    {
        git.add().addFilepattern( "." ).call();
        git.add().setUpdate( true ).addFilepattern( "." ).call();
        git.commit()
                .setMessage( message )
                .setAuthor( "AssistAI Tests", "assistai-tests@example.invalid" )
                .setCommitter( "AssistAI Tests", "assistai-tests@example.invalid" )
                .call();
    }

    private static void deleteRecursively( Path directory ) throws IOException
    {
        if ( !Files.exists( directory ) )
        {
            return;
        }
        try ( Stream<Path> paths = Files.walk( directory ) )
        {
            paths.sorted( Comparator.reverseOrder() ).forEach( path -> path.toFile().delete() );
        }
    }

    private String newKeyName()
    {
        return UUID.randomUUID().toString().replace( "-", "" );
    }

    private String uniqueKey()
    {
        String key = "assistaitest." + newKeyName() + ".value";
        createdKeys.add( key );
        return key;
    }

    private String uniqueSectionKey()
    {
        String key = "assistaitest" + newKeyName() + ".value";
        createdKeys.add( key );
        return key;
    }

    private static String sectionOf( String key )
    {
        return key.substring( 0, key.indexOf( '.' ) );
    }

    private File configFile()
    {
        return new File( git.getRepository().getDirectory(), "config" );
    }

    private String readConfigFile() throws IOException
    {
        return Files.readString( configFile().toPath(), StandardCharsets.UTF_8 );
    }

    @Test
    public void readingAnUnsetKeyReportsNullAndEmptyValues()
    {
        String key = uniqueKey();

        GitConfigResponse response = service.gitConfig( TEST_PROJECT_NAME, key, null, false );

        assertEquals( key, response.key() );
        assertNull( response.value() );
        assertTrue( response.values().isEmpty() );
        assertNull( response.localValue() );
        assertFalse( response.changed() );
        assertTrue( response.diagnostics().isEmpty(), response.diagnostics().toString() );
    }

    @Test
    public void settingAKeyPersistsItToTheLocalConfigAndReadingShowsIt() throws Exception
    {
        String key = uniqueKey();
        String value = "written-" + newKeyName();

        GitConfigResponse written = service.gitConfig( TEST_PROJECT_NAME, key, value, false );

        assertTrue( written.changed(), written.diagnostics().toString() );
        assertEquals( value, written.value() );
        assertEquals( List.of( value ), written.values() );
        assertEquals( value, written.localValue() );
        assertTrue( written.diagnostics().isEmpty(), written.diagnostics().toString() );
        assertTrue( readConfigFile().contains( value ), "the write must be persisted to the repository's config file" );

        GitConfigResponse read = service.gitConfig( TEST_PROJECT_NAME, key, null, false );

        assertEquals( key, read.key() );
        assertEquals( value, read.value() );
        assertEquals( List.of( value ), read.values() );
        assertEquals( value, read.localValue() );
        assertFalse( read.changed() );
        assertTrue( read.diagnostics().isEmpty(), read.diagnostics().toString() );
    }

    @Test
    public void settingTheSameValueAgainIsNotAChange()
    {
        String key = uniqueKey();
        String value = "same-" + newKeyName();
        service.gitConfig( TEST_PROJECT_NAME, key, value, false );

        GitConfigResponse again = service.gitConfig( TEST_PROJECT_NAME, key, value, false );

        assertFalse( again.changed() );
        assertEquals( value, again.value() );
        assertEquals( value, again.localValue() );
        assertEquals( List.of( value ), again.values() );
    }

    @Test
    public void unsettingRemovesTheLocalValueAndReportsTheChangeOnce() throws Exception
    {
        String key = uniqueKey();
        String value = "removed-" + newKeyName();
        service.gitConfig( TEST_PROJECT_NAME, key, value, false );

        GitConfigResponse unset = service.gitConfig( TEST_PROJECT_NAME, key, null, true );

        assertTrue( unset.changed(), unset.diagnostics().toString() );
        assertNull( unset.value() );
        assertTrue( unset.values().isEmpty() );
        assertNull( unset.localValue() );
        assertFalse( readConfigFile().contains( value ), "the local value must be removed from the config file" );

        GitConfigResponse read = service.gitConfig( TEST_PROJECT_NAME, key, null, false );
        assertNull( read.value() );
        assertNull( read.localValue() );

        GitConfigResponse secondUnset = service.gitConfig( TEST_PROJECT_NAME, key, null, true );
        assertFalse( secondUnset.changed() );
        assertNull( secondUnset.value() );
    }

    @Test
    public void aMultiValuedKeyReturnsEveryValueInOrder() throws Exception
    {
        String section = "assistaitest";
        String subsection = newKeyName();
        String name = "multi";
        String key = section + "." + subsection + "." + name;
        createdKeys.add( key );
        StoredConfig config = git.getRepository().getConfig();
        config.setStringList( section, subsection, name, List.of( "first", "second" ) );
        config.save();

        GitConfigResponse response = service.gitConfig( TEST_PROJECT_NAME, key, null, false );

        assertEquals( List.of( "first", "second" ), response.values() );
        assertEquals( "second", response.value() );
        assertEquals( "second", response.localValue() );
        assertFalse( response.changed() );
        assertTrue( response.diagnostics().isEmpty(), response.diagnostics().toString() );
    }

    @Test
    public void valueTogetherWithUnsetIsRejected()
    {
        String key = uniqueKey();

        IllegalArgumentException error = assertThrows( IllegalArgumentException.class,
                () -> service.gitConfig( TEST_PROJECT_NAME, key, "not-written", true ) );

        assertTrue( error.getMessage().contains( "either" ), error.getMessage() );
        assertNull( service.gitConfig( TEST_PROJECT_NAME, key, null, false ).value() );
    }

    @Test
    public void emptyBlankAndMalformedKeysAreRejectedBeforeTheConfigIsTouched() throws Exception
    {
        String before = readConfigFile();

        assertThrows( IllegalArgumentException.class,
                () -> service.gitConfig( TEST_PROJECT_NAME, null, "not-written", false ) );
        for ( String key : List.of( "", "   ", "noDot", ".name", "section.", "sec tion.name", "section.na me",
                "section.na_me", "section.1name" ) )
        {
            assertThrows( IllegalArgumentException.class,
                    () -> service.gitConfig( TEST_PROJECT_NAME, key, "not-written", false ), "key: '" + key + "'" );
        }

        assertEquals( before, readConfigFile(), "a rejected key must not touch the config" );
    }

    @Test
    public void theGitConfigToolDeclaresItsParametersAndForwardsToTheService() throws Exception
    {
        Method toolMethod = null;
        Tool toolAnnotation = null;
        for ( Method method : EclipseGitMcpServer.class.getDeclaredMethods() )
        {
            Tool tool = method.getAnnotation( Tool.class );
            if ( tool != null && "gitConfig".equals( tool.name() ) )
            {
                toolMethod = method;
                toolAnnotation = tool;
            }
        }
        assertNotNull( toolMethod, "eclipse-git must expose a gitConfig tool" );
        assertEquals( GitConfigResponse.class, toolMethod.getReturnType() );
        assertEquals( "object", toolAnnotation.type() );
        assertTrue( toolAnnotation.description().contains( "credentials" ), toolAnnotation.description() );
        assertTrue( toolAnnotation.description().contains( "local" ), toolAnnotation.description() );

        Parameter[] parameters = toolMethod.getParameters();
        assertEquals( 4, parameters.length );
        for ( Parameter parameter : parameters )
        {
            assertEquals( String.class, parameter.getType() );
        }
        assertParameter( parameters[0], "projectName", "string", true );
        assertParameter( parameters[1], "key", "string", true );
        assertParameter( parameters[2], "value", "string", false );
        assertParameter( parameters[3], "unset", "boolean", false );

        String key = uniqueKey();
        GitConfigResponse written = server.gitConfig( TEST_PROJECT_NAME, key, "via-server", null );
        assertTrue( written.changed() );
        assertEquals( "via-server", written.value() );
        assertEquals( "via-server", server.gitConfig( TEST_PROJECT_NAME, key, null, null ).value() );
        assertFalse( server.gitConfig( TEST_PROJECT_NAME, key, "via-server", "false" ).changed() );
        GitConfigResponse removed = server.gitConfig( TEST_PROJECT_NAME, key, null, "true" );
        assertTrue( removed.changed() );
        assertNull( server.gitConfig( TEST_PROJECT_NAME, key, null, "false" ).value() );
    }

    @Test
    public void aBaseConfigValueIsInheritedUntilTheLocalConfigOverridesIt() throws Exception
    {
        String key = uniqueSectionKey();
        String section = sectionOf( key );
        Files.writeString( baseConfigFile.toPath(),
                "[" + section + "]\n\tvalue = base-first\n\tvalue = base-second\n", StandardCharsets.UTF_8 );
        StoredConfig base = (StoredConfig) RepositoryMapping.getMapping( project )
                .getRepository().getConfig().getBaseConfig();
        assertNotNull( base, "the repository config must have the fixture's user config as its base" );
        base.load();

        GitConfigResponse inherited = service.gitConfig( TEST_PROJECT_NAME, key, null, false );

        assertEquals( key, inherited.key() );
        assertEquals( List.of( "base-first", "base-second" ), inherited.values() );
        assertEquals( "base-second", inherited.value() );
        assertNull( inherited.localValue() );
        assertFalse( inherited.changed() );
        assertTrue( inherited.diagnostics().isEmpty(), inherited.diagnostics().toString() );

        GitConfigResponse written = service.gitConfig( TEST_PROJECT_NAME, key, "local", false );

        assertTrue( written.changed(), written.diagnostics().toString() );
        assertEquals( List.of( "base-first", "base-second", "local" ), written.values() );
        assertEquals( "local", written.value() );
        assertEquals( "local", written.localValue() );
        assertTrue( written.diagnostics().isEmpty(), written.diagnostics().toString() );

        GitConfigResponse removed = service.gitConfig( TEST_PROJECT_NAME, key, null, true );

        assertTrue( removed.changed(), removed.diagnostics().toString() );
        assertEquals( List.of( "base-first", "base-second" ), removed.values() );
        assertEquals( "base-second", removed.value() );
        assertNull( removed.localValue() );
    }

    @Test
    public void emptyValuesReadAndWrittenAsEmptyStrings() throws Exception
    {
        String assignedKey = uniqueSectionKey();
        String quotedKey = uniqueSectionKey();
        Files.writeString( configFile().toPath(),
                readConfigFile()
                        + "[" + sectionOf( assignedKey ) + "]\n\tvalue =\n"
                        + "[" + sectionOf( quotedKey ) + "]\n\tvalue = \"\"\n",
                StandardCharsets.UTF_8 );

        GitConfigResponse assigned = service.gitConfig( TEST_PROJECT_NAME, assignedKey, null, false );

        assertEquals( List.of( "" ), assigned.values() );
        assertEquals( "", assigned.value() );
        assertEquals( "", assigned.localValue() );
        assertFalse( assigned.changed() );
        assertTrue( assigned.diagnostics().isEmpty(), assigned.diagnostics().toString() );

        GitConfigResponse quoted = service.gitConfig( TEST_PROJECT_NAME, quotedKey, null, false );

        assertEquals( List.of( "" ), quoted.values() );
        assertEquals( "", quoted.value() );
        assertEquals( "", quoted.localValue() );
        assertFalse( quoted.changed() );

        String writtenKey = uniqueSectionKey();
        GitConfigResponse written = service.gitConfig( TEST_PROJECT_NAME, writtenKey, "", false );

        assertTrue( written.changed(), written.diagnostics().toString() );
        assertEquals( List.of( "" ), written.values() );
        assertEquals( "", written.value() );
        assertEquals( "", written.localValue() );
        assertTrue( readConfigFile().contains( sectionOf( writtenKey ) ) );

        GitConfigResponse read = service.gitConfig( TEST_PROJECT_NAME, writtenKey, null, false );

        assertEquals( List.of( "" ), read.values() );
        assertEquals( "", read.value() );
        assertEquals( "", read.localValue() );
        assertFalse( read.changed() );

        GitConfigResponse removed = service.gitConfig( TEST_PROJECT_NAME, writtenKey, null, true );

        assertTrue( removed.changed() );
        assertTrue( removed.values().isEmpty() );
        assertNull( removed.value() );
        assertNull( removed.localValue() );
    }

    @Test
    public void aFailedSaveIsReportedAndLeavesTheStoredValueIntact() throws Exception
    {
        String key = uniqueSectionKey();
        String original = "keep-" + newKeyName();
        service.gitConfig( TEST_PROJECT_NAME, key, original, false );
        Path lock = new File( git.getRepository().getDirectory(), "config.lock" ).toPath();
        try
        {
            Files.writeString( lock, "", StandardCharsets.UTF_8 );

            GitConfigResponse failedSet = service.gitConfig( TEST_PROJECT_NAME, key, "phantom-" + newKeyName(), false );

            assertFalse( failedSet.changed() );
            assertEquals( 1, failedSet.diagnostics().size(), failedSet.diagnostics().toString() );
            assertEquals( DiagnosticCode.INTERNAL_ERROR, failedSet.diagnostics().get( 0 ).code() );
            assertTrue( readConfigFile().contains( original ) );
            assertFalse( readConfigFile().contains( "phantom-" ) );

            GitConfigResponse failedUnset = service.gitConfig( TEST_PROJECT_NAME, key, null, true );

            assertFalse( failedUnset.changed() );
            assertEquals( 1, failedUnset.diagnostics().size(), failedUnset.diagnostics().toString() );
            assertEquals( DiagnosticCode.INTERNAL_ERROR, failedUnset.diagnostics().get( 0 ).code() );
            assertTrue( readConfigFile().contains( original ) );

            GitConfigResponse read = service.gitConfig( TEST_PROJECT_NAME, key, null, false );

            assertEquals( original, read.value() );
            assertEquals( original, read.localValue() );
            assertEquals( List.of( original ), read.values() );
            assertFalse( read.changed() );
            assertTrue( read.diagnostics().isEmpty(), read.diagnostics().toString() );
        }
        finally
        {
            Files.deleteIfExists( lock );
        }

        String retriedValue = "phantom-" + newKeyName();
        GitConfigResponse retried = service.gitConfig( TEST_PROJECT_NAME, key, retriedValue, false );

        assertTrue( retried.changed(), retried.diagnostics().toString() );
        assertEquals( retriedValue, retried.value() );
        assertTrue( readConfigFile().contains( retriedValue ) );
    }

    @Test
    public void aValueWithNulIsRejectedBeforeTheConfigIsTouched() throws Exception
    {
        String key = uniqueSectionKey();
        String original = "keep-" + newKeyName();
        service.gitConfig( TEST_PROJECT_NAME, key, original, false );
        String before = readConfigFile();

        IllegalArgumentException error = assertThrows( IllegalArgumentException.class,
                () -> service.gitConfig( TEST_PROJECT_NAME, key, "bad" + '\0' + "value", false ) );

        assertTrue( error.getMessage().contains( "NUL" ), error.getMessage() );
        assertEquals( before, readConfigFile() );
        GitConfigResponse read = service.gitConfig( TEST_PROJECT_NAME, key, null, false );
        assertEquals( original, read.value() );
        assertEquals( original, read.localValue() );
    }

    @Test
    public void unsettingAValueFromAnIncludedFileReportsNoChange() throws Exception
    {
        String key = uniqueSectionKey();
        File includeFile = new File( git.getRepository().getDirectory(), "included.cfg" );
        Files.writeString( includeFile.toPath(),
                "[" + sectionOf( key ) + "]\n\tvalue = included\n", StandardCharsets.UTF_8 );
        Files.writeString( configFile().toPath(),
                readConfigFile() + "[include]\n\tpath = included.cfg\n", StandardCharsets.UTF_8 );

        GitConfigResponse read = service.gitConfig( TEST_PROJECT_NAME, key, null, false );

        assertEquals( "included", read.value() );

        String before = readConfigFile();
        GitConfigResponse unset = service.gitConfig( TEST_PROJECT_NAME, key, null, true );

        assertFalse( unset.changed(), unset.diagnostics().toString() );
        assertEquals( before, readConfigFile() );
        assertEquals( "included", unset.value() );
        assertTrue( unset.diagnostics().isEmpty(), unset.diagnostics().toString() );
    }

    @Test
    public void anInvalidConfigFileReportsAFailedDiagnostic() throws Exception
    {
        String key = uniqueSectionKey();
        String original = readConfigFile();
        try
        {
            Files.writeString( configFile().toPath(), "[broken\n\tkey\n", StandardCharsets.UTF_8 );

            GitConfigResponse response = service.gitConfig( TEST_PROJECT_NAME, key, null, false );

            assertEquals( key, response.key() );
            assertNull( response.value() );
            assertTrue( response.values().isEmpty() );
            assertNull( response.localValue() );
            assertFalse( response.changed() );
            assertEquals( 1, response.diagnostics().size(), response.diagnostics().toString() );
            assertEquals( DiagnosticCode.INTERNAL_ERROR, response.diagnostics().get( 0 ).code() );
            assertFalse( response.diagnostics().get( 0 ).retryable() );
        }
        finally
        {
            Files.writeString( configFile().toPath(), original, StandardCharsets.UTF_8 );
            StoredConfig config = git.getRepository().getConfig();
            config.clear();
            config.load();
        }
    }

    @Test
    public void anInvalidBaseConfigFileReportsAFailedDiagnostic() throws Exception
    {
        String key = uniqueSectionKey();
        Files.writeString( baseConfigFile.toPath(), "[broken\n\tkey\n", StandardCharsets.UTF_8 );

        GitConfigResponse response = service.gitConfig( TEST_PROJECT_NAME, key, null, false );

        assertEquals( key, response.key() );
        assertNull( response.value() );
        assertTrue( response.values().isEmpty() );
        assertNull( response.localValue() );
        assertFalse( response.changed() );
        assertEquals( 1, response.diagnostics().size(), response.diagnostics().toString() );
        assertEquals( DiagnosticCode.INTERNAL_ERROR, response.diagnostics().get( 0 ).code() );
        assertFalse( response.diagnostics().get( 0 ).retryable() );
    }

    @Test
    public void aMalformedKeyIsRejectedBeforeTheProjectIsResolved()
    {
        String missingProject = "NoSuchGitConfigProject" + newKeyName();

        IllegalArgumentException malformed = assertThrows( IllegalArgumentException.class,
                () -> service.gitConfig( missingProject, "notakey", "value", false ) );

        assertTrue( malformed.getMessage().contains( "Malformed config key" ), malformed.getMessage() );
        IllegalArgumentException both = assertThrows( IllegalArgumentException.class,
                () -> service.gitConfig( missingProject, "core.autocrlf", "value", true ) );
        assertTrue( both.getMessage().contains( "either" ), both.getMessage() );
    }

    private static void assertParameter( Parameter parameter, String name, String type, boolean required )
    {
        ToolParam annotation = parameter.getAnnotation( ToolParam.class );
        assertNotNull( annotation );
        assertEquals( name, annotation.name() );
        assertEquals( type, annotation.type() );
        assertEquals( required, annotation.required() );
    }
}
