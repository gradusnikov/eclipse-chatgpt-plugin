package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;

import com.github.gradusnikov.eclipse.assistai.mcp.results.Diagnostic;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.JarExportResponse;
import com.github.gradusnikov.eclipse.assistai.services.AiIgnoreService;

import jakarta.inject.Inject;

/**
 * Packages the compiled output folders of open Java projects into one JAR.
 * <p>
 * Only the projects' output folders are walked - {@code IJavaProject.getOutputLocation()},
 * normally {@code bin/} - not their sources or resources, so the archive is what a build
 * produced. Entries are collected and validated before anything is written, and the JAR
 * is built in a temporary file beside {@code outputPath} before it replaces the target,
 * so a failed export leaves an existing file at {@code outputPath} untouched. The
 * manifest is always synthesized as {@code Manifest-Version: 1.0}; a project's own
 * {@code META-INF/MANIFEST.MF} under an output folder is not copied.
 * <p>
 * Access follows the other read and write tools: a project, output folder, output file
 * or target excluded by {@code .aiignore}/{@code .noai} is refused, and the target must
 * lie outside the workspace projects so the archive is not written behind the workspace
 * model's back.
 */
@Creatable
public class JarExportService
{
    private static final String MANIFEST_ENTRY = "META-INF/MANIFEST.MF";

    @Inject
    private AiIgnoreService aiIgnoreService;

