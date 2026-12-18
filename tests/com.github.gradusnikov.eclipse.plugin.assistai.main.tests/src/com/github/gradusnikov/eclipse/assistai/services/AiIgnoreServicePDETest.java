package com.github.gradusnikov.eclipse.assistai.services;

import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;
import com.github.gradusnikov.eclipse.assistai.Activator;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.resources.IProject;
import java.util.UUID;
import java.io.ByteArrayInputStream;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.eclipse.jgit.ignore.FastIgnoreRule;
import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.services.AiIgnoreService.ProjectIgnoreRules;

/**
 * Unit tests for {@link AiIgnoreService} pattern matching logic.
 */
class AiIgnoreServicePDETest
{
    @Test
    void testEmptyRulesNeverExclude()
    {
        ProjectIgnoreRules rules = ProjectIgnoreRules.empty();
        assertFalse(rules.isIgnored("src/Main.java", false));
        assertFalse(rules.isIgnored(".env", false));
        assertFalse(rules.isEmpty() == false);
    }

    @Test
    void testAllDisabledExcludesEverything()
    {
        ProjectIgnoreRules rules = ProjectIgnoreRules.allDisabled();
        assertTrue(rules.isAllAiDisabled());
    }

    @Test
    void testSimpleFilePattern()
    {
        List<FastIgnoreRule> rules = List.of(
                new FastIgnoreRule("*.pem"),
                new FastIgnoreRule("*.key")
        );
        ProjectIgnoreRules ignoreRules = new ProjectIgnoreRules(rules, false);

        assertTrue(ignoreRules.isIgnored("certs/server.pem", false));
        assertTrue(ignoreRules.isIgnored("private.key", false));
        assertFalse(ignoreRules.isIgnored("src/Main.java", false));
    }

    @Test
    void testDirectoryPattern()
    {
        List<FastIgnoreRule> rules = List.of(
                new FastIgnoreRule("secret/")
        );
        ProjectIgnoreRules ignoreRules = new ProjectIgnoreRules(rules, false);

        assertTrue(ignoreRules.isIgnored("secret", true));
        assertFalse(ignoreRules.isIgnored("secret", false));
    }

    @Test
    void testWildcardPattern()
    {
        List<FastIgnoreRule> rules = List.of(
                new FastIgnoreRule(".env*")
        );
        ProjectIgnoreRules ignoreRules = new ProjectIgnoreRules(rules, false);

        assertTrue(ignoreRules.isIgnored(".env", false));
        assertTrue(ignoreRules.isIgnored(".env.local", false));
        assertTrue(ignoreRules.isIgnored(".env.production", false));
        assertFalse(ignoreRules.isIgnored("src/config.env.java", false));
    }

    @Test
    void testNegationPattern()
    {
        List<FastIgnoreRule> rules = List.of(
                new FastIgnoreRule("*.properties"),
                new FastIgnoreRule("!application.properties")
        );
        ProjectIgnoreRules ignoreRules = new ProjectIgnoreRules(rules, false);

        assertTrue(ignoreRules.isIgnored("secrets.properties", false));
        assertFalse(ignoreRules.isIgnored("application.properties", false));
    }

    @Test
    void testDoubleStarPattern()
    {
        List<FastIgnoreRule> rules = List.of(
                new FastIgnoreRule("**/credentials.json")
        );
        ProjectIgnoreRules ignoreRules = new ProjectIgnoreRules(rules, false);

        assertTrue(ignoreRules.isIgnored("credentials.json", false));
        assertTrue(ignoreRules.isIgnored("config/credentials.json", false));
        assertTrue(ignoreRules.isIgnored("a/b/c/credentials.json", false));
        assertFalse(ignoreRules.isIgnored("credentials.yaml", false));
    }

