package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.eclipse.jdt.launching.JavaRuntime;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.PlatformUI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.osgi.framework.Bundle;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LaunchConfigurationsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LaunchResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestNGLaunchConfigurationResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestNGTestsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse;

/**
 * Creating TestNG launch configurations through {@link TestNGLaunchService}.
 * <p>
 * The default test runtime has no TestNG for Eclipse, which is the case that matters most:
 * AssistAI has to load there and say why it cannot help. Every check that comes before the
 * launch type is looked up - arguments, project, class, method, package, suite, groups, a
 * name clash - is therefore tested without TestNG. The fixture compiles against a stub
 * {@code org.testng.annotations.Test} then, so the group scan still sees resolved TestNG
 * annotations.
 * <p>
 * The tests that need the real launch type assume it is installed. Run them with
 * {@code ./mvnw verify -Ptestng}, which adds TestNG for Eclipse to the test runtime; the
 * fixture then compiles against TestNG's own jar, the saved configurations are compared
 * attribute for attribute with the ones upstream's own {@code LaunchUtil} saves, and one is
 * actually run.
 */
public class TestNGLaunchServicePDETest
{
    private static final String PROJECT = "TestNGLaunchTestProject";
    private static final String TESTNG_TYPE_ID = "org.testng.eclipse.launchconfig";
    private static final String P = "org.testng.eclipse.";
    private static final NullProgressMonitor monitor = new NullProgressMonitor();

    private IProject project;
    private IJavaProject javaProject;
    private TestNGLaunchService service;
    private JavaLaunchService launchService;
    private TestNGRunService runService;
    private final List<String> configsToDelete = new ArrayList<>();

    @BeforeEach
    public void beforeEach() throws Exception
    {
        project = ResourcesPlugin.getWorkspace().getRoot().getProject( PROJECT );
        if ( project.exists() )
        {
            project.delete( true, true, monitor );
        }
        project.create( monitor );
        project.open( monitor );
        // Natures are configured - and the Java builder added - only by setDescription, not
        // by creating a project from a description, so without this nothing ever compiles.
        IProjectDescription description = project.getDescription();
        description.setNatureIds( new String[] { JavaCore.NATURE_ID } );
        project.setDescription( description, monitor );

        IFolder source = project.getFolder( "src" );
        source.create( IResource.NONE, true, monitor );
        IFolder sample = source.getFolder( "sample" );
        sample.create( IResource.NONE, true, monitor );

        List<IClasspathEntry> classpath = new ArrayList<>( List.of(
                JavaCore.newSourceEntry( source.getFullPath() ),
                JavaCore.newContainerEntry( IPath.fromOSString( JavaRuntime.JRE_CONTAINER ) ) ) );
        List<File> testngJars = testngLibraries();
        if ( !testngJars.isEmpty() )
        {
            for ( File jar : testngJars )
            {
                classpath.add( JavaCore.newLibraryEntry( IPath.fromOSString( jar.getAbsolutePath() ), null, null ) );
            }
        }
        else
        {
            IFolder annotations = source.getFolder( "org" );
            annotations.create( IResource.NONE, true, monitor );
            annotations = annotations.getFolder( "testng" );
            annotations.create( IResource.NONE, true, monitor );
            annotations = annotations.getFolder( "annotations" );
            annotations.create( IResource.NONE, true, monitor );
            write( annotations.getFile( "Test.java" ), """
                    package org.testng.annotations;

                    public @interface Test {
                        String[] groups() default {};
                        String[] dependsOnMethods() default {};
                        String[] dependsOnGroups() default {};
                    }
                    """ );
        }
        javaProject = JavaCore.create( project );
        javaProject.setRawClasspath( classpath.toArray( IClasspathEntry[]::new ),
                project.getFullPath().append( "bin" ), monitor );

        write( sample.getFile( "Groups.java" ), """
                package sample;

                public final class Groups {
                    public static final String SMOKE = "smoke";
                }
                """ );
        write( sample.getFile( "CalcTest.java" ), """
                package sample;

                import org.testng.annotations.Test;

                public class CalcTest {
                    @Test(groups = { "fast", Groups.SMOKE })
                    public void add() throws Exception {
                        mark( "add" );
                    }

                    @Test
                    public void sub() throws Exception {
                        mark( "sub" );
                    }

                    // Leaves a file behind per test that ran, where the launch's VM arguments say.
                    private static void mark( String name ) throws Exception {
                        String dir = System.getProperty( "assistai.marker.dir" );
                        if ( dir != null ) {
                            java.nio.file.Files.createFile( java.nio.file.Path.of( dir, name ) );
                        }
                    }
                }
                """ );
        write( sample.getFile( "SlowTest.java" ), """
                package sample;

                @org.testng.annotations.Test(groups = "slow, nightly")
                public class SlowTest {
                    public void run() {
                    }
                }
                """ );
        write( sample.getFile( "AbstractBase.java" ), """
                package sample;

                import org.testng.annotations.Test;

                public abstract class AbstractBase {
                    @Test(groups = "abstract-only")
                    public void inherited() {
                    }
                }
                """ );
        write( sample.getFile( "Outer.java" ), """
                package sample;

                import org.testng.annotations.Test;

                public class Outer {
                    public static class Inner {
                        @Test(groups = "nested")
                        public void deep() {
                        }
                    }
                }
                """ );
        write( sample.getFile( "SubTest.java" ), """
                package sample;

                public class SubTest extends AbstractBase {
                }
                """ );
        writeDependencyFixtures( source.getFolder( "deps" ) );
        write( project.getFile( "testng.xml" ), """
                <!DOCTYPE suite SYSTEM "https://testng.org/testng-1.0.dtd">
                <suite name="fixture">
                  <test name="calc">
                    <classes>
                      <class name="sample.CalcTest"/>
                    </classes>
                  </test>
                </suite>
                """ );
        project.refreshLocal( IResource.DEPTH_INFINITE, monitor );
        project.build( IncrementalProjectBuilder.FULL_BUILD, monitor );

        IEclipseContext context = EclipseContextFactory.create();
        context.set( ILog.class, Activator.getDefault().getLog() );
        context.set( UISynchronize.class, new UISynchronize()
        {
            @Override public void syncExec( Runnable r ) { r.run(); }
            @Override public void asyncExec( Runnable r ) { r.run(); }
            @Override protected boolean isUIThread( Thread t ) { return false; }
            @Override protected void showBusyWhile( Runnable r ) { r.run(); }
            @Override protected boolean dispatchEvents() { return false; }
        } );
        service = ContextInjectionFactory.make( TestNGLaunchService.class, context );
        launchService = ContextInjectionFactory.make( JavaLaunchService.class, context );
        runService = ContextInjectionFactory.make( TestNGRunService.class, context );
    }

    @AfterEach
    public void afterEach() throws Exception
    {
        ILaunchManager lm = launchManager();
        for ( ILaunch launch : lm.getLaunches() )
        {
            if ( !launch.isTerminated() )
            {
                launch.terminate();
            }
        }
        for ( String name : configsToDelete )
        {
            ILaunchConfiguration config = find( name );
            if ( config != null )
            {
                config.delete();
            }
        }
        if ( project != null && project.exists() )
        {
            project.delete( true, true, monitor );
        }
    }

    // --- without TestNG for Eclipse ---

    @Test
    public void withoutTestNGTheToolSaysSoAndSavesNothing() throws Exception
    {
        assumeTrue( testngType() == null, "TestNG for Eclipse is installed here" );
        configsToDelete.add( "CalcTest" );

        TestNGLaunchConfigurationResponse response = service.createLaunchConfiguration( PROJECT, "sample.CalcTest",
                null, null, null, null, null, null, null );

        assertEquals( DiagnosticCode.TESTNG_LAUNCH_TYPE_MISSING, code( response ) );
        assertTrue( response.diagnostics().get( 0 ).message().contains( "testng-eclipse-update-site" ),
                "the diagnostic says where to get TestNG for Eclipse" );
        assertNull( response.configurationName() );
        assertNull( find( "CalcTest" ), "nothing is saved" );
    }

    @Test
    public void aRequestMustNameExactlyOneTarget()
    {
        assertEquals( DiagnosticCode.VALIDATION_ERROR,
                code( service.createLaunchConfiguration( PROJECT, null, null, null, null, null, null, null, null ) ),
                "no target" );
        assertEquals( DiagnosticCode.VALIDATION_ERROR,
                code( service.createLaunchConfiguration( PROJECT, "sample.CalcTest", null, "sample", null, null, null,
                        null, null ) ),
                "two targets" );
        assertEquals( DiagnosticCode.VALIDATION_ERROR,
                code( service.createLaunchConfiguration( PROJECT, null, "add", null, null, null, null, null, null ) ),
                "methodName without className" );
        assertEquals( DiagnosticCode.VALIDATION_ERROR,
                code( service.createLaunchConfiguration( PROJECT, null, null, null, null, " , ", null, null, null ) ),
                "groups that name no group" );
        assertEquals( DiagnosticCode.VALIDATION_ERROR,
                code( service.createLaunchConfiguration( PROJECT, "sample.CalcTest", null, null, null, null, "a/b",
                        null, null ) ),
                "a name the launch manager refuses" );
    }

    @Test
    public void unknownTargetsAreReportedByWhatIsMissing()
    {
        assertEquals( DiagnosticCode.PROJECT_NOT_FOUND,
                code( service.createLaunchConfiguration( "NoSuchProject", "sample.CalcTest", null, null, null, null,
                        null, null, null ) ) );
        assertEquals( DiagnosticCode.TEST_CLASS_NOT_FOUND,
                code( service.createLaunchConfiguration( PROJECT, "sample.Missing", null, null, null, null, null, null,
                        null ) ) );
        assertEquals( DiagnosticCode.RESOURCE_NOT_FOUND,
                code( service.createLaunchConfiguration( PROJECT, "sample.CalcTest", "missing", null, null, null, null,
                        null, null ) ) );
        assertEquals( DiagnosticCode.TEST_PACKAGE_NOT_FOUND,
                code( service.createLaunchConfiguration( PROJECT, null, null, "no.such.pkg", null, null, null, null,
                        null ) ) );
        assertEquals( DiagnosticCode.RESOURCE_NOT_FOUND,
                code( service.createLaunchConfiguration( PROJECT, null, null, null, "missing.xml", null, null, null,
                        null ) ) );
        assertEquals( DiagnosticCode.RESOURCE_NOT_FOUND,
                code( service.createLaunchConfiguration( PROJECT, null, null, null, null, "fast,undeclared", null, null,
                        null ) ),
                "every group must be declared somewhere, or the run would select nothing for it" );
    }

