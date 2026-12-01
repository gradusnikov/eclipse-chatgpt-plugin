package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * The outcome of creating, or updating, a TestNG launch configuration.
 * <p>
 * The configuration is only saved, never launched: {@link #configurationName()} is what
 * a caller then hands to {@code launchConfiguration}. The target lists echo what was
 * written into the configuration, so a caller can see what will run without reading the
 * {@code .launch} file back.
 *
 * @param configurationName the exact name to pass to {@code launchConfiguration}; null
 *            when nothing was saved
 * @param created true when a new configuration was written, false when an existing
 *            TestNG configuration of the same name was updated in place
 * @param projectName the project the configuration runs from
 * @param launchType CLASS, METHOD, PACKAGE, SUITE or GROUP; null when nothing was saved
 * @param classes the classes targeted ({@code CLASS_TEST_LIST}), dependency classes
 *            included
 * @param methods the methods targeted ({@code METHOD_TEST_LIST}), dependency methods
 *            included
 * @param packages the packages targeted ({@code PACKAGE_TEST_LIST})
 * @param suites the suite files targeted, as absolute file system paths
 *            ({@code SUITE_TEST_LIST})
 * @param groups for a GROUP target, the groups targeted ({@code GROUP_LIST}); for any other,
 *            the groups it is filtered to ({@code -groups})
 * @param groupClasses for a GROUP target, the test classes found to declare those groups
 *            - the classes TestNG will scan ({@code GROUP_LIST_CLASS}); empty otherwise
 * @param excludedGroups the groups whose tests are left out ({@code -excludegroups})
 * @param dependencies for a METHOD or CLASS target, the {@code Class.method} tests added
 *            beyond the one asked for because it depends on them, transitively, through
 *            {@code dependsOnMethods} or {@code dependsOnGroups} - as the IDE adds them
 * @param unresolvedDependencies {@code dependsOnMethods}/{@code dependsOnGroups} entries
 *            that name no test TestNG runs - none in the project, or only one that is
 *            disabled or not a test. TestNG stops the whole run on such an entry, unless
 *            the test declaring it says {@code ignoreMissingDependencies}, which leaves it
 *            out of this list. The configuration is still saved
 * @param warnings what the IDE warns about before running the target, which still
 *            saves - for a PACKAGE target, the groups its tests depend on, which a package
 *            run does not add
 * @param diagnostics empty on success
 * @param summaryText one-line human summary
 */
public record TestNGLaunchConfigurationResponse(
    String configurationName,
    boolean created,
    String projectName,
    String launchType,
    List<String> classes,
    List<String> methods,
    List<String> packages,
    List<String> suites,
    List<String> groups,
    List<String> groupClasses,
    List<String> excludedGroups,
    List<String> dependencies,
    List<String> unresolvedDependencies,
    List<String> warnings,
    List<Diagnostic> diagnostics,
    String summaryText
)
{
    public static TestNGLaunchConfigurationResponse success( String name, boolean created, String projectName,
            String launchType, List<String> classes, List<String> methods, List<String> packages,
            List<String> suites, List<String> groups, List<String> groupClasses, List<String> excludedGroups,
            List<String> dependencies,
            List<String> unresolvedDependencies, List<String> warnings )
    {
        StringBuilder summary = new StringBuilder( ( created ? "Created" : "Updated" ) + " TestNG launch configuration '"
                + name + "' (" + launchType + ") in project '" + projectName + "'." );
        if ( !dependencies.isEmpty() )
        {
            summary.append( " Added " ).append( dependencies.size() )
                    .append( dependencies.size() == 1 ? " test" : " tests" )
                    .append( " it depends on: " ).append( String.join( ", ", dependencies ) ).append( '.' );
        }
        if ( !unresolvedDependencies.isEmpty() )
        {
            summary.append( " Unresolved dependencies, on which TestNG stops the whole run without running a test: " )
                    .append( String.join( "; ", unresolvedDependencies ) ).append( '.' );
        }
        warnings.forEach( w -> summary.append( " Warning: " ).append( w ) );
        summary.append( " Run it with launchConfiguration(configurationName='" ).append( name ).append( "')." );
        return new TestNGLaunchConfigurationResponse( name, created, projectName, launchType,
                List.copyOf( classes ), List.copyOf( methods ), List.copyOf( packages ),
                List.copyOf( suites ), List.copyOf( groups ), List.copyOf( groupClasses ),
                List.copyOf( excludedGroups ), List.copyOf( dependencies ), List.copyOf( unresolvedDependencies ), List.copyOf( warnings ),
                Diagnostic.none(), summary.toString() );
    }

    public static TestNGLaunchConfigurationResponse failure( String projectName, Diagnostic diagnostic )
    {
        return new TestNGLaunchConfigurationResponse( null, false, projectName, null,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of( diagnostic ), diagnostic.message() );
    }
}