    @Test
    void testPathPattern()
    {
        List<FastIgnoreRule> rules = List.of(
                new FastIgnoreRule("src/main/resources/secret/")
        );
        ProjectIgnoreRules ignoreRules = new ProjectIgnoreRules(rules, false);

        assertTrue(ignoreRules.isIgnored("src/main/resources/secret", true));
        assertFalse(ignoreRules.isIgnored("src/main/resources/public", true));
    }

    @Test
    void testMultipleRulesLastMatchWins()
    {
        List<FastIgnoreRule> rules = List.of(
                new FastIgnoreRule("*"),
                new FastIgnoreRule("!*.java"),
                new FastIgnoreRule("!*.xml")
        );
        ProjectIgnoreRules ignoreRules = new ProjectIgnoreRules(rules, false);

        assertFalse(ignoreRules.isIgnored("Main.java", false));
        assertFalse(ignoreRules.isIgnored("pom.xml", false));
        assertTrue(ignoreRules.isIgnored("secret.txt", false));
        assertTrue(ignoreRules.isIgnored("data.json", false));
    }

    @Test
    void testAiAccessDeniedException()
    {
        AiAccessDeniedException ex = new AiAccessDeniedException("test message");
        assertEquals("test message", ex.getMessage());
        assertInstanceOf(RuntimeException.class, ex);
    }

    // ---- rules of a real project -------------------------------------------

    private static void withProject(String globalPatterns, ProjectTest test) throws Exception
    {
        var monitor = new NullProgressMonitor();
        var store = Activator.getDefault().getPreferenceStore();
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject("AiIgnoreTest_" + UUID.randomUUID());
        // Not through injection: that hands out the one instance every other test uses, and
        // disposing it would stop it from listening.
        var service = new AiIgnoreService();
        service.logger = Activator.getDefault().getLog();
        service.init();
        try
        {
            store.setValue(McpPreferenceConstants.ASSISTAI_GLOBAL_EXCLUDE_PATTERNS, globalPatterns);
            project.create(monitor);
            project.open(monitor);
            test.run(service, project);
        }
        finally
        {
            service.dispose();
            store.setToDefault(McpPreferenceConstants.ASSISTAI_GLOBAL_EXCLUDE_PATTERNS);
            project.delete(true, true, monitor);
        }
    }

    private interface ProjectTest
    {
        void run(AiIgnoreService service, IProject project) throws Exception;
    }

    private static void write(IProject project, String name, String content) throws Exception
    {
        project.getFile(name).create(new ByteArrayInputStream(content.getBytes()), true, new NullProgressMonitor());
    }

    @Test
    void testGlobalPatternsProtectAProjectWithoutAnIgnoreFile() throws Exception
    {
        withProject("**/application.properties\n# a comment\n*.pem", (service, project) -> {
            assertTrue(service.isExcluded(project, "src/main/resources/application.properties"));
            assertTrue(service.isExcluded(project, "server.pem"));
            assertFalse(service.isExcluded(project, "src/Main.java"));
        });
    }

    @Test
    void testAProjectFileAddsToTheGlobalPatternsAndOverridesThem() throws Exception
    {
        withProject("*.pem\n*.key", (service, project) -> {
            assertFalse(service.isExcluded(project, "notes.txt"));

            write(project, ".aiignore", "notes.txt\n!public.pem\n");

            assertTrue(service.isExcluded(project, "notes.txt"));
            assertTrue(service.isExcluded(project, "server.key"));
            assertTrue(service.isExcluded(project, "server.pem"));
            assertFalse(service.isExcluded(project, "public.pem"));
        });
    }

    @Test
    void testChangedGlobalPatternsApplyAtOnce() throws Exception
    {
        withProject("*.pem", (service, project) -> {
            assertFalse(service.isExcluded(project, "notes.txt"));

            Activator.getDefault().getPreferenceStore().setValue(McpPreferenceConstants.ASSISTAI_GLOBAL_EXCLUDE_PATTERNS, "*.txt");

            assertTrue(service.isExcluded(project, "notes.txt"));
            assertFalse(service.isExcluded(project, "server.pem"));
        });
    }
}