    public JarExportResponse exportJar( final String projectNames, final String outputPath )
    {
        final String requestedPath = outputPath == null ? null : outputPath.trim();
        if ( requestedPath == null || requestedPath.isEmpty() )
        {
            return JarExportResponse.failed( outputPath, Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "outputPath is required: give the absolute path of the JAR file to write." ) );
        }
        final Path target;
        try
        {
            final Path given = Paths.get( requestedPath );
            if ( !given.isAbsolute() )
            {
                return JarExportResponse.failed( outputPath, Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                        "outputPath must be an absolute file path: " + outputPath ) );
            }
            target = given.normalize();
        }
        catch ( InvalidPathException e )
        {
            return JarExportResponse.failed( outputPath, Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "outputPath is not a valid file path: " + e.getMessage() ) );
        }
        final String reportedPath = target.toString();
        if ( projectNames == null || projectNames.isBlank() )
        {
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "projectNames is required: give one or more open Java project names, comma-separated." ) );
        }
        final Set<String> names = Arrays.stream( projectNames.split( "," ) ).map( String::trim )
                .filter( name -> !name.isEmpty() ).collect( Collectors.toCollection( LinkedHashSet::new ) );
        if ( names.isEmpty() )
        {
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "projectNames names no project: '" + projectNames + "'." ) );
        }
        if ( Files.isDirectory( target ) )
        {
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "outputPath is a directory, not a JAR file: " + reportedPath ) );
        }
        final IResource targetResource = findWorkspaceResource( target );
        if ( targetResource != null )
        {
            if ( aiIgnoreService.isExcluded( targetResource ) )
            {
                return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE,
                        "outputPath '" + reportedPath + "' is excluded from AI processing by .aiignore or .noai." ) );
            }
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "outputPath resolves inside the workspace project '" + targetResource.getProject().getName()
                            + "'. Write the JAR outside the workspace." ) );
        }

        final Map<String, Path> entries = new TreeMap<>();
        for ( final String name : names )
        {
            final JarExportResponse failure = collectProject( name, target, entries );
            if ( failure != null )
            {
                return failure;
            }
        }

        final boolean overwritten = Files.exists( target );
        final Path parent = target.toAbsolutePath().getParent();
        Path temporary = null;
        try
        {
            if ( parent != null )
            {
                Files.createDirectories( parent );
            }
            temporary = Files.createTempFile( parent, "exportJar-", ".tmp" );
            writeJar( temporary, entries );
            final long size = Files.size( temporary );
            moveIntoPlace( temporary, target );
            temporary = null;
            return JarExportResponse.exported( reportedPath, overwritten, size, entries.size() + 1 );
        }
        catch ( IOException e )
        {
            if ( temporary != null )
            {
                try
                {
                    Files.deleteIfExists( temporary );
                }
                catch ( IOException cleanup )
                {
                    e.addSuppressed( cleanup );
                }
            }
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "Could not write JAR to '" + reportedPath + "': " + e.getMessage() ) );
        }
    }

    /**
     * Adds one project's output files to {@code entries}, keyed by their JAR entry name.
     *
     * @return null when the project's output was added, or the failure that stopped it
     */
    private JarExportResponse collectProject( final String projectName, final Path target,
            final Map<String, Path> entries )
    {
        final String reportedPath = target.toString();
        final IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject( projectName );
        if ( !project.exists() )
        {
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.PROJECT_NOT_FOUND,
                    "Project '" + projectName + "' not found. Use listProjects to see the workspace." ) );
        }
        if ( !project.isOpen() )
        {
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE,
                    "Project '" + projectName + "' is closed. Call openProject on its directory first." ) );
        }
        if ( aiIgnoreService.isExcluded( project ) )
        {
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE,
                    "Project '" + projectName + "' is excluded from AI processing by .aiignore or .noai." ) );
        }
        final IJavaProject javaProject = JavaCore.create( project );
        final Path outputDir;
        try
        {
            if ( !project.hasNature( JavaCore.NATURE_ID ) )
            {
                return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                        "Project '" + projectName + "' is not a Java project, so it has no output folder." ) );
            }
            final IPath outputLocation = javaProject.getOutputLocation();
            final IResource outputFolder = outputLocation == null ? null
                    : ResourcesPlugin.getWorkspace().getRoot().getFolder( outputLocation );
            final IPath location = outputFolder == null ? null : outputFolder.getLocation();
            if ( location == null )
            {
                return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_FOUND,
                        "Project '" + projectName + "' has no output folder on disk." ) );
            }
            if ( aiIgnoreService.isExcluded( outputFolder ) )
            {
                return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE,
                        "The output folder of project '" + projectName
                                + "' is excluded from AI processing by .aiignore or .noai." ) );
            }
            outputDir = location.toFile().toPath();
        }
        catch ( CoreException e )
        {
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "Error resolving the output folder of project '" + projectName + "': " + e.getMessage() ) );
        }
        if ( !Files.isDirectory( outputDir ) )
        {
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_FOUND,
                    "Project '" + projectName + "' has no output folder on disk: '" + outputDir + "'." ) );
        }
        final List<Path> files;
        try ( Stream<Path> walk = Files.walk( outputDir ) )
        {
            files = walk.filter( Files::isRegularFile )
                    .filter( file -> !file.toAbsolutePath().normalize().equals( target ) )
                    .sorted().toList();
        }
        catch ( IOException | UncheckedIOException e )
        {
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE,
                    "Output folder '" + outputDir + "' of project '" + projectName
                            + "' could not be read: " + e.getMessage() ) );
        }
        int contributed = 0;
        for ( final Path file : files )
        {
            final String entryName = outputDir.relativize( file ).toString().replace( '\\', '/' );
            if ( MANIFEST_ENTRY.equals( entryName ) )
            {
                continue;
            }
            final IResource resource = findWorkspaceResource( file );
            if ( resource != null && aiIgnoreService.isExcluded( resource ) )
            {
                return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_ACCESSIBLE,
                        "Output file '" + entryName + "' of project '" + projectName
                                + "' is excluded from AI processing by .aiignore or .noai." ) );
            }
            final Path previous = entries.putIfAbsent( entryName, file );
            if ( previous != null )
            {
                return JarExportResponse.failed( reportedPath, Diagnostic.fatal(
                        DiagnosticCode.RESOURCE_ALREADY_EXISTS,
                        "Entry '" + entryName + "' comes from both '" + previous + "' and '" + file
                                + "'. The named projects' output folders must not contain the same path." ) );
            }
            contributed++;
        }
        if ( contributed == 0 )
        {
            return JarExportResponse.failed( reportedPath, Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_FOUND,
                    "Project '" + projectName + "' has no packable files in its output folder '" + outputDir + "'." ) );
        }
        return null;
    }

    /**
     * Finds the workspace resource a path maps to, or null when it lies outside every
     * workspace project. The Windows workspace lookup compares path segments
     * case-sensitively, so a differently-cased path is retried after canonicalizing
     * both sides against the disk.
     */
    private static IResource findWorkspaceResource( final Path path )
    {
        final IResource resource = ResourcesPlugin.getWorkspace().getRoot()
                .getFileForLocation( IPath.fromPath( path ) );
        if ( resource != null || File.separatorChar != '\\' )
        {
            return resource;
        }
        final Path target = canonical( path );
        for ( final IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects() )
        {
            final IPath location = project.getLocation();
            if ( location == null )
            {
                continue;
            }
            final Path projectDirectory = canonical( location.toFile().toPath() );
            if ( target.startsWith( projectDirectory ) && !target.equals( projectDirectory ) )
            {
                return project.getFile( IPath.fromPath( projectDirectory.relativize( target ) ) );
            }
        }
        return null;
    }

    private static Path canonical( final Path path )
    {
        try
        {
            return path.toFile().getCanonicalFile().toPath();
        }
        catch ( IOException e )
        {
            return path.toAbsolutePath().normalize();
        }
    }

    private static void writeJar( final Path jarFile, final Map<String, Path> entries ) throws IOException
    {
        final Manifest manifest = new Manifest();
        manifest.getMainAttributes().put( Attributes.Name.MANIFEST_VERSION, "1.0" );
        try ( JarOutputStream jar = new JarOutputStream( Files.newOutputStream( jarFile ), manifest ) )
        {
            for ( final Map.Entry<String, Path> entry : entries.entrySet() )
            {
                jar.putNextEntry( new JarEntry( entry.getKey() ) );
                Files.copy( entry.getValue(), jar );
                jar.closeEntry();
            }
        }
    }

    private static void moveIntoPlace( final Path temporary, final Path target ) throws IOException
    {
        try
        {
            Files.move( temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
        }
        catch ( AtomicMoveNotSupportedException e )
        {
            Files.move( temporary, target, StandardCopyOption.REPLACE_EXISTING );
        }
    }
}
