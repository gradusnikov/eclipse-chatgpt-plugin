package com.github.gradusnikov.eclipse.plugin.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.util.tracker.ServiceTracker;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.OpenProjectResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ProjectLifecycleResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ProjectListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.servers.EclipseIntegrationsMcpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.services.ProjectService;
import com.github.gradusnikov.eclipse.assistai.services.AiIgnoreService;

/**
 * {@code closeProject} and {@code deleteProject} against a real workspace.
 * <p>
 * The assertions are on what happened to the directory as well as on the status: the
 * whole difference between DELETED and DELETED_WITH_CONTENTS is whether the caller's
 * files survived, and a test that looked only at the workspace entry would pass while
 * deleting work the caller meant to keep.
 */
public class ProjectLifecyclePDETest {

    private static final String[] TEST_PROJECTS =
            { "LifecycleCloseTest", "LifecycleClosedAgainTest", "LifecycleDeleteKeptTest",
              "LifecycleDeleteRemovedTest", "LifecycleDeleteClosedTest", "LifecycleServerRemovedTest" };

    private ProjectService service;
    private IWorkspaceRoot root;
    private NullProgressMonitor monitor = new NullProgressMonitor();
    private Path tempDir;

    @BeforeEach
    public void beforeEach() throws CoreException, IOException {
        BundleContext bundleContext = FrameworkUtil.getBundle(ProjectLifecyclePDETest.class).getBundleContext();
        ServiceTracker<IWorkspace, IWorkspace> workspaceTracker = new ServiceTracker<>(bundleContext, IWorkspace.class, null);
        workspaceTracker.open();
        IWorkspace workspace = workspaceTracker.getService();
        root = workspace.getRoot();

        IEclipseContext context = EclipseContextFactory.create();
        context.set(ILog.class, Activator.getDefault().getLog());
        context.set(AiIgnoreService.class, ContextInjectionFactory.make(AiIgnoreService.class, context));
        service = ContextInjectionFactory.make(ProjectService.class, context);

        deleteTestProjects();
        tempDir = Files.createTempDirectory("projectLifecycleTest");
    }

    @AfterEach
    public void afterEach() throws CoreException, IOException {
        deleteTestProjects();
        deleteRecursively(tempDir.toFile());
    }

    /**
     * Deletes the content too. Keeping it leaves a .project file behind, and the next
     * test to import a directory of the same name silently inherits its natures.
     */
    private void deleteTestProjects() throws CoreException {
        for (String name : TEST_PROJECTS) {
            IProject project = root.getProject(name);
            if (project.exists()) {
                project.delete(true, true, monitor);
            }
        }
    }

    // ---- closeProject ----------------------------------------------------

    @Test
    public void testCloseProjectClosesAnOpenProjectButKeepsItsFiles() throws IOException {
        OpenProjectResponse imported = importProject("LifecycleCloseTest");
        Path projectDir = Path.of(imported.location());

        ProjectLifecycleResponse result = service.closeProject(imported.projectName());

        assertEquals(ProjectLifecycleResponse.Status.CLOSED, result.status());
        assertEquals(imported.projectName(), result.projectName());
        assertEquals(projectDir.toString(), result.location());
        assertNull(result.deletedContents(), "a close deletes nothing, so there is no answer to report");
        assertTrue(result.diagnostics().isEmpty());
        assertFalse(root.getProject(imported.projectName()).isOpen(), "the project should be closed");
        assertTrue(Files.isDirectory(projectDir), "closing a project must not touch its files");
    }

    @Test
    public void testCloseProjectOnAClosedProjectChangesNothing() throws IOException {
        OpenProjectResponse imported = importProject("LifecycleClosedAgainTest");
        service.closeProject(imported.projectName());

        ProjectLifecycleResponse result = service.closeProject(imported.projectName());

        assertEquals(ProjectLifecycleResponse.Status.ALREADY_CLOSED, result.status(),
                "already closed is an answer to 'do I need to call this?', not a failure");
        assertEquals(imported.projectName(), result.projectName());
        assertTrue(result.diagnostics().isEmpty());
        assertTrue(Files.isDirectory(Path.of(imported.location())));
    }

    // ---- deleteProject ---------------------------------------------------

    @Test
    public void testDeleteProjectKeepsTheDirectoryByDefault() throws IOException {
        OpenProjectResponse imported = importProject("LifecycleDeleteKeptTest");
        Path projectDir = Path.of(imported.location());

        ProjectLifecycleResponse result = service.deleteProject(imported.projectName(), false);

        assertEquals(ProjectLifecycleResponse.Status.DELETED, result.status());
        assertEquals(Boolean.FALSE, result.deletedContents(), "the contents were kept");
        assertEquals(projectDir.toString(), result.location(), "the location is reported before it is removed");
        assertTrue(result.diagnostics().isEmpty());
        assertFalse(root.getProject(imported.projectName()).exists(), "the project should be gone from the workspace");
        assertFalse(names(service.listProjects()).contains(imported.projectName()));
        assertTrue(Files.isDirectory(projectDir), "deleteContents=false must leave every file on disk");
    }