    @Test
    public void anInheritedMethodIsAValidTarget() throws Exception
    {
        configsToDelete.add( "SubTest.inherited" );

        TestNGLaunchConfigurationResponse response = service.createLaunchConfiguration( PROJECT, "sample.SubTest",
                "inherited", null, null, null, null, null, null );

        // Without TestNG the request gets as far as the launch type; with it, it is saved.
        if ( testngType() == null )
        {
            assertEquals( DiagnosticCode.TESTNG_LAUNCH_TYPE_MISSING, code( response ) );
        }
        else
        {
            assertTrue( response.diagnostics().isEmpty(), response.summaryText() );
            assertEquals( "SubTest.inherited", response.configurationName() );
        }
    }

    @Test
    public void aConfigurationOfAnotherTypeIsNeverOverwritten() throws Exception
    {
        ILaunchConfigurationType junit = launchManager().getLaunchConfigurationType( "org.eclipse.jdt.junit.launchconfig" );
        assertNotNull( junit );
        String name = "TestNGClashWithJUnit";
        configsToDelete.add( name );
        ILaunchConfigurationWorkingCopy wc = junit.newInstance( null, name );
        wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, "Elsewhere" );
        wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, "com.example.SomeJUnitTest" );
        ILaunchConfiguration original = wc.doSave();
        Map<String, Object> before = new TreeMap<>( original.getAttributes() );

        TestNGLaunchConfigurationResponse response = service.createLaunchConfiguration( PROJECT, "sample.CalcTest",
                null, null, null, null, name, null, null );

        assertEquals( DiagnosticCode.RESOURCE_ALREADY_EXISTS, code( response ) );
        ILaunchConfiguration after = find( name );
        assertEquals( "org.eclipse.jdt.junit.launchconfig", after.getType().getIdentifier() );
        assertEquals( before, new TreeMap<>( after.getAttributes() ), "the JUnit configuration is untouched" );
    }

    @Test
    public void groupsAreFoundWhereTestNGAnnotationsDeclareThem() throws Exception
    {
        Map<String, Set<String>> groups = service.findGroupDeclaringClasses( javaProject );

        assertEquals( Set.of( "sample.CalcTest" ), groups.get( "fast" ) );
        assertEquals( Set.of( "sample.CalcTest" ), groups.get( "smoke" ), "a constant resolves to its value" );
        assertEquals( Set.of( "sample.SlowTest" ), groups.get( "slow, nightly" ),
                "class-level groups count, and TestNG does not split a value on commas" );
        assertFalse( groups.containsKey( "slow" ) || groups.containsKey( "nightly" ), groups.keySet().toString() );
        assertEquals( Set.of( "sample.Outer$Inner" ), groups.get( "nested" ), "nested classes by binary name" );
        assertEquals( Set.of( "sample.SubTest" ), groups.get( "abstract-only" ),
                "TestNG cannot instantiate an abstract class: its tests run in the concrete subclass" );
    }

    // --- dependency resolution, also without TestNG for Eclipse ---

    @Test
    public void dependsOnMethodsIsFollowedTransitively() throws Exception
    {
        TestNGLaunchService.Closure closure = closureOf( "deps.ChainTest", "c" );

        assertEquals( List.of( "deps.ChainTest.c", "deps.ChainTest.b", "deps.ChainTest.a" ), names( closure ),
                "the method asked for first, then each dependency as reached; unrelated tests stay out" );
        assertTrue( closure.unresolved().isEmpty(), closure.unresolved().toString() );
    }

    @Test
    public void dependsOnGroupsAddsTheGroupsTestsFromOtherClasses() throws Exception
    {
        assertEquals( List.of( "deps.ChainTest.d", "deps.SetupTest.s1" ), names( closureOf( "deps.ChainTest", "d" ) ) );
    }

    @Test
    public void aQualifiedDependencyNamesAMethodOfAnotherClass() throws Exception
    {
        assertEquals( List.of( "deps.ChainTest.e", "deps.OtherTest.x" ), names( closureOf( "deps.ChainTest", "e" ) ),
                "OtherTest declares no group or dependency of its own and is still found" );
    }

    @Test
    public void aDependencyMayBeARegularExpression() throws Exception
    {
        assertEquals( List.of( "deps.RegexDepTest.plain", "deps.RegexDepTest.initOne" ),
                names( closureOf( "deps.RegexDepTest", "plain" ) ), "without a dot: the class's test names" );
        assertEquals( List.of( "deps.RegexDepTest.across", "deps.OtherTest.x" ),
                names( closureOf( "deps.RegexDepTest", "across" ) ), "with a dot: Class.method of any class" );
    }

    @Test
    public void aRegexWhoseDotIsTheRegexsNamesTheWholeClass() throws Exception
    {
        // TestNG matches "init.*" against "deps.ChainTest.initOne" and finds nothing, then
        // retries with all before the last dot replaced by the class: "deps.ChainTest.*".
        assertEquals( Set.of( "deps.ChainTest.a", "deps.ChainTest.b", "deps.ChainTest.c", "deps.ChainTest.d",
                "deps.ChainTest.e", "deps.ChainTest.f", "deps.ChainTest.g", "deps.ChainTest.initOne",
                "deps.ChainTest.initTwo", "deps.ChainTest.unrelated", "deps.SetupTest.s1", "deps.OtherTest.x" ),
                Set.copyOf( names( closureOf( "deps.ChainTest", "f" ) ) ) );
    }

    @Test
    public void aDependencyIsNotTrimmed() throws Exception
    {
        TestNGLaunchService.Closure closure = closureOf( "deps.RegexDepTest", "spaced" );

        assertEquals( List.of( "deps.RegexDepTest.spaced" ), names( closure ),
                "TestNG finds no method ' initOne', and runs nothing" );
        assertEquals( 1, closure.unresolved().size(), closure.unresolved().toString() );
    }

    @Test
    public void classLevelDependenciesApplyToTheClassMethods() throws Exception
    {
        assertEquals( List.of( "deps.ClassLevelTest.y", "deps.SetupTest.s1" ),
                names( closureOf( "deps.ClassLevelTest", "y" ) ) );
    }

    @Test
    public void anInheritedDependencyIsRunInTheConcreteClass() throws Exception
    {
        assertEquals( List.of( "deps.DepSub.child", "deps.DepSub.base" ), names( closureOf( "deps.DepSub", "child" ) ),
                "TestNG cannot instantiate the abstract class that declares them" );
    }

    @Test
    public void classLevelAttributesOfASuperclassApplyToTheSubclassTests() throws Exception
    {
        assertEquals( List.of( "deps.InheritsClassLevelTest.z", "deps.SetupTest.s1" ),
                names( closureOf( "deps.InheritsClassLevelTest", "z" ) ),
                "TestNG joins the class-level @Test of the class run and of every superclass" );
    }

    @Test
    public void aGroupInheritedFromAnAbstractClassIsFoundInItsConcreteSubclasses() throws Exception
    {
        assertEquals( List.of( "deps.NeedsInheritedGroupsTest.n", "deps.SeedTest.seed" ),
                names( closureOf( "deps.NeedsInheritedGroupsTest", "n" ) ), "a method-level group" );
        assertEquals( List.of( "deps.NeedsInheritedGroupsTest.w", "deps.WarmTest.warm" ),
                names( closureOf( "deps.NeedsInheritedGroupsTest", "w" ) ), "a class-level group" );
    }

    @Test
    public void aDependencyIsNotSplitOnCommas() throws Exception
    {
        TestNGLaunchService.Closure closure = closureOf( "deps.NeedsInheritedGroupsTest", "h" );

        assertEquals( List.of( "deps.NeedsInheritedGroupsTest.h" ), names( closure ) );
        assertEquals( List.of( "deps.NeedsInheritedGroupsTest.h dependsOnGroups 'setup, seed'" ), closure.unresolved(),
                "TestNG looks for the one group named 'setup, seed'" );
    }

    @Test
    public void aCycleEnds() throws Exception
    {
        assertEquals( List.of( "deps.CycleTest.p", "deps.CycleTest.q" ), names( closureOf( "deps.CycleTest", "p" ) ) );
    }

    @Test
    public void anUnresolvedDependencyIsReportedNotFatal() throws Exception
    {
        TestNGLaunchService.Closure closure = closureOf( "deps.ChainTest", "g" );

        assertEquals( List.of( "deps.ChainTest.g" ), names( closure ) );
        assertEquals( List.of( "deps.ChainTest.g dependsOnMethods 'missing'",
                "deps.ChainTest.g dependsOnGroups 'nobody'" ), closure.unresolved() );
    }

    // --- with TestNG for Eclipse (./mvnw verify -Ptestng) ---

    @Test
    public void aPackageTargetWarnsOfTheGroupsItsTestsDependOn() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( "package deps" );
        configsToDelete.add( "package sample" );

        TestNGLaunchConfigurationResponse deps = service.createLaunchConfiguration( PROJECT, null, null, "deps", null,
                null, null, null, null );
        TestNGLaunchConfigurationResponse sample = service.createLaunchConfiguration( PROJECT, null, null, "sample",
                null, null, null, null, null );

        assertTrue( deps.diagnostics().isEmpty(), "a warning still saves: " + deps.summaryText() );
        assertNotNull( find( "package deps" ) );
        assertEquals( 1, deps.warnings().size(), deps.warnings().toString() );
        assertTrue( deps.warnings().get( 0 ).contains( "Groups with no test in the package, on which TestNG stops the whole run without running a test: [nobody, setup, seed]" ),
                deps.warnings().get( 0 ) );
        assertFalse( deps.warnings().get( 0 ).contains( "outside" ), "seed, setup and warm have their tests in deps" );
        assertTrue( deps.dependencies().isEmpty(), "a package run adds no dependencies, as in the IDE" );
        assertTrue( sample.warnings().isEmpty(), sample.warnings().toString() );
    }

    @Test
    public void aClassTargetSavesWhatRunAsTestNGSaves() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( "CalcTest" );

        TestNGLaunchConfigurationResponse response = service.createLaunchConfiguration( PROJECT, "sample.CalcTest",
                null, null, null, null, null, null, null );

        assertTrue( response.diagnostics().isEmpty(), response.summaryText() );
        assertTrue( response.created() );
        assertEquals( "CalcTest", response.configurationName() );
        ILaunchConfiguration config = find( "CalcTest" );
        assertEquals( TESTNG_TYPE_ID, config.getType().getIdentifier() );
        assertEquals( PROJECT, config.getAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, "" ) );
        assertEquals( "org.testng.remote.RemoteTestNG",
                config.getAttribute( IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, "" ) );
        assertEquals( 1, config.getAttribute( P + "TYPE", -1 ) );
        assertEquals( List.of( "sample.CalcTest" ), config.getAttribute( P + "CLASS_TEST_LIST", List.of() ) );
        assertEquals( List.of(), config.getAttribute( P + "METHOD_TEST_LIST", List.of( "unset" ) ) );
        assertEquals( List.of(), config.getAttribute( P + "PACKAGE_TEST_LIST", List.of( "unset" ) ) );
        assertEquals( Map.of(), config.getAttribute( P + "ALL_CLASS_METHODS", Map.of( "unset", "" ) ) );

        LaunchConfigurationsResponse listed = launchService.listLaunchConfigurations( "testng" );
        assertTrue( listed.configurations().stream().anyMatch( c -> c.name().equals( "CalcTest" ) ),
                "listLaunchConfigurations(typeFilter='testng') lists it" );
    }

    @Test
    public void aMethodTargetSavesTheMethodAndTheClassMethodsMap() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( "CalcTest.add" );

        TestNGLaunchConfigurationResponse response = service.createLaunchConfiguration( PROJECT, "sample.CalcTest",
                "add", null, null, null, null, null, null );

        assertTrue( response.diagnostics().isEmpty(), response.summaryText() );
        ILaunchConfiguration config = find( "CalcTest.add" );
        assertEquals( 4, config.getAttribute( P + "TYPE", -1 ) );
        assertEquals( List.of( "sample.CalcTest" ), config.getAttribute( P + "CLASS_TEST_LIST", List.of() ) );
        assertEquals( List.of( "add" ), config.getAttribute( P + "METHOD_TEST_LIST", List.of() ) );
        assertEquals( Map.of( "sample.CalcTest", "add" ), config.getAttribute( P + "ALL_CLASS_METHODS", Map.of() ) );
    }

    @Test
    public void aSecondRequestUpdatesTheSameConfigurationAndClearsTheOldTarget() throws Exception
    {
        assumeTestNG();
        String name = "TestNGReused";
        configsToDelete.add( name );

        TestNGLaunchConfigurationResponse first = service.createLaunchConfiguration( PROJECT, null, null, "sample",
                null, null, name, null, null );
        TestNGLaunchConfigurationResponse second = service.createLaunchConfiguration( PROJECT, null, null, null, null,
                "fast", name, "-Dx=1", null );

        assertTrue( first.created() );
        assertFalse( second.created(), "an existing TestNG configuration is updated in place" );
        assertEquals( 1, java.util.Arrays.stream( launchManager().getLaunchConfigurations() )
                .filter( c -> c.getName().equals( name ) ).count(), "no duplicate is created" );
        ILaunchConfiguration config = find( name );
        assertEquals( 2, config.getAttribute( P + "TYPE", -1 ) );
        assertEquals( List.of(), config.getAttribute( P + "PACKAGE_TEST_LIST", List.of( "unset" ) ),
                "the group runner reads packages too, so the old package target must not linger" );
        assertEquals( List.of( "fast" ), config.getAttribute( P + "GROUP_LIST", List.of() ) );
        assertEquals( List.of( "sample.CalcTest" ), config.getAttribute( P + "GROUP_LIST_CLASS", List.of() ) );
        assertEquals( "-Dx=1", config.getAttribute( IJavaLaunchConfigurationConstants.ATTR_VM_ARGUMENTS, "" ) );
    }

    @Test
    public void suiteAndPackageTargetsFollowUpstreamNaming() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( PROJECT + "_testng.xml" );
        configsToDelete.add( "package sample" );

        TestNGLaunchConfigurationResponse suite = service.createLaunchConfiguration( PROJECT, null, null, null,
                "testng.xml", null, null, null, null );
        TestNGLaunchConfigurationResponse pkg = service.createLaunchConfiguration( PROJECT, null, null, "sample",
                null, null, null, null, null );

        assertEquals( PROJECT + "_testng.xml", suite.configurationName() );
        assertEquals( 3, find( suite.configurationName() ).getAttribute( P + "TYPE", -1 ) );
        assertEquals( List.of( project.getFile( "testng.xml" ).getLocation().toOSString() ),
                find( suite.configurationName() ).getAttribute( P + "SUITE_TEST_LIST", List.of() ) );
        assertEquals( "package sample", pkg.configurationName() );
        assertEquals( 5, find( pkg.configurationName() ).getAttribute( P + "TYPE", -1 ) );
    }

    /**
     * The acceptance check: upstream's own launch shortcuts save a configuration, and ours
     * for the same element must carry the same attributes. Upstream's {@code LaunchUtil} is
     * called reflectively - it saves and launches - its configuration is read and removed,
     * then ours is created under the same name. Both {@code .launch} files are kept under
     * {@code <workspace>/testng-parity/} for inspection.
     */
    @Test
    public void configurationsMatchTheOnesUpstreamSaves() throws Exception
    {
        assumeTestNG();
        Class<?> launchUtil = Platform.getBundle( "org.testng.eclipse" ).loadClass( "org.testng.eclipse.util.LaunchUtil" );
        IType calc = javaProject.findType( "sample.CalcTest" );
        IMethod add = calc.getMethod( "add", new String[0] );
        IPackageFragment sample = calc.getPackageFragment();
        IFile suite = project.getFile( "testng.xml" );

        List<String> mismatches = new ArrayList<>();
        compare( mismatches, "CalcTest", () -> launchUtil
                .getMethod( "launchTypeConfiguration", IJavaProject.class, IType.class, String.class )
                .invoke( null, javaProject, calc, ILaunchManager.RUN_MODE ),
                () -> service.createLaunchConfiguration( PROJECT, "sample.CalcTest", null, null, null, null, null,
                        null, null ) );
        compare( mismatches, "CalcTest.add", () -> launchUtil
                .getMethod( "launchMethodConfiguration", IJavaProject.class, IMethod.class, String.class )
                .invoke( null, javaProject, add, ILaunchManager.RUN_MODE ),
                () -> service.createLaunchConfiguration( PROJECT, "sample.CalcTest", "add", null, null, null, null,
                        null, null ) );
        compare( mismatches, "package sample", () -> launchUtil
                .getMethod( "launchPackageConfiguration", IJavaProject.class, IPackageFragment.class, String.class )
                .invoke( null, javaProject, sample, ILaunchManager.RUN_MODE ),
                () -> service.createLaunchConfiguration( PROJECT, null, null, "sample", null, null, null, null, null ) );
        compare( mismatches, PROJECT + "_testng.xml", () -> launchUtil
                .getMethod( "launchSuiteConfiguration", IFile.class, String.class )
                .invoke( null, suite, ILaunchManager.RUN_MODE ),
                () -> service.createLaunchConfiguration( PROJECT, null, null, null, "testng.xml", null, null, null,
                        null ) );

        assertTrue( mismatches.isEmpty(), String.join( "\n", mismatches ) );
    }

    @Test
    public void aSavedConfigurationRunsThroughLaunchConfiguration() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( "CalcTest" );
        Path markers = Files.createTempDirectory( "testng-markers" );
        TestNGLaunchConfigurationResponse created = service.createLaunchConfiguration( PROJECT, "sample.CalcTest",
                null, null, null, null, null, "-Dassistai.marker.dir=" + markers, null );
        assertTrue( created.diagnostics().isEmpty(), created.summaryText() );
        // TestNG for Eclipse runs a test JVM only against its result view, which it opens in
        // the active workbench window's page; RemoteTestNG reports there over a socket and,
        // with nothing listening, exits 0 having run nothing. Under Xvfb with no window
        // manager no window need be active, so make one active or say why this cannot run.
        project.refreshLocal( IResource.DEPTH_INFINITE, monitor );
        assertTrue( project.getFile( "bin/sample/CalcTest.class" ).exists(),
                "the fixture compiled: " + java.util.Arrays.toString( project.findMarkers(
                        org.eclipse.core.resources.IMarker.PROBLEM, true, IResource.DEPTH_INFINITE ) ) );
        assumeTrue( activateWorkbenchWindow(),
                "No active workbench window, so TestNG for Eclipse has no result view to run against" );

        LaunchResponse run = launchService.launchConfiguration( created.configurationName(), "run", 120 );

        assertFalse( run.timedOut(), run.summaryText() );
        assertEquals( Integer.valueOf( 0 ), run.exitCode(), run.summaryText() + "\n" + run.stdout().text()
                + "\n" + run.stderr().text() );
        // RemoteTestNG reports to the IDE over a socket, not to stdout, so the fixture's
        // tests leave a marker each - which also shows vmArgs reached the test JVM.
        assertTrue( Files.exists( markers.resolve( "add" ) ) && Files.exists( markers.resolve( "sub" ) ),
                "both CalcTest methods ran: " + run.stdout().text() );
    }

    @Test
    public void aMethodTargetCarriesItsDependencies() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( "ChainTest.d" );

        TestNGLaunchConfigurationResponse response = service.createLaunchConfiguration( PROJECT, "deps.ChainTest",
                "d", null, null, null, null, null, null );

        assertTrue( response.diagnostics().isEmpty(), response.summaryText() );
        assertEquals( "ChainTest.d", response.configurationName(), "named after the method asked for" );
        assertEquals( List.of( "deps.SetupTest.s1" ), response.dependencies() );
        ILaunchConfiguration config = find( "ChainTest.d" );
        assertEquals( 4, config.getAttribute( P + "TYPE", -1 ) );
        assertEquals( List.of( "deps.ChainTest", "deps.SetupTest" ), config.getAttribute( P + "CLASS_TEST_LIST", List.of() ) );
        assertEquals( List.of( "d", "s1" ), config.getAttribute( P + "METHOD_TEST_LIST", List.of() ) );
        assertEquals( Map.of( "deps.ChainTest", "d", "deps.SetupTest", "s1" ),
                config.getAttribute( P + "ALL_CLASS_METHODS", Map.of() ) );
    }

    @Test
    public void aClassTargetAddsTheClassesItsTestsDependOn() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( "ChainTest" );

        TestNGLaunchConfigurationResponse response = service.createLaunchConfiguration( PROJECT, "deps.ChainTest",
                null, null, null, null, null, null, null );

        assertTrue( response.diagnostics().isEmpty(), response.summaryText() );
        assertEquals( List.of( "deps.SetupTest.s1", "deps.OtherTest.x" ), response.dependencies() );
        assertEquals( List.of( "deps.ChainTest", "deps.SetupTest", "deps.OtherTest" ),
                find( "ChainTest" ).getAttribute( P + "CLASS_TEST_LIST", List.of() ) );
        assertFalse( response.unresolvedDependencies().isEmpty(), "g's dependencies are reported" );
    }

    /**
     * Upstream's {@code launchMethodConfiguration} on a method with dependencies, against
     * ours. Upstream collects the methods in a {@code HashSet}, so its list order - and the
     * method its configuration is named after - is arbitrary: lists and the
     * {@code ';'}-joined method lists are compared as sets, and its configuration is found
     * as the one new TestNG configuration.
     */
    @Test
    public void dependenciesMatchTheOnesUpstreamAdds() throws Exception
    {
        IMethod c = javaProject.findType( "deps.ChainTest" ).getMethod( "c", new String[0] );
        assertSameAsUpstream( "launchMethodConfiguration", new Class<?>[] { IJavaProject.class, IMethod.class,
                String.class }, new Object[] { javaProject, c, ILaunchManager.RUN_MODE }, "deps.ChainTest", "c" );
    }

    @Test
    public void aClassTargetsDependenciesMatchTheOnesUpstreamAdds() throws Exception
    {
        IType type = javaProject.findType( "deps.PlainDepsTest" );
        assertSameAsUpstream( "launchTypeConfiguration", new Class<?>[] { IJavaProject.class, IType.class,
                String.class }, new Object[] { javaProject, type, ILaunchManager.RUN_MODE }, "deps.PlainDepsTest", null );
    }

    @Test
    public void severalClassesAreSavedAsUpstreamSavesThem() throws Exception
    {
        List<IType> types = List.of( javaProject.findType( "deps.OtherTest" ), javaProject.findType( "deps.SetupTest" ) );
        assertSameAsUpstream( "launchTypesConfiguration", new Class<?>[] { IJavaProject.class, List.class,
                String.class }, new Object[] { javaProject, types, ILaunchManager.RUN_MODE },
                "deps.OtherTest, deps.SetupTest", null );
    }

    /**
     * Has upstream's {@code LaunchUtil} save a configuration, then saves ours for the same
     * target under the same name, and compares every attribute.
     */
    private void assertSameAsUpstream( String upstream, Class<?>[] parameterTypes, Object[] arguments,
            String className, String methodName ) throws Exception
    {
        assumeTestNG();
        Class<?> launchUtil = Platform.getBundle( "org.testng.eclipse" ).loadClass( "org.testng.eclipse.util.LaunchUtil" );
        Set<String> before = new TreeSet<>();
        for ( ILaunchConfiguration config : launchManager().getLaunchConfigurations() )
        {
            before.add( config.getName() );
        }

        // Upstream computes dependencies under a progress dialog on the active shell, so it
        // must be called from the UI thread, as the IDE's own action is.
        assumeTrue( PlatformUI.isWorkbenchRunning(), "upstream's dependency search needs a workbench" );
        Throwable[] failure = new Throwable[1];
        PlatformUI.getWorkbench().getDisplay().syncExec( () -> {
            try
            {
                launchUtil.getMethod( upstream, parameterTypes ).invoke( null, arguments );
            }
            catch ( Throwable t )
            {
                failure[0] = t;
            }
        } );
        if ( failure[0] != null )
        {
            throw new AssertionError( "upstream " + upstream + " failed", failure[0] );
        }
        ILaunchConfiguration theirs = null;
        for ( int i = 0; i < 100 && theirs == null; i++ )
        {
            for ( ILaunchConfiguration config : launchManager().getLaunchConfigurations() )
            {
                if ( !before.contains( config.getName() ) && TESTNG_TYPE_ID.equals( config.getType().getIdentifier() ) )
                {
                    theirs = config;
                }
            }
            Thread.sleep( 100 );
        }
        assertNotNull( theirs, "upstream saved no configuration" );
        String name = theirs.getName();
        configsToDelete.add( name );
        Map<String, Object> theirAttributes = normalized( theirs.getAttributes() );
        terminateLaunches();
        theirs.delete();

        // Upstream names a method configuration after whichever method of the run comes first
        // out of a HashSet - the method asked for or any it depends on, differing from run to
        // run - so ours, always named after the method asked for, is saved under its name to
        // compare what is saved.
        TestNGLaunchConfigurationResponse response = service.createLaunchConfiguration(
                new TestNGLaunchService.Request( PROJECT, className, methodName, null, null, null, null, List.of(),
                        methodName == null ? null : name, null, null ) );
        configsToDelete.add( response.configurationName() );

        assertTrue( response.diagnostics().isEmpty(), response.summaryText() );
        assertEquals( name, response.configurationName(), "the default name" );
        assertEquals( theirAttributes, normalized( find( name ).getAttributes() ) );
    }

    @Test
    public void aDependentMethodRunsWithItsDependencies() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( "ChainTest.c" );
        Path markers = Files.createTempDirectory( "testng-markers" );
        TestNGLaunchConfigurationResponse created = service.createLaunchConfiguration( PROJECT, "deps.ChainTest", "c",
                null, null, null, null, "-Dassistai.marker.dir=" + markers, null );
        assertTrue( created.diagnostics().isEmpty(), created.summaryText() );
        assumeTrue( activateWorkbenchWindow(),
                "No active workbench window, so TestNG for Eclipse has no result view to run against" );

        LaunchResponse run = launchService.launchConfiguration( created.configurationName(), "run", 120 );

        assertEquals( Integer.valueOf( 0 ), run.exitCode(), run.summaryText() + "\n" + run.stderr().text() );
        assertTrue( Files.exists( markers.resolve( "a" ) ) && Files.exists( markers.resolve( "b" ) )
                && Files.exists( markers.resolve( "c" ) ), "c ran after a and b" );
        assertFalse( Files.exists( markers.resolve( "unrelated" ) ), "nothing else in the class ran" );
    }

    // --- runTestNGTests ---

    @Test
    public void aRunReportsTheMethodAndTheTestsItDependsOnAndSavesNothing() throws Exception
    {
        assumeTestNG();
        assumeTrue( activateWorkbenchWindow(),
                "No active workbench window, so TestNG for Eclipse has no result view to run against" );
        int configurations = launchManager().getLaunchConfigurations().length;

        TestRunResponse run = runService.run( PROJECT, "deps.ChainTest", "c", null, null, null, null, null, 120 );

        assertEquals( TestRunResponse.RunStatus.COMPLETED, run.status(), run.summaryText() + " " + run.diagnostics() );
        assertEquals( new TestRunResponse.TestSummary( 3, 3, 0, 0, 0 ), run.summary(), "c, b and a" );
        assertEquals( configurations, launchManager().getLaunchConfigurations().length, "a throwaway run saves nothing" );
    }

    @Test
    public void aRunExplainsWhyATestWasSkipped() throws Exception
    {
        assumeTestNG();
        assumeTrue( activateWorkbenchWindow(),
                "No active workbench window, so TestNG for Eclipse has no result view to run against" );

        TestRunResponse run = runService.run( PROJECT, "deps.FailingChainTest", null, null, null, null, null, null,
                120 );

        assertEquals( TestRunResponse.RunStatus.COMPLETED_WITH_FAILURES, run.status(), run.summaryText() );
        assertEquals( new TestRunResponse.TestSummary( 2, 0, 0, 1, 1 ), run.summary() );
        TestRunResponse.TestCaseResult broken = run.failedTests().get( 0 );
        assertEquals( "broken", broken.methodName() );
        assertEquals( "src/deps/FailingChainTest.java", broken.source().filePath() );
        assertNotNull( broken.source().line(), "the line the exception was thrown on" );
        assertEquals( List.of( "deps.FailingChainTest.broken (failed)" ), run.skippedTests().get( 0 ).blockedBy() );
    }

    @Test
    public void aSavedConfigurationRunsByNameAlone() throws Exception
    {
        assumeTestNG();
        assumeTrue( activateWorkbenchWindow(),
                "No active workbench window, so TestNG for Eclipse has no result view to run against" );
        configsToDelete.add( "saved chain" );

        TestRunResponse saved = runService.run( PROJECT, "deps.ChainTest", "b", null, null, null, "saved chain", null,
                120 );
        TestRunResponse again = runService.run( null, null, null, null, null, null, "saved chain", null, 120 );

        assertNotNull( find( "saved chain" ), "configurationName saves the configuration" );
        assertEquals( new TestRunResponse.TestSummary( 2, 2, 0, 0, 0 ), saved.summary(), saved.summaryText() );
        assertEquals( saved.summary(), again.summary(), again.summaryText() );
    }

    @Test
    public void aRunNeedsATargetOrASavedConfiguration()
    {
        TestRunResponse run = runService.run( PROJECT, null, null, null, null, null, null, null, 10 );

        assertEquals( TestRunResponse.RunStatus.FAILED_TO_START, run.status() );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, run.diagnostics().get( 0 ).code() );
    }

    // --- several classes or methods, group filters, rerun of the failures ---

    @Test
    public void severalClassesAreOneClassTarget() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( "OtherTest, ..." );
        TestNGLaunchConfigurationResponse created = service.createLaunchConfiguration( PROJECT,
                "deps.OtherTest, deps.SetupTest", null, null, null, null, null, null, null );

        assertEquals( "CLASS", created.launchType(), created.summaryText() );
        assertEquals( "OtherTest, ...", created.configurationName() );
        assertEquals( List.of( "deps.OtherTest", "deps.SetupTest" ), created.classes() );
    }

    @Test
    public void severalMethodsOfAClassCarryTheirDependencies() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( "ChainTest.a" );
        TestNGLaunchConfigurationResponse created = service.createLaunchConfiguration( PROJECT, "deps.ChainTest",
                "a, c", null, null, null, null, null, null );

        assertEquals( "METHOD", created.launchType(), created.summaryText() );
        assertEquals( "ChainTest.a", created.configurationName() );
        assertEquals( Set.of( "a", "b", "c" ), Set.copyOf( created.methods() ) );
        assertEquals( List.of( "deps.ChainTest.b" ), created.dependencies(), "a and c were asked for" );
    }

    @Test
    public void groupsWithAnotherTargetFilterItAndAreReplacedByTheNextRequest() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( "CalcTest" );
        TestNGLaunchConfigurationResponse filtered = service.createLaunchConfiguration(
                new TestNGLaunchService.Request( PROJECT, "sample.CalcTest", null, null, null, "fast", "slow, nightly",
                        List.of(), null, null, null ) );

        assertEquals( "CLASS", filtered.launchType(), filtered.summaryText() );
        assertEquals( List.of( "fast" ), filtered.groups() );
        assertEquals( List.of( "slow", "nightly" ), filtered.excludedGroups() );
        assertEquals( "-groups \"fast\" -excludegroups \"slow,nightly\"", find( "CalcTest" )
                .getAttribute( IJavaLaunchConfigurationConstants.ATTR_PROGRAM_ARGUMENTS, "" ) );

        service.createLaunchConfiguration( PROJECT, "sample.CalcTest", null, null, null, null, null, null, null );

        assertEquals( "", find( "CalcTest" ).getAttribute( IJavaLaunchConfigurationConstants.ATTR_PROGRAM_ARGUMENTS, "" ),
                "an earlier request's filters do not linger" );
    }

    @Test
    public void groupFiltersLeaveOtherProgramArgumentsAlone()
    {
        assertEquals( "-verbose 2 -parallel methods", TestNGLaunchService.withoutGroupFilters(
                "-groups \"a,b\" -verbose 2 -excludegroups c -parallel methods" ) );
        assertEquals( "", TestNGLaunchService.groupFilterArguments( List.of(), List.of() ) );
        assertEquals( "-excludegroups \"x\"", TestNGLaunchService.groupFilterArguments( List.of(), List.of( "x" ) ) );
    }

    @Test
    public void aRunFilteredToAGroupRunsOnlyItsTests() throws Exception
    {
        assumeTestNG();
        assumeTrue( activateWorkbenchWindow(),
                "No active workbench window, so TestNG for Eclipse has no result view to run against" );

        TestRunResponse run = runService.run( PROJECT, "sample.CalcTest", null, null, null, "fast", null, null, 120 );

        assertEquals( new TestRunResponse.TestSummary( 1, 1, 0, 0, 0 ), run.summary(),
                run.summaryText() + " " + run.diagnostics() );
    }

    @Test
    public void aRerunRunsTheTestsTheLastRunDidNotPass() throws Exception
    {
        assumeTestNG();
        assumeTrue( activateWorkbenchWindow(),
                "No active workbench window, so TestNG for Eclipse has no result view to run against" );
        TestNGLaunchService.Request rerun = new TestNGLaunchService.Request( PROJECT, null, null, null, null, null,
                null, List.of(), null, null, null );

        runService.run( PROJECT, "deps.FailingChainTest", null, null, null, null, null, null, 120 );
        TestRunResponse again = runService.run( rerun, true, false, 120 );
        runService.run( PROJECT, "deps.OtherTest", null, null, null, null, null, null, 120 );
        TestRunResponse nothing = runService.run( rerun, true, false, 120 );

        assertEquals( new TestRunResponse.TestSummary( 2, 0, 0, 1, 1 ), again.summary(), again.summaryText() );
        assertEquals( List.of( "deps.FailingChainTest.broken (failed)" ), again.skippedTests().get( 0 ).blockedBy() );
        assertEquals( TestRunResponse.RunStatus.COMPLETED, nothing.status() );
        assertTrue( nothing.summaryText().startsWith( "Nothing to rerun" ), nothing.summaryText() );
    }

    @Test
    public void aRerunTakesNoTarget()
    {
        TestRunResponse run = runService.run( new TestNGLaunchService.Request( PROJECT, "deps.ChainTest", null, null,
                null, null, null, List.of(), null, null, null ), true, false, 10 );

        assertEquals( DiagnosticCode.VALIDATION_ERROR, run.diagnostics().get( 0 ).code() );
    }

    @Test
    public void aGroupTargetRunsAGroupOfAnAbstractClassInItsSubclass() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( PROJECT + " groups seed" );
        TestNGLaunchConfigurationResponse created = service.createLaunchConfiguration( PROJECT, null, null, null, null,
                "seed", null, null, null );

        assertEquals( List.of( "deps.SeedTest" ), created.groupClasses(), created.summaryText() );
    }

    @Test
    public void aRunWithCoverageSaysWhenThereIsNone() throws Exception
    {
        assumeTestNG();
        assumeTrue( activateWorkbenchWindow(),
                "No active workbench window, so TestNG for Eclipse has no result view to run against" );
        assumeFalse( new CoverageService().isCoverageAvailable(), "EclEmma is installed" );

        TestRunResponse run = runService.run( new TestNGLaunchService.Request( PROJECT, "deps.OtherTest", null, null,
                null, null, null, List.of(), null, null, null ), false, true, 120 );

        assertEquals( TestRunResponse.RunStatus.COMPLETED, run.status(), run.summaryText() );
        assertEquals( DiagnosticCode.COVERAGE_UNAVAILABLE, run.diagnostics().get( 0 ).code() );
    }

    @Test
    public void aRunWithCoverageReportsIt() throws Exception
    {
        assumeTestNG();
        assumeTrue( activateWorkbenchWindow(),
                "No active workbench window, so TestNG for Eclipse has no result view to run against" );
        assumeTrue( new CoverageService().isCoverageAvailable(), "EclEmma is not installed" );

        TestRunResponse run = runService.run( new TestNGLaunchService.Request( PROJECT, "deps.OtherTest", null, null,
                null, null, null, List.of(), null, null, null ), false, true, 120 );

        assertEquals( TestRunResponse.RunStatus.COMPLETED, run.status(), run.summaryText() + " " + run.diagnostics() );
        assertTrue( run.coverage() != null && run.coverage().available(), String.valueOf( run.coverage() ) );
        assertNotNull( run.coverage().execFilePath(), "EclEmma's execution data" );
    }

    // --- without TestNG for Eclipse: TestNG's own runner ---

    @Test
    public void aDirectRunRunsTheMethodWithItsDependencies() throws Exception
    {
        assumeTrue( testngLibraries().size() > 0, "TestNG is not on the fixture project's classpath" );
        runService.direct = true;
        int configurations = launchManager().getLaunchConfigurations().length;

        TestRunResponse run = runService.run( PROJECT, "deps.ChainTest", "c", null, null, null, null, null, 120 );

        assertEquals( new TestRunResponse.TestSummary( 3, 3, 0, 0, 0 ), run.summary(),
                run.summaryText() + " " + run.diagnostics() );
        assertEquals( configurations, launchManager().getLaunchConfigurations().length, "nothing is saved" );
    }

    @Test
    public void aDirectRunReportsFailuresSkipsAndGroups() throws Exception
    {
        assumeTrue( testngLibraries().size() > 0, "TestNG is not on the fixture project's classpath" );
        runService.direct = true;

        TestRunResponse failing = runService.run( PROJECT, "deps.FailingChainTest", null, null, null, null, null,
                null, 120 );
        TestRunResponse group = runService.run( PROJECT, null, null, null, null, "seed", null, null, 120 );
        TestRunResponse pkg = runService.run( PROJECT, null, null, "sample", null, null, null, null, 120 );

        assertEquals( new TestRunResponse.TestSummary( 2, 0, 0, 1, 1 ), failing.summary(), failing.summaryText() );
        assertEquals( List.of( "deps.FailingChainTest.broken (failed)" ), failing.skippedTests().get( 0 ).blockedBy() );
        assertEquals( new TestRunResponse.TestSummary( 1, 1, 0, 0, 0 ), group.summary(),
                "the abstract base class's group runs in SeedTest: " + group.summaryText() );
        assertEquals( TestRunResponse.RunStatus.COMPLETED, pkg.status(), pkg.summaryText() + " " + pkg.diagnostics() );
    }

    @Test
    public void aDirectRunSavesNoConfiguration()
    {
        runService.direct = true;

        TestRunResponse run = runService.run( PROJECT, "deps.ChainTest", "c", null, null, null, "named", null, 10 );

        assertEquals( DiagnosticCode.TESTNG_LAUNCH_TYPE_MISSING, run.diagnostics().get( 0 ).code() );
    }

    @Test
    public void aDirectRunSuiteNamesTheMethodsOfEachClass() throws Exception
    {
        assumeTrue( testngLibraries().size() > 0, "TestNG is not on the fixture project's classpath" );
        TestNGLaunchService.Prepared prepared = service.prepareDirect( new TestNGLaunchService.Request( PROJECT,
                "deps.ChainTest", "c", null, null, null, "slow", List.of(), null, "-Xmx256m", null ) );
        String arguments = prepared.workingCopy().getAttribute( IJavaLaunchConfigurationConstants.ATTR_PROGRAM_ARGUMENTS, "" );

        assertEquals( "org.testng.TestNG",
                prepared.workingCopy().getAttribute( IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, "" ) );
        assertTrue( arguments.contains( "-excludegroups \"slow\"" ), arguments );
        String suite = Files.readString( Path.of( arguments.substring( arguments.lastIndexOf( " \"" ) + 2,
                arguments.length() - 1 ) ) );
        assertTrue( suite.contains( "<class name=\"deps.ChainTest\">" ) && suite.contains( "<include name=\"a\"/>" )
                && suite.contains( "<include name=\"c\"/>" ), suite );
    }

    // --- what TestNG does not run, parameters, reruns from testng-failed.xml, builds ---

    @Test
    public void disabledAndIgnoredTestsAreNotRunAndADependencyOnOneStopsTheRun() throws Exception
    {
        assumeTrue( testngLibraries().size() > 0, "the real TestNG annotations are needed for enabled and @Ignore" );
        writeDisabledFixtures();

        TestNGTestsResponse off = service.findTests( PROJECT, "off", null );
        TestNGTestsResponse ignored = service.findTests( PROJECT, "off.ignored", null );

        assertEquals( List.of( "off.ClassOffTest.inherited", "off.DisabledTest.a", "off.IgnoredTest.q",
                "off.SubOfIgnoredTest.q", "off.SubOfIgnoredTest.r" ), off.disabledTests(), off.summaryText() );
        assertTrue( off.classes().stream().anyMatch( c -> c.className().equals( "off.ClassOffTest" )
                && c.tests().stream().map( TestNGTestsResponse.TestNGTest::methodName ).toList().equals( List.of( "own" ) ) ),
                "a method's own @Test overrides the class-level enabled = false: " + off.classes() );
        assertEquals( List.of( "off.ignored.PackageIgnoredTest.p" ), ignored.disabledTests() );
        assertTrue( off.groups().stream().noneMatch( g -> g.name().equals( "gone" ) ), "a disabled test is in no group" );

        assertEquals( List.of( "off.DisabledTest.b dependsOnMethods 'a', which is disabled" ),
                closureOf( "off.DisabledTest", "b" ).unresolved() );
        assertEquals( List.of( "off.DisabledTest.b" ), names( closureOf( "off.DisabledTest", "b" ) ) );
        assertEquals( List.of(), closureOf( "off.DisabledTest", "tolerant" ).unresolved(),
                "ignoreMissingDependencies runs the test, as TestNG does" );
        assertEquals( List.of( "off.DisabledTest.helperUser dependsOnMethods 'helper', which is not a test" ),
                closureOf( "off.DisabledTest", "helperUser" ).unresolved() );

        TestNGLaunchConfigurationResponse direct = service.prepareDirect( new TestNGLaunchService.Request( PROJECT,
                "off.DisabledTest", "a", null, null, null, null, List.of(), null, null, null ) ).response();
        assertTrue( direct.warnings().size() == 1 && direct.warnings().get( 0 ).contains( "off.DisabledTest.a is disabled" ),
                direct.warnings().toString() );
    }

    @Test
    public void aDirectRunPassesWhatTestNGForEclipsePasses() throws Exception
    {
        assumeTrue( testngLibraries().size() > 0, "TestNG is not on the fixture project's classpath" );
        IFolder off = project.getFolder( "src/off" );
        off.create( IResource.NONE, true, monitor );
        write( off.getFile( "ParamTest.java" ), """
                package off;

                import org.testng.annotations.Parameters;
                import org.testng.annotations.Test;

                public class ParamTest {
                    @Parameters({ "host", "port" })
                    @Test public void connect( String host, String port ) { }
                }
                """ );
        write( project.getFile( "params.xml" ), """
                <!DOCTYPE suite SYSTEM "https://testng.org/testng-1.0.dtd" >
                <suite name="params">
                  <parameter name="host" value="example.org"/>
                  <test name="t"><classes><class name="off.ParamTest"/></classes></test>
                </suite>
                """ );

        TestNGLaunchService.Prepared one = service.prepareDirect( new TestNGLaunchService.Request( PROJECT,
                "off.ParamTest", null, null, null, null, null, List.of(), null, "-Xmx256m", null ) );
        String suite = Files.readString( suiteOf( one ) );
        write( project.getFile( "other.xml" ), """
                <!DOCTYPE suite SYSTEM "https://testng.org/testng-1.0.dtd" >
                <suite name="other"><test name="t"><classes><class name="off.ParamTest"/></classes></test></suite>
                """ );
        String withTwoSuites = Files.readString( suiteOf( service.prepareDirect( new TestNGLaunchService.Request(
                PROJECT, "off.ParamTest", null, null, null, null, null, List.of(), null, null, null ) ) ) );

        assertEquals( "-ea -Xmx256m",
                one.workingCopy().getAttribute( IJavaLaunchConfigurationConstants.ATTR_VM_ARGUMENTS, "" ) );
        assertTrue( suite.contains( "<suite name=\"Default suite\">" )
                && suite.contains( "<test name=\"Default test\" verbose=\"2\">" ), suite );
        assertTrue( suite.contains( "<parameter name=\"host\" value=\"example.org\"/>" ), suite );
        assertTrue( suite.contains( "<parameter name=\"port\" value=\"param-val-not-found\"/>" ),
                "what TestNG for Eclipse passes for a parameter its one suite file lacks: " + suite );
        assertFalse( withTwoSuites.contains( "<parameter" ),
                "with several suite files TestNG for Eclipse would ask which in a dialog, which it cannot open "
                        + "off the UI thread, so it passes none: " + withTwoSuites );
    }

    /**
     * A suite file comes with the project, so a cloned one must not make reading its
     * parameters fetch anything: not the DTD it names, not an external entity in its
     * content, and not an external parameter entity in its DOCTYPE - the one that can read
     * a local file and send it on. Each points at a local socket that counts connections.
     */
    @Test
    public void readingASuiteFilesParametersFetchesNothingItDeclares() throws Exception
    {
        AtomicInteger connections = new AtomicInteger();
        try ( ServerSocket server = new ServerSocket( 0, 50, InetAddress.getLoopbackAddress() ) )
        {
            server.setSoTimeout( 100 );
            Thread acceptor = new Thread( () -> {
                while ( !server.isClosed() )
                {
                    try ( var socket = server.accept() )
                    {
                        connections.incrementAndGet();
                    }
                    catch ( java.net.SocketTimeoutException e )
                    {
                        // keep listening until the server is closed
                    }
                    catch ( java.io.IOException e )
                    {
                        return;
                    }
                }
            } );
            acceptor.start();
            String base = "http://127.0.0.1:" + server.getLocalPort();
            String suite = """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <!DOCTYPE suite SYSTEM "%1$s/testng-1.0.dtd" [
                      <!ENTITY %% remote SYSTEM "%1$s/remote.dtd">
                      %%remote;
                      <!ENTITY body SYSTEM "%1$s/body">
                    ]>
                    <suite name="hostile">
                      <parameter name="host" value="example.org"/>
                      <test name="t">&body;</test>
                    </suite>
                    """.formatted( base );
            Map<String, String> parameters = new TreeMap<>( Map.of( "host", "param-val-not-found" ) );

            TestNGLaunchService.suiteFileParameters(
                    new ByteArrayInputStream( suite.getBytes( StandardCharsets.UTF_8 ) ), parameters );
            Thread.sleep( 300 );
            server.close();
            acceptor.join( 2000 );

            assertEquals( 0, connections.get(), "the suite file's DTD or entities were fetched" );
            assertEquals( "example.org", parameters.get( "host" ), "the parameters are still read" );
        }
    }

    @Test
    public void aRerunRunsOnlyTheFailedInvocationsWithTheLastRunsVmArguments() throws Exception
    {
        assumeTrue( testngLibraries().size() > 0, "TestNG is not on the fixture project's classpath" );
        runService.direct = true;
        IFolder off = project.getFolder( "src/off" );
        off.create( IResource.NONE, true, monitor );
        write( off.getFile( "RowsTest.java" ), """
                package off;

                import org.testng.annotations.DataProvider;
                import org.testng.annotations.Test;

                public class RowsTest {
                    @DataProvider public Object[][] rows() { return new Object[][] { { 1 }, { 2 }, { 3 } }; }

                    @Test(dataProvider = "rows") public void row( int n ) {
                        if ( n == 2 ) {
                            throw new IllegalStateException( "row 2 in mode " + System.getProperty( "assistai.mode" ) );
                        }
                    }
                }
                """ );
        project.build( IncrementalProjectBuilder.INCREMENTAL_BUILD, monitor );

        TestRunResponse first = runService.run( new TestNGLaunchService.Request( PROJECT, "off.RowsTest", null, null,
                null, null, null, List.of(), null, "-Dassistai.mode=x", null ), false, false, 120 );
        TestRunResponse rerun = runService.run( new TestNGLaunchService.Request( PROJECT, null, null, null, null,
                null, null, List.of(), null, null, null ), true, false, 120 );

        assertEquals( new TestRunResponse.TestSummary( 3, 2, 0, 1, 0 ), first.summary(),
                first.summaryText() + " " + first.diagnostics() );
        assertEquals( new TestRunResponse.TestSummary( 1, 0, 0, 1, 0 ), rerun.summary(),
                "testng-failed.xml holds only the failed invocation: " + rerun.summaryText() + " " + rerun.diagnostics() );
        assertTrue( rerun.failedTests().get( 0 ).message().contains( "row 2 in mode x" ),
                "the last run's VM arguments are carried over: " + rerun.failedTests().get( 0 ).message() );
    }

    @Test
    public void aRunBuildsWhatWasJustWritten() throws Exception
    {
        assumeTrue( testngLibraries().size() > 0, "TestNG is not on the fixture project's classpath" );
        runService.direct = true;
        IFolder off = project.getFolder( "src/off" );
        off.create( IResource.NONE, true, monitor );
        write( off.getFile( "FreshTest.java" ), """
                package off;

                public class FreshTest {
                    @org.testng.annotations.Test public void fresh() { }
                }
                """ );

        TestRunResponse run = runService.run( PROJECT, "off.FreshTest", null, null, null, null, null, null, 120 );

        assertEquals( new TestRunResponse.TestSummary( 1, 1, 0, 0, 0 ), run.summary(),
                "no class file existed until the run built it: " + run.summaryText() + " " + run.diagnostics() );
    }

    @Test
    public void aRunOfParameterizedTestsWithSeveralSuiteFilesDoesNotWaitOnADialog() throws Exception
    {
        assumeTestNG();
        assumeTrue( activateWorkbenchWindow(),
                "No active workbench window, so TestNG for Eclipse has no result view to run against" );
        IFolder off = project.getFolder( "src/off" );
        off.create( IResource.NONE, true, monitor );
        write( off.getFile( "ParamTest.java" ), """
                package off;

                import org.testng.annotations.Parameters;
                import org.testng.annotations.Test;

                public class ParamTest {
                    @Parameters("host")
                    @Test public void connect( String host ) { }
                }
                """ );
        for ( String name : List.of( "one.xml", "two.xml" ) )
        {
            write( project.getFile( name ), """
                    <!DOCTYPE suite SYSTEM "https://testng.org/testng-1.0.dtd" >
                    <suite name="s"><test name="t"><classes><class name="off.ParamTest"/></classes></test></suite>
                    """ );
        }

        TestRunResponse run = runService.run( PROJECT, "off.ParamTest", null, null, null, null, null, null, 120 );

        assertEquals( 1, run.summary().total(),
                "launched off the UI thread, as the IDE launches, TestNG for Eclipse asks nothing and passes no "
                        + "parameter, so the test runs and fails for want of one: " + run.summaryText() + " "
                        + run.diagnostics() );
        assertEquals( 1, run.summary().total() - run.summary().passed(), run.summaryText() );
    }

    private void writeDisabledFixtures() throws Exception
    {
        IFolder off = project.getFolder( "src/off" );
        off.create( IResource.NONE, true, monitor );
        write( off.getFile( "DisabledTest.java" ), """
                package off;

                import org.testng.annotations.Test;

                public class DisabledTest {
                    @Test(enabled = false, groups = "gone") public void a() { }
                    @Test(dependsOnMethods = "a") public void b() { }
                    @Test(dependsOnMethods = "zz", dependsOnGroups = "nogroup", ignoreMissingDependencies = true)
                    public void tolerant() { }
                    public void helper() { }
                    @Test(dependsOnMethods = "helper") public void helperUser() { }
                }
                """ );
        write( off.getFile( "ClassOffTest.java" ), """
                package off;

                import org.testng.annotations.Test;

                @Test(enabled = false)
                public class ClassOffTest {
                    public void inherited() { }
                    @Test public void own() { }
                }
                """ );
        write( off.getFile( "IgnoredTest.java" ), """
                package off;

                import org.testng.annotations.Ignore;
                import org.testng.annotations.Test;

                @Ignore
                public class IgnoredTest {
                    @Test public void q() { }
                }
                """ );
        write( off.getFile( "SubOfIgnoredTest.java" ), """
                package off;

                public class SubOfIgnoredTest extends IgnoredTest {
                    @org.testng.annotations.Test public void r() { }
                }
                """ );
        IFolder ignored = off.getFolder( "ignored" );
        ignored.create( IResource.NONE, true, monitor );
        write( ignored.getFile( "package-info.java" ), """
                @org.testng.annotations.Ignore
                package off.ignored;
                """ );
        write( ignored.getFile( "PackageIgnoredTest.java" ), """
                package off.ignored;

                public class PackageIgnoredTest {
                    @org.testng.annotations.Test public void p() { }
                }
                """ );
    }

    /** The suite file a direct run's program arguments end with. */
    private static Path suiteOf( TestNGLaunchService.Prepared prepared ) throws Exception
    {
        String arguments = prepared.workingCopy().getAttribute( IJavaLaunchConfigurationConstants.ATTR_PROGRAM_ARGUMENTS, "" );
        return Path.of( arguments.substring( arguments.lastIndexOf( " \"" ) + 2, arguments.length() - 1 ) );
    }

    // --- deleteTestNGLaunchConfiguration ---

    @Test
    public void aSavedTestNGConfigurationIsDeletedByItsExactName() throws Exception
    {
        assumeTestNG();
        configsToDelete.add( "OtherTest, ..." );
        service.createLaunchConfiguration( PROJECT, "deps.OtherTest, deps.SetupTest", null, null, null, null, null,
                null, null );

        assertTrue( service.deleteLaunchConfiguration( "OtherTest, ..." ).deleted() );
        assertNull( find( "OtherTest, ..." ) );
        assertEquals( DiagnosticCode.LAUNCH_CONFIGURATION_NOT_FOUND,
                service.deleteLaunchConfiguration( "OtherTest, ..." ).diagnostics().get( 0 ).code() );
    }

    @Test
    public void aConfigurationOfAnotherTypeIsNeverDeleted() throws Exception
    {
        configsToDelete.add( "not testng" );
        launchManager().getLaunchConfigurationType( IJavaLaunchConfigurationConstants.ID_JAVA_APPLICATION )
                .newInstance( null, "not testng" ).doSave();

        assertEquals( DiagnosticCode.VALIDATION_ERROR,
                service.deleteLaunchConfiguration( "not testng" ).diagnostics().get( 0 ).code() );
        assertNotNull( find( "not testng" ) );
    }

    // --- findTestNGTests ---

    @Test
    public void discoveryListsTestsInTheClassesTestNGRunsThemIn() throws Exception
    {
        TestNGTestsResponse found = service.findTests( PROJECT, "deps", null );
        Map<String, TestNGTestsResponse.TestNGClass> classes = new HashMap<>();
        found.classes().forEach( c -> classes.put( c.className(), c ) );

        assertFalse( classes.containsKey( "deps.GroupBase" ) || classes.containsKey( "deps.WarmBase" ),
                "TestNG does not run an abstract class: " + classes.keySet() );
        assertEquals( "src/deps/SeedTest.java", classes.get( "deps.SeedTest" ).filePath() );
        assertEquals( List.of( new TestNGTestsResponse.TestNGTest( "seed", List.of( "seed" ), List.of(), List.of() ) ),
                classes.get( "deps.SeedTest" ).tests(), "inherited, though SeedTest.java never names TestNG" );
        assertEquals( List.of( new TestNGTestsResponse.TestNGTest( "warm", List.of( "warm" ), List.of(), List.of() ) ),
                classes.get( "deps.WarmTest" ).tests(), "a public method of a class-level @Test base class" );
        assertEquals( List.of( "deps.SeedTest.seed" ), found.groups().stream().filter( g -> g.name().equals( "seed" ) )
                .findFirst().orElseThrow().tests() );
        assertTrue( classes.get( "deps.WorkspaceTest" ).likelyRequiresPdeHarness() );
        assertFalse( classes.get( "deps.ChainTest" ).likelyRequiresPdeHarness() );
        assertTrue( found.summaryText().contains( "1 class looks like it needs the Eclipse/OSGi runtime" ),
                found.summaryText() );
        assertTrue( classes.get( "deps.ChainTest" ).tests().contains(
                new TestNGTestsResponse.TestNGTest( "c", List.of(), List.of( "b" ), List.of() ) ) );
    }

    @Test
    public void discoveryOfOneClassKeepsCommasInGroups() throws Exception
    {
        TestNGTestsResponse found = service.findTests( PROJECT, null, "sample.SlowTest" );

        assertEquals( 1, found.totalTests(), found.summaryText() );
        assertEquals( List.of( "slow, nightly" ), found.classes().get( 0 ).tests().get( 0 ).groups() );
    }

    @Test
    public void discoveryReportsAnUnknownScope()
    {
        assertEquals( DiagnosticCode.RESOURCE_NOT_FOUND,
                service.findTests( PROJECT, "no.such", null ).diagnostics().get( 0 ).code() );
        assertEquals( DiagnosticCode.TEST_CLASS_NOT_FOUND,
                service.findTests( PROJECT, null, "no.Such" ).diagnostics().get( 0 ).code() );
    }

    // --- helpers ---

    private TestNGLaunchService.Closure closureOf( String className, String method ) throws Exception
    {
        return service.resolveClosure( javaProject, List.of( new TestNGLaunchService.TestRef( className, method ) ) );
    }

    private static List<String> names( TestNGLaunchService.Closure closure )
    {
        return closure.tests().stream().map( TestNGLaunchService.TestRef::toString ).toList();
    }

    /** Lists as sets and {@code ';'}-joined map values as sets, where upstream's order is arbitrary. */
    private static Map<String, Object> normalized( Map<String, Object> attributes )
    {
        Map<String, Object> result = new TreeMap<>();
        attributes.forEach( ( key, value ) -> {
            if ( value instanceof List<?> list )
            {
                result.put( key, new TreeSet<>( list.stream().map( String::valueOf ).toList() ) );
            }
            else if ( value instanceof Map<?, ?> map )
            {
                Map<String, Set<String>> methods = new TreeMap<>();
                map.forEach( ( k, v ) -> methods.put( String.valueOf( k ),
                        new TreeSet<>( List.of( String.valueOf( v ).split( ";" ) ) ) ) );
                result.put( key, methods );
            }
            else
            {
                result.put( key, value );
            }
        } );
        return result;
    }

    /**
     * Tests in their own package, so the package launch upstream runs in the parity check
     * meets no {@code dependsOnGroups} - which would make it stop at a warning dialog.
     */
    private void writeDependencyFixtures( IFolder deps ) throws Exception
    {
        deps.create( IResource.NONE, true, monitor );
        write( deps.getFile( "Marks.java" ), """
                package deps;

                final class Marks {
                    // Leaves a file behind per test that ran, where the launch's VM arguments say.
                    static void mark( String name ) {
                        String dir = System.getProperty( "assistai.marker.dir" );
                        if ( dir != null ) {
                            try {
                                java.nio.file.Files.createFile( java.nio.file.Path.of( dir, name ) );
                            } catch ( java.io.IOException e ) {
                                throw new java.io.UncheckedIOException( e );
                            }
                        }
                    }
                }
                """ );
        write( deps.getFile( "ChainTest.java" ), """
                package deps;

                import org.testng.annotations.Test;

                public class ChainTest {
                    @Test public void a() { Marks.mark( "a" ); }
                    @Test(dependsOnMethods = "a") public void b() { Marks.mark( "b" ); }
                    @Test(dependsOnMethods = { "b" }) public void c() { Marks.mark( "c" ); }
                    @Test(dependsOnGroups = "setup") public void d() { }
                    @Test(dependsOnMethods = "deps.OtherTest.x") public void e() { }
                    @Test(dependsOnMethods = "init.*") public void f() { }
                    @Test public void initOne() { }
                    @Test public void initTwo() { }
                    @Test(dependsOnMethods = "missing", dependsOnGroups = "nobody") public void g() { }
                    @Test public void unrelated() { Marks.mark( "unrelated" ); }
                }
                """ );
        write( deps.getFile( "SetupTest.java" ), """
                package deps;

                import org.testng.annotations.Test;

                public class SetupTest {
                    @Test(groups = "setup") public void s1() { }
                }
                """ );
        write( deps.getFile( "OtherTest.java" ), """
                package deps;

                import org.testng.annotations.Test;

                public class OtherTest {
                    @Test public void x() { }
                }
                """ );
        write( deps.getFile( "ClassLevelTest.java" ), """
                package deps;

                @org.testng.annotations.Test(dependsOnGroups = "setup")
                public class ClassLevelTest {
                    public void y() { }
                }
                """ );
        write( deps.getFile( "DepBase.java" ), """
                package deps;

                import org.testng.annotations.Test;

                public abstract class DepBase {
                    @Test public void base() { }
                    @Test(dependsOnMethods = "base") public void child() { }
                }
                """ );
        write( deps.getFile( "DepSub.java" ), """
                package deps;

                public class DepSub extends DepBase {
                }
                """ );
        write( deps.getFile( "ClassLevelBase.java" ), """
                package deps;

                @org.testng.annotations.Test(dependsOnGroups = "setup")
                public abstract class ClassLevelBase {
                }
                """ );
        write( deps.getFile( "InheritsClassLevelTest.java" ), """
                package deps;

                import org.testng.annotations.Test;

                public class InheritsClassLevelTest extends ClassLevelBase {
                    @Test public void z() { }
                }
                """ );
        write( deps.getFile( "GroupBase.java" ), """
                package deps;

                import org.testng.annotations.Test;

                public abstract class GroupBase {
                    @Test(groups = "seed") public void seed() { }
                }
                """ );
        write( deps.getFile( "SeedTest.java" ), """
                package deps;

                public class SeedTest extends GroupBase {
                }
                """ );
        write( deps.getFile( "WarmBase.java" ), """
                package deps;

                @org.testng.annotations.Test(groups = "warm")
                public abstract class WarmBase {
                    public void warm() { }
                }
                """ );
        write( deps.getFile( "WarmTest.java" ), """
                package deps;

                public class WarmTest extends WarmBase {
                }
                """ );
        write( deps.getFile( "NeedsInheritedGroupsTest.java" ), """
                package deps;

                import org.testng.annotations.Test;

                public class NeedsInheritedGroupsTest {
                    @Test(dependsOnGroups = "seed") public void n() { }
                    @Test(dependsOnGroups = "warm") public void w() { }
                    @Test(dependsOnGroups = "setup, seed") public void h() { }
                }
                """ );
        write( deps.getFile( "PlainDepsTest.java" ), """
                package deps;

                import org.testng.annotations.Test;

                public class PlainDepsTest {
                    @Test(dependsOnMethods = "deps.OtherTest.x") public void p() { }
                    @Test(dependsOnGroups = "setup") public void q() { }
                    @Test(dependsOnMethods = "p") public void r() { }
                }
                """ );
        write( deps.getFile( "RegexDepTest.java" ), """
                package deps;

                import org.testng.annotations.Test;

                public class RegexDepTest {
                    @Test public void initOne() { }
                    @Test(dependsOnMethods = "initO[a-z]+") public void plain() { }
                    @Test(dependsOnMethods = "deps.Oth[a-z]+Test.x") public void across() { }
                    @Test(dependsOnMethods = " initOne") public void spaced() { }
                }
                """ );
        write( deps.getFile( "WorkspaceTest.java" ), """
                package deps;

                import org.testng.annotations.Test;

                // Would read ResourcesPlugin.getWorkspace(), which only a running Eclipse provides.
                public class WorkspaceTest {
                    @Test public void readsTheWorkspace() { }
                }
                """ );
        write( deps.getFile( "FailingChainTest.java" ), """
                package deps;

                import org.testng.annotations.Test;

                public class FailingChainTest {
                    @Test public void broken() {
                        throw new IllegalStateException( "broken" );
                    }
                    @Test(dependsOnMethods = "broken") public void after() { }
                }
                """ );
        write( deps.getFile( "CycleTest.java" ), """
                package deps;

                import org.testng.annotations.Test;

                public class CycleTest {
                    @Test(dependsOnMethods = "q") public void p() { }
                    @Test(dependsOnMethods = "p") public void q() { }
                }
                """ );
    }

    private interface Step
    {
        Object run() throws Exception;
    }

    private void compare( List<String> mismatches, String name, Step upstream, Step ours ) throws Exception
    {
        configsToDelete.add( name );
        Path out = Path.of( ResourcesPlugin.getWorkspace().getRoot().getLocation().toOSString(), "testng-parity" );
        Files.createDirectories( out );

        upstream.run();
        ILaunchConfiguration theirs = waitFor( name );
        Map<String, Object> theirAttributes = new TreeMap<>( theirs.getAttributes() );
        copyLaunchFile( theirs, out.resolve( "upstream-" + name + ".launch" ) );
        terminateLaunches();
        theirs.delete();

        Object response = ours.run();
        ILaunchConfiguration mine = find( name );
        assertNotNull( mine, "AssistAI saved no '" + name + "': " + response );
        Map<String, Object> myAttributes = new TreeMap<>( mine.getAttributes() );
        copyLaunchFile( mine, out.resolve( "assistai-" + name + ".launch" ) );

        Set<String> keys = new TreeSet<>( theirAttributes.keySet() );
        keys.addAll( myAttributes.keySet() );
        for ( String key : keys )
        {
            Object a = theirAttributes.get( key );
            Object b = myAttributes.get( key );
            if ( a == null ? b != null : !a.equals( b ) )
            {
                mismatches.add( "'" + name + "' " + key + ": upstream=" + a + " assistai=" + b );
            }
        }
    }

    /** Upstream saves before it launches, but the save may still be in flight on another thread. */
    private ILaunchConfiguration waitFor( String name ) throws Exception
    {
        for ( int i = 0; i < 100; i++ )
        {
            ILaunchConfiguration config = find( name );
            if ( config != null )
            {
                return config;
            }
            Thread.sleep( 100 );
        }
        throw new AssertionError( "upstream saved no configuration named '" + name + "'" );
    }

    private void terminateLaunches() throws Exception
    {
        for ( int i = 0; i < 300; i++ )
        {
            boolean running = false;
            for ( ILaunch launch : launchManager().getLaunches() )
            {
                if ( !launch.isTerminated() )
                {
                    running = true;
                    if ( i > 100 )
                    {
                        launch.terminate();
                    }
                }
            }
            if ( !running )
            {
                return;
            }
            Thread.sleep( 100 );
        }
    }

    private static boolean activateWorkbenchWindow() throws Exception
    {
        if ( !PlatformUI.isWorkbenchRunning() )
        {
            return false;
        }
        IWorkbench workbench = PlatformUI.getWorkbench();
        Display display = workbench.getDisplay();
        display.syncExec( () -> {
            if ( workbench.getActiveWorkbenchWindow() == null && workbench.getWorkbenchWindowCount() > 0 )
            {
                Shell shell = workbench.getWorkbenchWindows()[0].getShell();
                shell.forceActive();
                shell.setFocus();
            }
        } );
        boolean[] active = new boolean[1];
        for ( int i = 0; i < 50 && !active[0]; i++ )
        {
            Thread.sleep( 100 );
            display.syncExec( () -> active[0] = workbench.getActiveWorkbenchWindow() != null );
        }
        return active[0];
    }

    private static void copyLaunchFile( ILaunchConfiguration config, Path target ) throws Exception
    {
        @SuppressWarnings( "deprecation" )
        IPath location = config.getLocation();
        if ( location != null && location.toFile().isFile() )
        {
            Files.copy( location.toFile().toPath(), target, java.nio.file.StandardCopyOption.REPLACE_EXISTING );
        }
    }

    /**
     * TestNG and what it needs at run time, as a real project's build would put them on its
     * classpath - RemoteTestNG itself fails to start without JCommander. Empty when the
     * runtime has no TestNG, and the fixture then compiles against a stub annotation.
     */
    private static List<File> testngLibraries() throws Exception
    {
        List<File> jars = new ArrayList<>();
        if ( Platform.getBundle( "org.testng" ) == null )
        {
            return jars;
        }
        for ( String id : List.of( "org.testng", "com.beust.jcommander", "slf4j.api" ) )
        {
            Bundle bundle = Platform.getBundle( id );
            if ( bundle != null )
            {
                jars.add( FileLocator.getBundleFile( bundle ) );
            }
        }
        return jars;
    }

    private static ILaunchConfigurationType testngType()
    {
        return launchManager().getLaunchConfigurationType( TESTNG_TYPE_ID );
    }

    private static void assumeTestNG()
    {
        assumeTrue( testngType() != null,
                "TestNG for Eclipse is not installed here; run with ./mvnw verify -Ptestng" );
    }

    private static ILaunchManager launchManager()
    {
        return DebugPlugin.getDefault().getLaunchManager();
    }

    private static ILaunchConfiguration find( String name ) throws Exception
    {
        for ( ILaunchConfiguration config : launchManager().getLaunchConfigurations() )
        {
            if ( config.getName().equals( name ) )
            {
                return config;
            }
        }
        return null;
    }

    private static DiagnosticCode code( TestNGLaunchConfigurationResponse response )
    {
        assertFalse( response.diagnostics().isEmpty(), "expected a diagnostic: " + response.summaryText() );
        return response.diagnostics().get( 0 ).code();
    }

    private void write( IFile file, String content ) throws Exception
    {
        file.create( new ByteArrayInputStream( content.getBytes( StandardCharsets.UTF_8 ) ), true, monitor );
    }
}
