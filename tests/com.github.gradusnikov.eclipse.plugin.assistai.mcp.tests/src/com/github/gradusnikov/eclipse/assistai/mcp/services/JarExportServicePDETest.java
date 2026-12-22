package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.JavaRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.McpJson;
import com.github.gradusnikov.eclipse.assistai.mcp.McpOutputSchemas;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.JarExportResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.SchemaTypes;
import com.github.gradusnikov.eclipse.assistai.mcp.servers.EclipseIntegrationsMcpServer;
import com.github.gradusnikov.eclipse.assistai.services.AiIgnoreService;

/**
 * {@code exportJar} against real Java projects with compiled output.
 * <p>
 * The assertions are on the archive itself: the entry set and bytes a {@link JarFile}
 * reports are the contract a consumer of the JAR sees, and a failure that leaves a
 * file behind or rewrites an existing one would be invisible to a test that only
 * checked the status.
 */
@Timeout( 60 )
public class JarExportServicePDETest
{
    private final IWorkspace workspace = ResourcesPlugin.getWorkspace();
    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private final List<IProject> projects = new ArrayList<>();
    private JarExportService service;
    private AiIgnoreService aiIgnoreService;
    private Path tempDir;

    @BeforeEach
    public void setUp() throws Exception
    {
        tempDir = Files.createTempDirectory( "jarExportTest" );
        final IEclipseContext context = EclipseContextFactory.create();
        context.set( ILog.class, Activator.getDefault().getLog() );
        aiIgnoreService = ContextInjectionFactory.make( AiIgnoreService.class, context );
        context.set( AiIgnoreService.class, aiIgnoreService );
        service = ContextInjectionFactory.make( JarExportService.class, context );
    }

    @AfterEach
    public void cleanup() throws Exception
    {
        try
        {
            for ( final IProject project : projects.reversed() )
            {
                project.delete( true, true, monitor );
            }
        }
        finally
        {
            try
            {
                deleteRecursively( tempDir );
            }
            finally
            {
                if ( aiIgnoreService != null )
                {
                    aiIgnoreService.dispose();
                }
            }
        }
    }

    @Test
    public void exportJarPackagesTheOutputFoldersOfTheNamedProjectsInSortedOrder() throws Exception
    {
        final IProject first = compiledJavaProject( "a", "A" );
        final IProject second = compiledJavaProject( "b", "B" );
        final IFolder metaInf = first.getFolder( "bin/META-INF" );
        metaInf.create( IResource.NONE, true, monitor );
        write( metaInf.getFile( "MANIFEST.MF" ),
                "Manifest-Version: 1.0\r\nBundle-SymbolicName: example\r\n\r\n" );
        final Path jar = tempDir.resolve( "nested/deep/export.jar" );

        final JarExportResponse response = service.exportJar( first.getName() + ", " + second.getName(),
                jar.toString() );

        assertEquals( JarExportResponse.Status.EXPORTED, response.status(), response.toString() );
        assertEquals( jar.toAbsolutePath().normalize().toString(), response.outputPath() );
        assertEquals( Boolean.FALSE, response.overwritten(), "the file did not exist before" );
        assertTrue( response.diagnostics().isEmpty(), response.diagnostics().toString() );
        assertTrue( Files.isRegularFile( jar ), "missing parent directories must be created" );
        assertEquals( Files.size( jar ), response.sizeBytes() );
        try ( JarFile opened = new JarFile( jar.toFile() ) )
        {
            final List<String> names = opened.stream().map( JarEntry::getName ).toList();
            assertEquals( List.of( "META-INF/MANIFEST.MF", "a/A.class", "b/B.class" ), names );
            assertEquals( names.size(), response.entryCount() );
            try ( InputStream entry = opened.getInputStream( opened.getEntry( "a/A.class" ) ) )
            {
                assertArrayEquals(
                        Files.readAllBytes( first.getFile( "bin/a/A.class" ).getLocation().toFile().toPath() ),
                        entry.readAllBytes(), "the packaged class must be the compiled bytes" );
            }
            final Manifest manifest = opened.getManifest();
            assertEquals( "1.0", manifest.getMainAttributes().getValue( Attributes.Name.MANIFEST_VERSION ) );
            assertEquals( 1, manifest.getMainAttributes().size(),
                    "the synthesized manifest is minimal, replacing any project manifest" );
        }
    }