    @Test
    public void testDeleteProjectWithContentsRemovesTheDirectory() throws IOException {
        OpenProjectResponse imported = importProject("LifecycleDeleteRemovedTest");
        Path projectDir = Path.of(imported.location());

        ProjectLifecycleResponse result = service.deleteProject(imported.projectName(), true);

        assertEquals(ProjectLifecycleResponse.Status.DELETED_WITH_CONTENTS, result.status());
        assertEquals(Boolean.TRUE, result.deletedContents());
        assertEquals(projectDir.toString(), result.location());
        assertTrue(result.diagnostics().isEmpty());
        assertFalse(root.getProject(imported.projectName()).exists());
        assertFalse(Files.exists(projectDir), "deleteContents=true must delete the directory too");
    }

    @Test
    public void testDeleteProjectDeletesAClosedProject() throws IOException {
        OpenProjectResponse imported = importProject("LifecycleDeleteClosedTest");
        service.closeProject(imported.projectName());

        ProjectLifecycleResponse result = service.deleteProject(imported.projectName(), true);

        assertEquals(ProjectLifecycleResponse.Status.DELETED_WITH_CONTENTS, result.status(),
                "closing a project is not a precondition for deleting it");
        assertFalse(root.getProject(imported.projectName()).exists());
    }

    @Test
    public void testDeleteProjectThroughTheServerDefaultsToKeepingTheContents() throws Exception {
        OpenProjectResponse kept = importProject("LifecycleDeleteKeptTest");
        Path keptDir = Path.of(kept.location());

        ProjectLifecycleResponse withoutTheArgument = deleteThroughServer(kept.projectName(), null);

        assertEquals(ProjectLifecycleResponse.Status.DELETED, withoutTheArgument.status(),
                "an omitted deleteContents must mean false, not true");
        assertEquals(Boolean.FALSE, withoutTheArgument.deletedContents());
        assertTrue(Files.isDirectory(keptDir), "the default must not delete a caller's files");

        OpenProjectResponse removed = importProject("LifecycleServerRemovedTest");
        Path removedDir = Path.of(removed.location());

        ProjectLifecycleResponse withTheArgument = deleteThroughServer(removed.projectName(), "true");

        assertEquals(ProjectLifecycleResponse.Status.DELETED_WITH_CONTENTS, withTheArgument.status());
        assertFalse(Files.exists(removedDir), "deleteContents=true must delete the directory");
    }

    @Test
    public void testUnknownProjectNameIsAFailureRatherThanAnEmptySuccess() {
        ProjectLifecycleResponse closed = service.closeProject("NoSuchLifecycleProject");
        ProjectLifecycleResponse deleted = service.deleteProject("NoSuchLifecycleProject", false);

        assertEquals(ProjectLifecycleResponse.Status.FAILED, closed.status());
        assertEquals(DiagnosticCode.PROJECT_NOT_FOUND, closed.diagnostics().get(0).code());
        assertNull(closed.projectName(), "nothing was closed, so there is no name to address");

        assertEquals(ProjectLifecycleResponse.Status.FAILED, deleted.status());
        assertEquals(DiagnosticCode.PROJECT_NOT_FOUND, deleted.diagnostics().get(0).code());
        assertNull(deleted.projectName());
    }

    // ---- fixture ---------------------------------------------------------

    /**
     * Imports an empty directory, which is the shape whose location the tool itself
     * assigns - so the test can assert on that directory without restating openProject.
     */
    private OpenProjectResponse importProject(String name) throws IOException {
        Path projectDir = tempDir.resolve(name);
        Files.createDirectories(projectDir);
        OpenProjectResponse imported = service.openProject(projectDir.toAbsolutePath().toString());
        assertEquals(OpenProjectResponse.Status.IMPORTED, imported.status());
        assertNotNull(imported.location());
        return imported;
    }

    /** The project names, which is the field the other tools address a project by. */
    private static List<String> names(ProjectListResponse response) {
        return response.projects().stream()
                .map(ProjectListResponse.WorkspaceProject::projectName)
                .toList();
    }

    /**
     * Calls the tool the MCP layer exposes, with the argument as a client sends it -
     * including omitting it - so the parsing the server does is what is under test here,
     * not the service signature the other tests call directly.
     */
    private ProjectLifecycleResponse deleteThroughServer(String projectName, String deleteContents) throws Exception {
        EclipseIntegrationsMcpServer server = new EclipseIntegrationsMcpServer();
        Field field = EclipseIntegrationsMcpServer.class.getDeclaredField("projectService");
        field.setAccessible(true);
        field.set(server, service);
        return server.deleteProject(projectName, deleteContents);
    }

    private void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        file.delete();
    }
}
