package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The TestNG tests of a project, as TestNG would run them: each in the concrete class it
 * runs in, with the groups and dependencies its {@code @Test} declares merged with those
 * its class and superclasses declare at class level.
 *
 * @param groups every group the tests listed are in, with its tests - what a
 *            {@code groups} target or {@code dependsOnGroups} entry names
 * @param disabledTests {@code pkg.Class.method} of the tests TestNG does not run, which are
 *            not listed in classes or groups: {@code enabled = false}, or {@code @Ignore} on
 *            the method, its class, a superclass or its package. A test depending on one
 *            makes TestNG stop the whole run
 */
public record TestNGTestsResponse(
    String projectName,
    int totalClasses,
    int totalTests,
    List<TestNGClass> classes,
    List<TestNGGroup> groups,
    List<String> disabledTests,
    List<Diagnostic> diagnostics,
    String summaryText
)
{
    /**
     * A concrete class with TestNG tests.
     *
     * @param filePath relative to the project root; null when the type has no file in the
     *            workspace
     * @param likelyRequiresPdeHarness the source uses workspace, UI or OSGi types, which a
     *            TestNG run - a plain JVM, with or without TestNG for Eclipse - does not
     *            provide. A heuristic over source text
     */
    public record TestNGClass(
        String className,
        String filePath,
        boolean likelyRequiresPdeHarness,
        List<TestNGTest> tests
    )
    {
    }

    /**
     * A test method, with what TestNG reads for it.
     *
     * @param dependsOnMethods as declared: a plain name is a method of the same class, and
     *            every entry is matched as a regular expression
     */
    public record TestNGTest(
        String methodName,
        List<String> groups,
        List<String> dependsOnMethods,
        List<String> dependsOnGroups
    )
    {
    }

    /** @param tests {@code pkg.Class.method}, in the order the classes are listed */
    public record TestNGGroup(
        String name,
        List<String> tests
    )
    {
    }

    public static TestNGTestsResponse of( String projectName, String scope, List<TestNGClass> classes,
            List<String> disabledTests )
    {
        Map<String, Set<String>> byGroup = new LinkedHashMap<>();
        int tests = 0;
        for ( TestNGClass c : classes )
        {
            for ( TestNGTest t : c.tests() )
            {
                tests++;
                for ( String group : t.groups() )
                {
                    byGroup.computeIfAbsent( group, k -> new LinkedHashSet<>() )
                            .add( c.className() + "." + t.methodName() );
                }
            }
        }
        List<TestNGGroup> groups = byGroup.entrySet().stream().sorted( Map.Entry.comparingByKey() )
                .map( e -> new TestNGGroup( e.getKey(), List.copyOf( e.getValue() ) ) ).toList();
        String where = "'" + projectName + "'" + ( scope == null ? "" : " (" + scope + ")" );
        long pde = classes.stream().filter( TestNGClass::likelyRequiresPdeHarness ).count();
        String disabled = disabledTests.isEmpty() ? ""
                : " " + disabledTests.size() + ( disabledTests.size() == 1 ? " disabled test is" : " disabled tests are" )
                        + " left out (see disabledTests).";
        String summary = classes.isEmpty() ? "No TestNG tests found in " + where + "." + disabled
                : tests + ( tests == 1 ? " TestNG test" : " TestNG tests" ) + " in " + classes.size()
                        + ( classes.size() == 1 ? " class" : " classes" ) + " of " + where + ", in "
                        + groups.size() + ( groups.size() == 1 ? " group." : " groups." )
                        + ( pde == 0 ? "" : " " + pde + ( pde == 1 ? " class looks like it needs" : " classes look like they need" )
                                + " the Eclipse/OSGi runtime, which a TestNG run does not start." )
                        + disabled;
        return new TestNGTestsResponse( projectName, classes.size(), tests, List.copyOf( classes ), groups,
                List.copyOf( disabledTests ), List.of(), summary );
    }

    public static TestNGTestsResponse failure( String projectName, Diagnostic diagnostic )
    {
        return new TestNGTestsResponse( projectName, 0, 0, List.of(), List.of(), List.of(), List.of( diagnostic ),
                diagnostic.message() );
    }
}