    @Test
    public void exportJarOverwritesAnExistingFileAndReportsIt() throws Exception
    {
        final IProject project = compiledJavaProject( "a", "A" );
        final Path jar = tempDir.resolve( "existing.jar" );
        Files.writeString( jar, "not a jar yet" );

        final JarExportResponse response = service.exportJar( project.getName(), jar.toString() );

        assertEquals( JarExportResponse.Status.EXPORTED, response.status(), response.toString() );
        assertEquals( Boolean.TRUE, response.overwritten() );
        try ( JarFile opened = new JarFile( jar.toFile() ) )
        {
            assertTrue( opened.stream().anyMatch( entry -> "a/A.class".equals( entry.getName() ) ) );
        }
    }

    @Test
    public void exportJarFailsForAnUnknownProjectWithoutWritingOrTouchingAFile() throws Exception
    {
        final Path absent = tempDir.resolve( "unknown.jar" );
        final Path existing = tempDir.resolve( "existing.jar" );
        Files.writeString( existing, "keep me" );

        final JarExportResponse absentResult = service.exportJar( "NoSuchJarExportProject", absent.toString() );
        final JarExportResponse existingResult = service.exportJar( "NoSuchJarExportProject", existing.toString() );

        for ( final JarExportResponse response : List.of( absentResult, existingResult ) )
        {
            assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
            assertEquals( DiagnosticCode.PROJECT_NOT_FOUND, response.diagnostics().get( 0 ).code() );
            assertNull( response.overwritten() );
            assertEquals( 0, response.sizeBytes() );
            assertEquals( 0, response.entryCount() );
        }
        assertFalse( Files.exists( absent ), "a failed export must not write a file" );
        assertEquals( "keep me", Files.readString( existing ), "a failed export must leave an existing file alone" );
    }

    @Test
    public void exportJarFailsForAClosedProjectWithoutWritingAFile() throws Exception
    {
        final IProject project = compiledJavaProject( "a", "A" );
        project.close( monitor );
        final Path jar = tempDir.resolve( "closed.jar" );

        final JarExportResponse response = service.exportJar( project.getName(), jar.toString() );

        assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE, response.diagnostics().get( 0 ).code() );
        assertFalse( Files.exists( jar ) );
    }

    @Test
    public void exportJarFailsForAnEmptyOutputFolderWithoutWritingAFile() throws Exception
    {
        final IProject project = javaProject();
        final Path jar = tempDir.resolve( "empty.jar" );

        final JarExportResponse response = service.exportJar( project.getName(), jar.toString() );

        assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.RESOURCE_NOT_FOUND, response.diagnostics().get( 0 ).code() );
        assertTrue( response.diagnostics().get( 0 ).message().contains( "no packable files" ),
                response.diagnostics().get( 0 ).message() );
        assertFalse( Files.exists( jar ), "a failed export must not write a file" );
    }

    @Test
    public void exportJarFailsForAMissingOutputFolderWithoutWritingAFile() throws Exception
    {
        final IProject project = javaProjectWithoutOutputFolder();
        final Path jar = tempDir.resolve( "missing-output.jar" );

        final JarExportResponse response = service.exportJar( project.getName(), jar.toString() );

        assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.RESOURCE_NOT_FOUND, response.diagnostics().get( 0 ).code() );
        assertFalse( Files.exists( jar ) );
    }

    @Test
    public void exportJarRejectsAManifestOnlyOutputFolder() throws Exception
    {
        final IProject project = javaProject();
        final IFolder metaInf = project.getFolder( "bin/META-INF" );
        metaInf.create( IResource.NONE, true, monitor );
        write( metaInf.getFile( "MANIFEST.MF" ), "Manifest-Version: 1.0\r\n\r\n" );
        final Path jar = tempDir.resolve( "manifest-only.jar" );

        final JarExportResponse response = service.exportJar( project.getName(), jar.toString() );

        assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.RESOURCE_NOT_FOUND, response.diagnostics().get( 0 ).code() );
        assertTrue( response.diagnostics().get( 0 ).message().contains( "no packable files" ),
                response.diagnostics().get( 0 ).message() );
        assertFalse( Files.exists( jar ) );
    }

    @Test
    public void exportJarRejectsANonJavaProjectWithoutWritingAFile() throws Exception
    {
        final IProject project = plainProject();
        final Path jar = tempDir.resolve( "plain.jar" );

        final JarExportResponse response = service.exportJar( project.getName(), jar.toString() );

        assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, response.diagnostics().get( 0 ).code() );
        assertFalse( Files.exists( jar ) );
    }

    @Test
    public void exportJarRejectsBlankAndNonFileArguments() throws Exception
    {
        final IProject project = compiledJavaProject( "a", "A" );
        final Path jar = tempDir.resolve( "valid.jar" );
        final Path directory = Files.createDirectory( tempDir.resolve( "target-directory" ) );

        final List<JarExportResponse> responses = List.of(
                service.exportJar( null, jar.toString() ),
                service.exportJar( "  ,  ", jar.toString() ),
                service.exportJar( project.getName(), null ),
                service.exportJar( project.getName(), "   " ),
                service.exportJar( project.getName(), "relative.jar" ),
                service.exportJar( project.getName(), directory.toString() ) );

        for ( final JarExportResponse response : responses )
        {
            assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
            assertEquals( DiagnosticCode.VALIDATION_ERROR, response.diagnostics().get( 0 ).code() );
            assertNull( response.overwritten() );
        }
        assertFalse( Files.exists( jar ) );
        assertTrue( Files.isDirectory( directory ), "a directory target must be left alone" );
    }

    @Test
    public void exportJarWriteFailureLeavesAnExistingFileIntactAndNoTemporaryFile() throws Exception
    {
        final IProject project = compiledJavaProject( "a", "A" );
        final Path jar = tempDir.resolve( "protected.jar" );
        Files.writeString( jar, "previous contents" );
        final boolean windows = System.getProperty( "os.name", "" ).toLowerCase( Locale.ROOT ).contains( "win" );
        Set<PosixFilePermission> originalPermissions = null;
        if ( windows )
        {
            Files.setAttribute( jar, "dos:readonly", Boolean.TRUE );
        }
        else
        {
            originalPermissions = Files.getPosixFilePermissions( tempDir );
            Files.setPosixFilePermissions( tempDir, EnumSet.of( PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_EXECUTE ) );
        }
        try
        {
            final JarExportResponse response = service.exportJar( project.getName(), jar.toString() );

            assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
            assertEquals( DiagnosticCode.INTERNAL_ERROR, response.diagnostics().get( 0 ).code() );
            assertEquals( "previous contents", Files.readString( jar ),
                    "a failed write must not damage the existing file" );
            try ( Stream<Path> listing = Files.list( tempDir ) )
            {
                assertEquals( List.of( "protected.jar" ),
                        listing.map( entry -> entry.getFileName().toString() ).toList(),
                        "no temporary file may be left behind" );
            }
        }
        finally
        {
            if ( windows )
            {
                Files.setAttribute( jar, "dos:readonly", Boolean.FALSE );
            }
            else
            {
                Files.setPosixFilePermissions( tempDir, originalPermissions );
            }
        }
    }

    @Test
    public void exportJarRejectsAProjectExcludedByNoAi() throws Exception
    {
        final IProject project = compiledJavaProject( "a", "A" );
        write( project.getFile( ".noai" ), "" );
        final Path jar = tempDir.resolve( "noai-project.jar" );

        final JarExportResponse response = service.exportJar( project.getName(), jar.toString() );

        assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE, response.diagnostics().get( 0 ).code() );
        assertFalse( Files.exists( jar ) );
    }

    @Test
    public void exportJarRejectsAnOutputFileExcludedByAiIgnore() throws Exception
    {
        final IProject project = compiledJavaProject( "a", "A" );
        write( project.getFile( ".aiignore" ), "*.class\n" );
        final Path jar = tempDir.resolve( "excluded-output.jar" );

        final JarExportResponse response = service.exportJar( project.getName(), jar.toString() );

        assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE, response.diagnostics().get( 0 ).code() );
        assertFalse( Files.exists( jar ) );
    }

    @Test
    public void exportJarRejectsATargetExcludedByAiIgnore() throws Exception
    {
        final IProject targetProject = plainProject();
        write( targetProject.getFile( ".aiignore" ), "*.jar\n" );
        final Path jar = targetProject.getLocation().toFile().toPath().resolve( "release.jar" );

        final JarExportResponse response = service.exportJar( targetProject.getName(), jar.toString() );

        assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE, response.diagnostics().get( 0 ).code() );
        assertFalse( Files.exists( jar ) );
    }

    @Test
    public void exportJarRejectsATargetInsideAWorkspaceProject() throws Exception
    {
        final IProject project = compiledJavaProject( "a", "A" );
        final Path jar = project.getLocation().toFile().toPath().resolve( "out.jar" );

        final JarExportResponse response = service.exportJar( project.getName(), jar.toString() );

        assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, response.diagnostics().get( 0 ).code() );
        assertFalse( Files.exists( jar ), "an in-workspace target must not be written" );
    }

    @Test
    public void exportJarRejectsADifferentlyCasedTargetInsideAWorkspaceProject() throws Exception
    {
        assumeTrue( System.getProperty( "os.name", "" ).toLowerCase( Locale.ROOT ).contains( "win" ),
                "only Windows maps paths case-insensitively" );
        final IProject project = compiledJavaProject( "a", "A" );
        final Path jar = project.getLocation().toFile().toPath().resolve( "out.jar" );
        final String differentlyCased = jar.toString().toLowerCase( Locale.ROOT );
        assertFalse( differentlyCased.equals( jar.toString() ), "fixture path must change case" );

        final JarExportResponse response = service.exportJar( project.getName(), differentlyCased );

        assertEquals( JarExportResponse.Status.FAILED, response.status(), response.toString() );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, response.diagnostics().get( 0 ).code() );
        assertFalse( Files.exists( jar ), "an in-workspace target must not be written" );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    public void serverAdvertisesTheExportJarToolAndItsResponseShape() throws Exception
    {
        final Tool tool = EclipseIntegrationsMcpServer.class
                .getMethod( "exportJar", String.class, String.class ).getAnnotation( Tool.class );
        assertNotNull( tool );
        assertEquals( "exportJar", tool.name() );
        assertEquals( JarExportResponse.class, tool.outputType() );
        assertFalse( tool.confirm().isBlank(), "replacing an existing file must ask first" );
        final Map<String, Object> schema = McpOutputSchemas.forType( JarExportResponse.class );
        final Map<String, Object> properties = (Map<String, Object>) schema.get( "properties" );
        final JarExportResponse response = JarExportResponse.exported( "C:/out.jar", false, 10, 2 );
        assertEquals( properties.keySet(), McpJson.toMap( response ).keySet() );
        assertTrue( properties.keySet().containsAll( List.of( "status", "outputPath", "overwritten", "sizeBytes",
                "entryCount", "diagnostics" ) ) );
        assertEquals( List.of( "boolean", "null" ),
                SchemaTypes.alternatives( (Map<String, Object>) properties.get( "overwritten" ) ),
                "overwritten is null when nothing was written and a boolean otherwise" );
    }

    // ---- fixture ---------------------------------------------------------

    private IProject plainProject() throws Exception
    {
        final IProject project = workspace.getRoot().getProject( "JarExport_" + UUID.randomUUID() );
        projects.add( project );
        project.create( workspace.newProjectDescription( project.getName() ), monitor );
        project.open( monitor );
        return project;
    }

    /**
     * Creates an open Java project with an empty output folder, the state a failed
     * export looks for before anything is compiled.
     */
    private IProject javaProject() throws Exception
    {
        final IProject project = plainProject();
        // The nature is added to the open project, which is what installs the Java builder.
        final IProjectDescription description = project.getDescription();
        description.setNatureIds( new String[] { JavaCore.NATURE_ID } );
        project.setDescription( description, monitor );
        final IFolder src = project.getFolder( "src" );
        if ( !src.exists() )
        {
            src.create( IResource.NONE, true, monitor );
        }
        final IFolder bin = project.getFolder( "bin" );
        // Adding the nature can trigger a build that creates the default output folder.
        if ( !bin.exists() )
        {
            bin.create( IResource.NONE, true, monitor );
        }
        final IJavaProject javaProject = JavaCore.create( project );
        javaProject.setOption( JavaCore.COMPILER_COMPLIANCE, "21" );
        javaProject.setOption( JavaCore.COMPILER_SOURCE, "21" );
        javaProject.setOption( JavaCore.COMPILER_CODEGEN_TARGET_PLATFORM, "21" );
        javaProject.setRawClasspath( new IClasspathEntry[] {
                JavaCore.newSourceEntry( src.getFullPath() ),
                JavaRuntime.getDefaultJREContainerEntry() }, bin.getFullPath(), monitor );
        return project;
    }

    /**
     * A Java project with no source folders, so nothing builds an output folder and the
     * configured output location does not exist on disk.
     */
    private IProject javaProjectWithoutOutputFolder() throws Exception
    {
        final IProject project = plainProject();
        final IProjectDescription description = project.getDescription();
        description.setNatureIds( new String[] { JavaCore.NATURE_ID } );
        project.setDescription( description, monitor );
        final IJavaProject javaProject = JavaCore.create( project );
        javaProject.setRawClasspath( new IClasspathEntry[] { JavaRuntime.getDefaultJREContainerEntry() },
                project.getFullPath().append( "missing-bin" ), monitor );
        Job.getJobManager().join( ResourcesPlugin.FAMILY_MANUAL_BUILD, monitor );
        Job.getJobManager().join( ResourcesPlugin.FAMILY_AUTO_BUILD, monitor );
        assertFalse( Files.exists( project.getFolder( "missing-bin" ).getLocation().toFile().toPath() ),
                "The fixture must have no output folder on disk" );
        return project;
    }

    /** A Java project with one compiled class, so its output folder holds real bytecode. */
    private IProject compiledJavaProject( final String packageName, final String className ) throws Exception
    {
        final IProject project = javaProject();
        final IFolder packageFolder = project.getFolder( "src/" + packageName.replace( '.', '/' ) );
        packageFolder.create( IResource.NONE, true, monitor );
        final IFile source = packageFolder.getFile( className + ".java" );
        write( source, "package " + packageName + "; public class " + className + " { }" );
        project.build( IncrementalProjectBuilder.FULL_BUILD, monitor );
        Job.getJobManager().join( ResourcesPlugin.FAMILY_MANUAL_BUILD, monitor );
        Job.getJobManager().join( ResourcesPlugin.FAMILY_AUTO_BUILD, monitor );
        final IFile compiled = project.getFile( "bin/" + packageName.replace( '.', '/' ) + "/" + className + ".class" );
        assertTrue( Files.isRegularFile( compiled.getLocation().toFile().toPath() ),
                "The fixture must produce compiled output: " + compiled.getFullPath() );
        return project;
    }

    private void write( final IFile file, final String content ) throws Exception
    {
        file.create( new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) ), true, monitor );
    }

    private static void deleteRecursively( final Path directory ) throws IOException
    {
        if ( directory == null || !Files.exists( directory ) )
        {
            return;
        }
        try ( Stream<Path> walk = Files.walk( directory ) )
        {
            for ( final Path entry : walk.sorted( Comparator.reverseOrder() ).toList() )
            {
                Files.deleteIfExists( entry );
            }
        }
    }
}
