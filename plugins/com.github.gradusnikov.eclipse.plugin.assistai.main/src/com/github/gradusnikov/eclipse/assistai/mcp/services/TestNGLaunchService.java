package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Platform;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.core.IAnnotatable;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.IAnnotation;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IRegion;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.ASTRequestor;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.ArrayInitializer;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.IAnnotationBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.MemberValuePair;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.StringLiteral;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;

import com.github.gradusnikov.eclipse.assistai.mcp.results.Diagnostic;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LaunchConfigurationDeletedResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestNGTestsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestNGLaunchConfigurationResponse;

import jakarta.inject.Inject;

/**
 * Creates the TestNG launch configuration Eclipse's "Run As &gt; TestNG Test" saves, without
 * launching it.
 * <p>
 * Deliberately has no dependency on the {@code org.testng.eclipse} bundle: the launch type
 * and its attributes are addressed by their string identifiers, mirroring
 * {@code TestNGLaunchConfigurationConstants} upstream, so AssistAI still loads where TestNG
 * for Eclipse is not installed and reports that case as a diagnostic instead. Upstream's
 * public {@code LaunchUtil} entry points are not used either: each one saves <em>and</em>
 * launches through {@code DebugUITools}.
 * <p>
 * The attributes written for each target are the ones upstream writes for it
 * ({@code LaunchUtil.launchTypeBasedConfiguration}, {@code launchMethodBasedConfiguration},
 * {@code launchPackageConfiguration}, {@code launchSuiteConfiguration}, and for groups -
 * which have no shortcut - {@code ConfigurationHelper.updateLaunchConfiguration}, the
 * dialog's save). Target attributes a target does not use are removed rather than left
 * over, so re-targeting an existing configuration cannot leave it running a stale package
 * or class list alongside the new target; on a new configuration that is exactly what
 * upstream produces, since it never writes them.
 */
@Creatable
public class TestNGLaunchService
{
    static final String TESTNG_LAUNCH_TYPE_ID = "org.testng.eclipse.launchconfig";
    static final String REMOTE_TESTNG_MAIN = "org.testng.remote.RemoteTestNG";

    private static final String P = "org.testng.eclipse.";
    static final String ATTR_TYPE = P + "TYPE";
    static final String ATTR_CLASS_TEST_LIST = P + "CLASS_TEST_LIST";
    static final String ATTR_METHOD_TEST_LIST = P + "METHOD_TEST_LIST";
    static final String ATTR_PACKAGE_TEST_LIST = P + "PACKAGE_TEST_LIST";
    static final String ATTR_SUITE_TEST_LIST = P + "SUITE_TEST_LIST";
    static final String ATTR_GROUP_LIST = P + "GROUP_LIST";
    static final String ATTR_GROUP_CLASS_LIST = P + "GROUP_LIST_CLASS";
    static final String ATTR_ALL_METHODS_LIST = P + "ALL_CLASS_METHODS";
    static final String ATTR_PRE_DEFINED_LISTENERS = P + "PRE_DEFINED_LISTENERS";

    /** Every target attribute; whichever a target does not write is removed. */
    private static final List<String> TARGET_ATTRIBUTES = List.of( ATTR_CLASS_TEST_LIST, ATTR_METHOD_TEST_LIST,
            ATTR_PACKAGE_TEST_LIST, ATTR_SUITE_TEST_LIST, ATTR_GROUP_LIST, ATTR_GROUP_CLASS_LIST,
            ATTR_ALL_METHODS_LIST );

    /** TestNG for Eclipse's preference node and the key of its pre-defined listeners. */
    private static final String TESTNG_PREFERENCE_NODE = "org.testng.eclipse";
    private static final String PREF_PRE_DEFINED_LISTENERS = "preDefinedListeners";

    private static final String TESTNG_TEST_ANNOTATION = "org.testng.annotations.Test";

    private static final String TESTNG_IGNORE_ANNOTATION = "org.testng.annotations.Ignore";

    /**
     * Values of {@code org.testng.eclipse.TYPE}. Upstream writes {@code LaunchType.X.ordinal()},
     * and its enum opens with {@code UNDEFINED}, so the ordinals happen to be these numbers;
     * they are written as literals so nothing here depends on that enum's order.
     */
    enum TestNGLaunchType
    {
        CLASS( 1 ), GROUP( 2 ), SUITE( 3 ), METHOD( 4 ), PACKAGE( 5 );

        final int value;

        TestNGLaunchType( int value )
        {
            this.value = value;
        }
    }

    @Inject
    ILog logger;

    /**
     * Creates, or updates in place, a TestNG launch configuration and saves it.
     * <p>
     * Exactly one target must be given: {@code className} (optionally with
     * {@code methodName}), {@code packageName}, {@code suiteFile} (project-relative), or
     * {@code groups} (comma-separated). Arguments and the target are checked before the
     * TestNG launch type is looked up, so a malformed request is reported as such whether
     * or not TestNG for Eclipse is installed.
     */
    public TestNGLaunchConfigurationResponse createLaunchConfiguration( String projectName, String className,
            String methodName, String packageName, String suiteFile, String groups, String configurationName,
            String vmArgs, String programArgs )
    {
        return createLaunchConfiguration( new Request( projectName, className, methodName, packageName, suiteFile,
                groups, null, List.of(), configurationName, vmArgs, programArgs ) );
    }

    /** {@link #createLaunchConfiguration(String, String, String, String, String, String, String, String, String)}, with every option. */
    public TestNGLaunchConfigurationResponse createLaunchConfiguration( Request request )
    {
        String projectName = request.projectName();
        try
        {
            Prepared prepared = prepare( request, false );
            prepared.workingCopy().doSave();
            return prepared.response();
        }
        catch ( Rejected e )
        {
            return TestNGLaunchConfigurationResponse.failure( projectName, e.diagnostic );
        }
        catch ( CoreException e )
        {
            logger.error( "Error creating TestNG launch configuration", e );
            return TestNGLaunchConfigurationResponse.failure( projectName,
                    Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                            "The TestNG launch configuration could not be saved: " + e.getMessage() ) );
        }
    }

    /**
     * A request resolved and written into a working copy that is not saved yet.
     *
     * @param workingCopy saved by {@link #createLaunchConfiguration}; a throwaway one is
     *            only ever launched
     * @param response what the configuration targets, as {@code createTestNGLaunchConfiguration}
     *            reports it once saved
     */
    record Prepared( ILaunchConfigurationWorkingCopy workingCopy, IJavaProject javaProject,
            TestNGLaunchConfigurationResponse response )
    {
    }

    /**
     * What a caller asks for: exactly one target - one or more classes (a single one
     * optionally with one or more methods), a package, a suite file, groups, or a list of
     * tests - and the options around it.
     *
     * @param className one or more fully qualified classes, comma-separated
     * @param methodName one or more methods of the one class named, comma-separated
     * @param groups comma-separated; the target when nothing else is, a filter on the
     *            target otherwise ({@code -groups})
     * @param excludeGroups comma-separated groups no test of the run may be in
     *            ({@code -excludegroups})
     * @param tests specific tests, possibly of several classes - what a rerun of the
     *            failures names
     * @param environment environment variables for the run, null to leave them as they are -
     *            what a rerun of the failures carries over from the run before, as the IDE's
     *            does
     */
    public record Request( String projectName, String className, String methodName, String packageName,
            String suiteFile, String groups, String excludeGroups, List<TestRef> tests, String configurationName,
            String vmArgs, String programArgs, Map<String, String> environment )
    {
        public Request
        {
            tests = tests == null ? List.of() : List.copyOf( tests );
        }

        public Request( String projectName, String className, String methodName, String packageName, String suiteFile,
                String groups, String excludeGroups, List<TestRef> tests, String configurationName, String vmArgs,
                String programArgs )
        {
            this( projectName, className, methodName, packageName, suiteFile, groups, excludeGroups, tests,
                    configurationName, vmArgs, programArgs, null );
        }
    }

    /**
     * Resolves a request and writes it into a working copy, without saving it.
     *
     * @param throwaway true for a configuration that is launched once and never saved: it
     *            is a new working copy even when a configuration of that name exists, so
     *            nothing the user saved is touched
     */
    Prepared prepare( Request request, boolean throwaway ) throws Rejected, CoreException
    {
        IJavaProject javaProject = resolveJavaProject( request.projectName() );
        Target target = resolveTarget( javaProject, request );
        List<String> includeFilter = target.type() == TestNGLaunchType.GROUP ? List.of()
                : names( request.groups() );
        List<String> excludeFilter = names( request.excludeGroups() );
        String configurationName = request.configurationName();
        String vmArgs = request.vmArgs();
        String programArgs = request.programArgs();

        String name = notBlank( configurationName ) ? configurationName.trim() : target.defaultName();
        ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
        validateName( launchManager, name );

        ILaunchConfigurationType type = launchManager.getLaunchConfigurationType( TESTNG_LAUNCH_TYPE_ID );
        ILaunchConfiguration existing = throwaway ? null : findByName( launchManager, name );
        if ( existing != null )
        {
            rejectUnlessTestNG( existing, name, type );
        }
        requireTestNG( type );

        boolean created = existing == null;
        ILaunchConfigurationWorkingCopy wc = created ? type.newInstance( null, name ) : existing.getWorkingCopy();
        String project = javaProject.getElementName();
        write( wc, project, target, vmArgs, programArgs, groupFilterArguments( includeFilter, excludeFilter ) );
        if ( request.environment() != null )
        {
            wc.setAttribute( ILaunchManager.ATTR_ENVIRONMENT_VARIABLES, request.environment() );
        }
        List<String> groups = target.type() == TestNGLaunchType.GROUP ? target.groups() : includeFilter;
        return new Prepared( wc, javaProject, TestNGLaunchConfigurationResponse.success( name, created, project,
                target.type().name(), target.classes(), target.methods(), target.packages(), target.suites(),
                groups, target.groupClasses(), excludeFilter, target.dependencies(), target.unresolvedDependencies(),
                target.warnings() ) );
    }

    /**
     * Deletes a saved TestNG launch configuration, named exactly. A configuration of any other
     * type is refused: only what this tool family saves is cleaned up through it.
     */
    public LaunchConfigurationDeletedResponse deleteLaunchConfiguration( String configurationName )
    {
        if ( !notBlank( configurationName ) )
        {
            return LaunchConfigurationDeletedResponse.failure( configurationName, Diagnostic.fatal(
                    DiagnosticCode.VALIDATION_ERROR, "Give the exact name of the TestNG configuration to delete." ) );
        }
        String name = configurationName.trim();
        try
        {
            ILaunchConfiguration configuration = findByName( DebugPlugin.getDefault().getLaunchManager(), name );
            if ( configuration == null )
            {
                return LaunchConfigurationDeletedResponse.failure( name, Diagnostic.fatal(
                        DiagnosticCode.LAUNCH_CONFIGURATION_NOT_FOUND, "No launch configuration named '" + name
                                + "'. Use listLaunchConfigurations(typeFilter='testng') to see the TestNG ones." ) );
            }
            ILaunchConfigurationType type = configuration.getType();
            if ( !TESTNG_LAUNCH_TYPE_ID.equals( type.getIdentifier() ) )
            {
                return LaunchConfigurationDeletedResponse.failure( name, Diagnostic.fatal(
                        DiagnosticCode.VALIDATION_ERROR, "'" + name + "' is a " + type.getName()
                                + " configuration, not a TestNG one, and is left alone." ) );
            }
            configuration.delete();
            return LaunchConfigurationDeletedResponse.success( name );
        }
        catch ( CoreException e )
        {
            logger.error( "Error deleting TestNG launch configuration", e );
            return LaunchConfigurationDeletedResponse.failure( name, Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "The TestNG launch configuration could not be deleted: " + e.getMessage() ) );
        }
    }

    /** What TestNG's {@code FailedReporter} writes to the output directory after a run with failures. */
    static final String FAILED_SUITE_FILE = "testng-failed.xml";

    /** TestNG's own command-line runner, which a direct run launches. */
    static final String TESTNG_MAIN = "org.testng.TestNG";

    /** Whether TestNG for Eclipse, and with it its launch configuration type, is installed. */
    static boolean testNGForEclipseInstalled()
    {
        return DebugPlugin.getDefault().getLaunchManager().getLaunchConfigurationType( TESTNG_LAUNCH_TYPE_ID ) != null;
    }

    /**
     * A request resolved as {@link #prepare} resolves it, but written for TestNG's own runner
     * instead of TestNG for Eclipse's: an unsaved Java application configuration that runs
     * {@code org.testng.TestNG} on the project's classpath with a suite file describing the
     * target, and writes its reports where TestNG for Eclipse would. For a project that has
     * TestNG on its classpath when the plug-in is not installed.
     */
    Prepared prepareDirect( Request request ) throws Rejected, CoreException
    {
        if ( notBlank( request.configurationName() ) )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.TESTNG_LAUNCH_TYPE_MISSING,
                    "TestNG for Eclipse is not installed, so no TestNG configuration can be saved or run by name. "
                            + "Leave out configurationName to run the tests directly with " + TESTNG_MAIN + "." ) );
        }
        IJavaProject javaProject = resolveJavaProject( request.projectName() );
        Target target = resolveTarget( javaProject, request );
        String project = javaProject.getElementName();
        if ( javaProject.findType( TESTNG_MAIN ) == null )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.TESTNG_LAUNCH_TYPE_MISSING,
                    "TestNG for Eclipse is not installed, and TestNG itself (" + TESTNG_MAIN
                            + ") is not on the classpath of project '" + project + "' to run the tests with. Add "
                            + "the TestNG dependency to the project, or install TestNG for Eclipse from the Eclipse "
                            + "Marketplace or https://testng.org/testng-eclipse-update-site." ) );
        }
        List<String> includeFilter = target.type() == TestNGLaunchType.GROUP ? List.of() : names( request.groups() );
        List<String> excludeFilter = names( request.excludeGroups() );

        String suite;
        if ( target.type() == TestNGLaunchType.SUITE )
        {
            suite = target.suites().get( 0 );
        }
        else
        {
            try
            {
                Path file = Files.createTempFile( "assistai-testng-", ".xml" );
                file.toFile().deleteOnExit();
                Files.writeString( file, suiteXml( project, target, suiteParameters( javaProject, target ) ) );
                suite = file.toString();
            }
            catch ( IOException e )
            {
                throw new Rejected( Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                        "The TestNG suite file for the run could not be written: " + e.getMessage() ) );
            }
        }
        ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
        ILaunchConfigurationWorkingCopy wc = launchManager
                .getLaunchConfigurationType( IJavaLaunchConfigurationConstants.ID_JAVA_APPLICATION )
                .newInstance( null, launchManager.generateLaunchConfigurationName( target.defaultName() ) );
        wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, project );
        wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, TESTNG_MAIN );
        // TestNG for Eclipse always passes -ea ahead of the configuration's own VM arguments.
        String vmArgs = request.vmArgs() == null ? "" : request.vmArgs().trim();
        wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_VM_ARGUMENTS,
                vmArgs.equals( "-ea" ) || vmArgs.startsWith( "-ea " ) ? vmArgs : ( "-ea " + vmArgs ).trim() );
        if ( request.environment() != null )
        {
            wc.setAttribute( ILaunchManager.ATTR_ENVIRONMENT_VARIABLES, request.environment() );
        }
        String arguments = String.join( " ", "-d", quoted( outputDirectory( javaProject ).toString() ),
                groupFilterArguments( includeFilter, excludeFilter ),
                request.programArgs() == null ? "" : request.programArgs(), quoted( suite ) );
        wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_PROGRAM_ARGUMENTS,
                arguments.trim().replaceAll( "\\s{2,}", " " ) );
        List<String> groups = target.type() == TestNGLaunchType.GROUP ? target.groups() : includeFilter;
        return new Prepared( wc, javaProject, TestNGLaunchConfigurationResponse.success( target.defaultName(), true,
                project, target.type().name(), target.classes(), target.methods(), target.packages(), target.suites(),
                groups, target.groupClasses(), excludeFilter, target.dependencies(), target.unresolvedDependencies(),
                target.warnings() ) );
    }

    /**
     * The suite TestNG for Eclipse generates for the target ({@code SuiteGenerator}): a
     * {@code ClassMethodsSuite} "Default suite"/"Default test" of whole classes, or of each
     * class's listed methods; a {@code PackageSuite} "&lt;project&gt; by packages"; or a
     * {@code GroupListSuite} "&lt;project&gt; by groups"/"GRP-&lt;groups&gt;" of the group
     * classes with the groups included - at log level 2, and with the parameters its
     * {@code ParameterSolver} found.
     */
    static String suiteXml( String project, Target target, Map<String, String> parameters )
    {
        String suiteName = switch ( target.type() )
        {
            case GROUP -> project + " by groups";
            case PACKAGE -> project + " by packages";
            default -> "Default suite";
        };
        String testName = switch ( target.type() )
        {
            case GROUP -> "GRP-" + String.join( ",", target.groups() );
            case PACKAGE -> target.packages().size() == 1 ? target.packages().get( 0 ) : project + " by packages";
            default -> "Default test";
        };
        StringBuilder xml = new StringBuilder( "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" );
        xml.append( "<!DOCTYPE suite SYSTEM \"https://testng.org/testng-1.0.dtd\">\n" );
        xml.append( "<suite name=\"" ).append( xmlEscape( suiteName ) ).append( "\">\n" );
        parameters.forEach( ( name, value ) -> xml.append( "  <parameter name=\"" ).append( xmlEscape( name ) )
                .append( "\" value=\"" ).append( xmlEscape( value ) ).append( "\"/>\n" ) );
        xml.append( "  <test name=\"" ).append( xmlEscape( testName ) ).append( "\" verbose=\"2\">\n" );
        switch ( target.type() )
        {
            case PACKAGE ->
            {
                xml.append( "    <packages>\n" );
                target.packages().forEach( p -> xml.append( "      <package name=\"" ).append( xmlEscape( p ) ).append( "\"/>\n" ) );
                xml.append( "    </packages>\n" );
            }
            case GROUP ->
            {
                xml.append( "    <groups>\n      <run>\n" );
                target.groups().forEach( g -> xml.append( "        <include name=\"" ).append( xmlEscape( g ) ).append( "\"/>\n" ) );
                xml.append( "      </run>\n    </groups>\n    <classes>\n" );
                target.groupClasses().forEach( c -> xml.append( "      <class name=\"" ).append( xmlEscape( c ) ).append( "\"/>\n" ) );
                xml.append( "    </classes>\n" );
            }
            case METHOD ->
            {
                xml.append( "    <classes>\n" );
                target.classMethods().forEach( ( c, methods ) -> {
                    xml.append( "      <class name=\"" ).append( xmlEscape( c ) ).append( "\">\n        <methods>\n" );
                    for ( String m : methods.split( ";" ) )
                    {
                        xml.append( "          <include name=\"" ).append( xmlEscape( m ) ).append( "\"/>\n" );
                    }
                    xml.append( "        </methods>\n      </class>\n" );
                } );
                xml.append( "    </classes>\n" );
            }
            default ->
            {
                xml.append( "    <classes>\n" );
                target.classes().forEach( c -> xml.append( "      <class name=\"" ).append( xmlEscape( c ) ).append( "\"/>\n" ) );
                xml.append( "    </classes>\n" );
            }
        }
        return xml.append( "  </test>\n</suite>\n" ).toString();
    }

    /** The {@code param-val-not-found} upstream's {@code TestNGMethodParameterVisitor} gives a parameter it has no value for. */
    static final String PARAMETER_NOT_FOUND = "param-val-not-found";

    /**
     * The doctype upstream's {@code ParameterSolver.searchSuites} looks for, case-insensitively,
     * to tell a project's suite files - note the space before {@code >}, which the files TestNG
     * itself writes lack.
     */
    private static final Pattern SUITE_DOCTYPE = Pattern.compile(
            "<!DOCTYPE suite SYSTEM \"(http|https)://testng.org/testng-1.0.dtd\" >", Pattern.CASE_INSENSITIVE );

    /**
     * The suite parameters TestNG for Eclipse's {@code ParameterSolver} writes for the target:
     * the names in the {@code @Parameters} (and {@code @Test}/{@code @Configuration}
     * {@code parameters}) of its methods - every method of a class, group class or package,
     * and only the listed methods that take arguments for a method target. Their values come
     * from the project's one suite file: with none, no parameter is written; with several,
     * upstream asks which to use in a dialog, which it cannot open off the UI thread a launch
     * runs on, so none either. A name the file does not give keeps upstream's default: the
     * source text of the parameter's {@code @Optional} value, quotes and all, or
     * {@value #PARAMETER_NOT_FOUND}.
     */
    static Map<String, String> suiteParameters( IJavaProject javaProject, Target target ) throws CoreException
    {
        List<IMethod> methods = new ArrayList<>();
        switch ( target.type() )
        {
            case METHOD -> {
                for ( var entry : target.classMethods().entrySet() )
                {
                    IType type = findType( javaProject, entry.getKey() );
                    for ( String name : entry.getValue().split( ";" ) )
                    {
                        IType declaring = type == null ? null : declaringType( type, name );
                        IMethod method = declaring == null ? null : Arrays.stream( declaring.getMethods() )
                                .filter( m -> m.getElementName().equals( name ) ).findFirst().orElse( null );
                        if ( method != null && method.getNumberOfParameters() > 0 )
                        {
                            methods.add( method );
                        }
                    }
                }
            }
            case CLASS, GROUP -> {
                for ( String className : target.type() == TestNGLaunchType.GROUP ? target.groupClasses() : target.classes() )
                {
                    IType type = findType( javaProject, className );
                    if ( type != null && !type.isBinary() )
                    {
                        methods.addAll( Arrays.asList( type.getMethods() ) );
                    }
                }
            }
            case PACKAGE -> {
                for ( String packageName : target.packages() )
                {
                    for ( IPackageFragment fragment : sourcePackages( javaProject, packageName ) )
                    {
                        for ( ICompilationUnit unit : fragment.getCompilationUnits() )
                        {
                            for ( IType type : unit.getAllTypes() )
                            {
                                methods.addAll( Arrays.asList( type.getMethods() ) );
                            }
                        }
                    }
                }
            }
            default -> {
                return Map.of();
            }
        }
        Map<String, String> parameters = new java.util.TreeMap<>();
        for ( IMethod method : methods )
        {
            parameterNames( method, parameters );
        }
        if ( parameters.isEmpty() )
        {
            return Map.of();
        }
        List<IFile> suites = projectSuiteFiles( javaProject.getProject() );
        if ( suites.size() != 1 )
        {
            return Map.of();
        }
        suiteFileParameters( suites.get( 0 ), parameters );
        return parameters;
    }

    /** Adds the parameter names a method declares, with upstream's default values, to {@code parameters}. */
    private static void parameterNames( IMethod method, Map<String, String> parameters ) throws JavaModelException
    {
        List<String> names = new ArrayList<>();
        for ( IAnnotation annotation : method.getAnnotations() )
        {
            String type = annotation.getElementName();
            String member = switch ( type )
            {
                case "Parameters", "org.testng.annotations.Parameters" -> "value";
                case "Test", "org.testng.annotations.Test", "Configuration", "org.testng.annotations.Configuration" -> "parameters";
                default -> null;
            };
            if ( member == null )
            {
                continue;
            }
            for ( var pair : annotation.getMemberValuePairs() )
            {
                if ( member.equals( pair.getMemberName() ) )
                {
                    Object value = pair.getValue();
                    if ( value instanceof Object[] array )
                    {
                        Arrays.stream( array ).filter( String.class::isInstance ).map( String.class::cast ).forEach( names::add );
                    }
                    else if ( value instanceof String name && !name.isEmpty() )
                    {
                        names.add( name );
                    }
                }
            }
        }
        // Upstream takes the @Optional values in the order the method's parameters carry them.
        List<String> optionals = new ArrayList<>();
        for ( var parameter : method.getParameters() )
        {
            for ( IAnnotation annotation : parameter.getAnnotations() )
            {
                if ( "Optional".equals( annotation.getElementName() ) )
                {
                    for ( var pair : annotation.getMemberValuePairs() )
                    {
                        if ( "value".equals( pair.getMemberName() ) && pair.getValue() instanceof String value )
                        {
                            optionals.add( "\"" + value + "\"" );
                        }
                    }
                }
            }
        }
        for ( int i = 0; i < names.size(); i++ )
        {
            String value = i < optionals.size() ? optionals.get( i ) : PARAMETER_NOT_FOUND;
            String known = parameters.get( names.get( i ) );
            if ( known == null || PARAMETER_NOT_FOUND.equals( known ) )
            {
                parameters.put( names.get( i ), value );
            }
        }
    }

    /** The project's TestNG suite files, as upstream's {@code searchSuites} finds them: not derived ones. */
    private static List<IFile> projectSuiteFiles( IProject project ) throws CoreException
    {
        List<IFile> suites = new ArrayList<>();
        project.accept( proxy -> {
            if ( proxy.isDerived() || proxy.isTeamPrivateMember() )
            {
                return false;
            }
            if ( proxy.getType() == org.eclipse.core.resources.IResource.FILE && proxy.getName().endsWith( ".xml" ) )
            {
                IFile file = (IFile) proxy.requestResource();
                try ( var in = file.getContents() )
                {
                    if ( SUITE_DOCTYPE.matcher( new String( in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8 ) )
                            .find() )
                    {
                        suites.add( file );
                    }
                }
                catch ( IOException | CoreException e )
                {
                    // An unreadable file is not a suite upstream can read either.
                }
            }
            return true;
        }, org.eclipse.core.resources.IResource.NONE );
        return suites;
    }

    /** Sets the values a suite file gives the named parameters: the last {@code <parameter>} of each name. */
    private static void suiteFileParameters( IFile suite, Map<String, String> parameters )
    {
        try ( var in = suite.getContents() )
        {
            suiteFileParameters( in, parameters );
        }
        catch ( Exception e )
        {
            // As upstream: a suite that cannot be parsed gives what it gave before failing.
        }
    }

    /**
     * Reads the parameters of a suite file's content into {@code parameters}, fetching
     * nothing: neither the DTD its DOCTYPE names nor any external entity it declares. A
     * suite file comes with the project, so one from a cloned repository could otherwise
     * have this read a local file or send a request - an external parameter entity in its
     * DOCTYPE can do both - when an agent merely runs its tests. The DOCTYPE itself stays
     * allowed, as every real suite file has one.
     */
    static void suiteFileParameters( java.io.InputStream in, Map<String, String> parameters )
    {
        try
        {
            var factory = javax.xml.parsers.SAXParserFactory.newInstance();
            factory.setFeature( javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true );
            factory.setFeature( "http://apache.org/xml/features/nonvalidating/load-external-dtd", false );
            factory.setFeature( "http://xml.org/sax/features/external-general-entities", false );
            factory.setFeature( "http://xml.org/sax/features/external-parameter-entities", false );
            factory.setXIncludeAware( false );
            factory.newSAXParser().parse( in, new org.xml.sax.helpers.DefaultHandler()
            {
                @Override
                public void startElement( String uri, String localName, String qName, org.xml.sax.Attributes attributes )
                {
                    String name = attributes.getValue( "name" );
                    if ( "parameter".equals( qName ) && parameters.containsKey( name ) )
                    {
                        parameters.put( name, attributes.getValue( "value" ) );
                    }
                }
            } );
        }
        catch ( Exception e )
        {
            // As upstream: a suite that cannot be parsed gives what it gave before failing.
        }
    }

    private static String xmlEscape( String text )
    {
        return text.replace( "&", "&amp;" ).replace( "<", "&lt;" ).replace( ">", "&gt;" ).replace( "\"", "&quot;" );
    }

    private static String quoted( String argument )
    {
        return "\"" + argument + "\"";
    }

    /** The TestNG launch type, or the diagnostic saying TestNG for Eclipse is missing. */
    static ILaunchConfigurationType requireTestNG( ILaunchConfigurationType type ) throws Rejected
    {
        if ( type == null )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.TESTNG_LAUNCH_TYPE_MISSING,
                    "TestNG for Eclipse is not installed: there is no '" + TESTNG_LAUNCH_TYPE_ID
                            + "' launch configuration type. Install it from the Eclipse Marketplace or the "
                            + "update site https://testng.org/testng-eclipse-update-site and restart Eclipse." ) );
        }
        return type;
    }

    // --- target resolution ---

    /**
     * What is to run, already in the form it is written to the configuration.
     *
     * @param classMethods {@code ALL_CLASS_METHODS}: class to {@code ';'}-joined method names
     * @param dependencies the {@code Class.method} tests added because the target depends on them
     * @param unresolvedDependencies dependency entries that name no test in the project
     * @param warnings what the IDE would warn about before running the target
     */
    private record Target( TestNGLaunchType type, String defaultName, List<String> classes, List<String> methods,
            List<String> packages, List<String> suites, List<String> groups, List<String> groupClasses,
            Map<String, String> classMethods, List<String> dependencies, List<String> unresolvedDependencies,
            List<String> warnings )
    {
        /** A method or class target, which resolves dependencies and warns about nothing. */
        Target( TestNGLaunchType type, String defaultName, List<String> classes, List<String> methods,
                List<String> packages, List<String> suites, List<String> groups, List<String> groupClasses,
                Map<String, String> classMethods, List<String> dependencies, List<String> unresolvedDependencies )
        {
            this( type, defaultName, classes, methods, packages, suites, groups, groupClasses, classMethods,
                    dependencies, unresolvedDependencies, List.of() );
        }

        /** A target that resolves no dependencies: package, suite and group runs, as in the IDE. */
        Target( TestNGLaunchType type, String defaultName, List<String> classes, List<String> methods,
                List<String> packages, List<String> suites, List<String> groups, List<String> groupClasses,
                Map<String, String> classMethods )
        {
            this( type, defaultName, classes, methods, packages, suites, groups, groupClasses, classMethods,
                    List.of(), List.of(), List.of() );
        }
    }

    private Target resolveTarget( IJavaProject javaProject, Request request ) throws Rejected, CoreException
    {
        List<String> classes = names( request.className() );
        List<String> methods = names( request.methodName() );
        boolean hasPackage = notBlank( request.packageName() );
        boolean hasSuite = notBlank( request.suiteFile() );
        boolean hasTests = !request.tests().isEmpty();
        int targets = ( classes.isEmpty() ? 0 : 1 ) + ( hasPackage ? 1 : 0 ) + ( hasSuite ? 1 : 0 ) + ( hasTests ? 1 : 0 );
        boolean groupsAreTheTarget = targets == 0 && notBlank( request.groups() );
        if ( targets + ( groupsAreTheTarget ? 1 : 0 ) != 1 || ( !methods.isEmpty() && classes.size() != 1 ) )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "Give exactly one target: className (one or more, comma-separated), packageName, suiteFile, "
                            + "or groups. methodName (one or more, comma-separated) requires exactly one className. "
                            + "groups given with another target filters it instead." ) );
        }
        if ( hasTests )
        {
            return testsTarget( javaProject, request.tests(), javaProject.getElementName() + " failed tests" );
        }
        if ( !classes.isEmpty() )
        {
            return methods.isEmpty() ? classTarget( javaProject, classes )
                    : methodTarget( javaProject, classes.get( 0 ), methods );
        }
        if ( hasPackage )
        {
            return packageTarget( javaProject, request.packageName().trim() );
        }
        if ( hasSuite )
        {
            return suiteTarget( javaProject, request.suiteFile().trim() );
        }
        return groupTarget( javaProject, request.groups() );
    }

    /** Comma-separated names: trimmed, blanks dropped, order kept, duplicates dropped. */
    static List<String> names( String commaSeparated )
    {
        if ( commaSeparated == null || commaSeparated.isBlank() )
        {
            return List.of();
        }
        return List.copyOf( new LinkedHashSet<>( Arrays.stream( commaSeparated.split( "," ) ).map( String::trim )
                .filter( n -> !n.isEmpty() ).toList() ) );
    }

    /**
     * Upstream {@code launchTypeConfiguration}, and for several classes
     * {@code launchTypesConfiguration}: named after the first class's simple name, followed by
     * {@code ", ..."} when there are more. When the classes' tests depend on others
     * ({@code launchTypeBasedConfiguration}), the classes declaring those are added too - a
     * CLASS run runs whole classes - and {@code ALL_CLASS_METHODS} records the closure of every
     * method, as upstream writes it.
     */
    private Target classTarget( IJavaProject javaProject, List<String> classNames ) throws Rejected, CoreException
    {
        List<IType> types = new ArrayList<>();
        for ( String className : classNames )
        {
            types.add( findTestType( javaProject, className ) );
        }
        String name = types.get( 0 ).getElementName() + ( types.size() > 1 ? ", ..." : "" );
        List<String> requested = types.stream().map( IType::getFullyQualifiedName ).distinct().toList();
        boolean mayDepend = false;
        for ( IType type : types )
        {
            mayDepend |= mayDeclare( type, "dependsOn" );
        }
        if ( !mayDepend )
        {
            return new Target( TestNGLaunchType.CLASS, name, requested, List.of(), List.of(), List.of(), List.of(),
                    List.of(), Map.of() );
        }
        // Upstream starts from every method the classes declare; inherited source methods are
        // started from too, so a dependency declared in a test base class is not missed.
        // Binary superclasses - java.lang.Object at the least - declare no tests.
        List<TestRef> starts = new ArrayList<>();
        for ( IType type : types )
        {
            Set<String> methods = new LinkedHashSet<>();
            for ( IType t : typeAndSuperclasses( type ) )
            {
                if ( t.isBinary() )
                {
                    continue;
                }
                for ( IMethod m : t.getMethods() )
                {
                    if ( !m.isConstructor() )
                    {
                        methods.add( m.getElementName() );
                    }
                }
            }
            methods.forEach( m -> starts.add( new TestRef( type.getFullyQualifiedName(), m ) ) );
        }
        Closure closure = resolveClosure( javaProject, starts );
        List<String> dependencies = closure.tests().stream().filter( r -> !requested.contains( r.className() ) )
                .map( TestRef::toString ).toList();
        Map<String, List<String>> byClass = byClass( closure.tests() );
        List<String> classes = new ArrayList<>( requested );
        byClass.keySet().stream().filter( c -> !classes.contains( c ) ).forEach( classes::add );
        return new Target( TestNGLaunchType.CLASS, name, List.copyOf( classes ), List.of(), List.of(), List.of(),
                List.of(), List.of(), joined( byClass ), dependencies, closure.unresolved() );
    }

    /**
     * Upstream {@code launchMethodBasedConfiguration}: named {@code Class.method}, after the
     * first method when there are several. Every test the methods depend on, transitively,
     * through {@code dependsOnMethods} or {@code dependsOnGroups}, is added to the same
     * configuration, as upstream's {@code launchMethodConfiguration} adds them: TestNG only
     * orders and checks the methods it is given, so a method run without its dependencies
     * runs nothing at all.
     */
    private Target methodTarget( IJavaProject javaProject, String className, List<String> methodNames )
            throws Rejected, CoreException
    {
        IType type = findTestType( javaProject, className );
        List<TestRef> starts = new ArrayList<>();
        for ( String methodName : methodNames )
        {
            // TestNG selects methods by name alone, so a JDT-style "name(params)" is reduced to the name.
            int paren = methodName.indexOf( '(' );
            String method = ( paren >= 0 ? methodName.substring( 0, paren ) : methodName ).trim();
            if ( !declaresOrInheritsMethod( type, method ) )
            {
                throw new Rejected( Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_FOUND,
                        "Method '" + method + "' not found in class '" + type.getFullyQualifiedName()
                                + "' or its superclasses." ) );
            }
            starts.add( new TestRef( type.getFullyQualifiedName(), method ) );
        }
        // Whether TestNG runs each method is read from its annotations alone, without the index.
        TestModel annotations = new TestModel( javaProject, Map.of() );
        List<String> warnings = new ArrayList<>();
        for ( TestRef start : starts )
        {
            TestMethod test = annotations.testsOf( type ).get( start.method() );
            if ( test == null )
            {
                warnings.add( start + " is not a TestNG test, so TestNG does not run it." );
            }
            else if ( !test.enabled() )
            {
                warnings.add( start + " is disabled (enabled = false, or @Ignore on it, its class or its package), "
                        + "so TestNG does not run it." );
            }
        }
        return methodsTarget( javaProject, starts, type.getTypeQualifiedName() + "." + starts.get( 0 ).method(),
                mayDeclare( type, "dependsOn" ), warnings );
    }

    /**
     * Named tests of any classes, as a METHOD target with what they depend on - what
     * TestNG's own {@code testng-failed.xml} holds for a rerun of the failures. A test whose
     * class or method is gone is left out rather than failing the rest.
     */
    private Target testsTarget( IJavaProject javaProject, List<TestRef> tests, String name )
            throws Rejected, CoreException
    {
        List<TestRef> starts = new ArrayList<>();
        for ( TestRef test : tests )
        {
            IType type = findType( javaProject, test.className() );
            if ( type != null && declaresOrInheritsMethod( type, test.method() ) && !starts.contains( test ) )
            {
                starts.add( new TestRef( type.getFullyQualifiedName(), test.method() ) );
            }
        }
        if ( starts.isEmpty() )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.TEST_CLASS_NOT_FOUND,
                    "None of the tests to run exists in project '" + javaProject.getElementName() + "' any more: "
                            + tests + "." ) );
        }
        return methodsTarget( javaProject, starts, name, true, List.of() );
    }

    private Target methodsTarget( IJavaProject javaProject, List<TestRef> starts, String name, boolean resolve,
            List<String> warnings ) throws CoreException
    {
        Closure closure = resolve ? resolveClosure( javaProject, starts ) : new Closure( starts, List.of() );
        Map<String, List<String>> byClass = byClass( closure.tests() );
        List<String> methods = closure.tests().stream().map( TestRef::method ).toList();
        List<String> dependencies = closure.tests().stream().filter( r -> !starts.contains( r ) )
                .map( TestRef::toString ).toList();
        return new Target( TestNGLaunchType.METHOD, name, List.copyOf( byClass.keySet() ), methods, List.of(),
                List.of(), List.of(), List.of(), joined( byClass ), dependencies, closure.unresolved(),
                List.copyOf( warnings ) );
    }

    private static Map<String, List<String>> byClass( List<TestRef> tests )
    {
        Map<String, List<String>> byClass = new LinkedHashMap<>();
        tests.forEach( r -> byClass.computeIfAbsent( r.className(), k -> new ArrayList<>() ).add( r.method() ) );
        return byClass;
    }

    /** {@code ALL_CLASS_METHODS} form, as upstream's {@code ConfigurationHelper.toClassMethodsMap} joins it. */
    private static Map<String, String> joined( Map<String, List<String>> byClass )
    {
        Map<String, String> joined = new LinkedHashMap<>();
        byClass.forEach( ( c, ms ) -> joined.put( c, String.join( ";", ms ) ) );
        return joined;
    }

    /**
     * Upstream {@code launchPackageConfiguration}: named {@code "package " + name}. Like
     * upstream it adds no dependencies, and like upstream it warns when the package's tests
     * depend on groups.
     */
    private Target packageTarget( IJavaProject javaProject, String packageName ) throws Rejected, CoreException
    {
        List<IPackageFragment> fragments = sourcePackages( javaProject, packageName );
        if ( fragments.isEmpty() )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.TEST_PACKAGE_NOT_FOUND,
                    "Package '" + packageName + "' not found in the source folders of '"
                            + javaProject.getElementName() + "'." ) );
        }
        return new Target( TestNGLaunchType.PACKAGE, "package " + packageName, List.of(), List.of(),
                List.of( packageName ), List.of(), List.of(), List.of(), Map.of(), List.of(), List.of(),
                packageGroupWarnings( javaProject, packageName, fragments ) );
    }

    /**
     * Upstream warns before a package run whose sources say {@code dependsOnGroups} that "group
     * dependencies [...] will be ignored": a package run runs the package and nothing else,
     * so a test depending on a group whose tests lie elsewhere fails. The same warning, naming
     * the groups, and those of them that have tests outside the package or none at all.
     */
    private List<String> packageGroupWarnings( IJavaProject javaProject, String packageName,
            List<IPackageFragment> fragments ) throws CoreException
    {
        List<IType> types = new ArrayList<>();
        boolean mentioned = false;
        for ( IPackageFragment fragment : fragments )
        {
            for ( ICompilationUnit unit : fragment.getCompilationUnits() )
            {
                for ( IType type : unit.getAllTypes() )
                {
                    types.add( type );
                    mentioned |= mayDeclare( type, "dependsOnGroups" );
                }
            }
        }
        if ( !mentioned )
        {
            return List.of();
        }
        TestModel model = new TestModel( javaProject, buildDependencyIndex( javaProject ) );
        Set<String> inPackage = new HashSet<>();
        // Group to whether a test depending on it lacks ignoreMissingDependencies, so that
        // TestNG stops the run when the group has no test in it.
        Map<String, Boolean> groups = new java.util.TreeMap<>();
        for ( IType type : types )
        {
            if ( TestModel.isInstantiable( type ) )
            {
                inPackage.add( type.getFullyQualifiedName() );
                for ( TestMethod t : model.testsOf( type ).values() )
                {
                    if ( t.enabled() )
                    {
                        t.dependsOnGroups().forEach( g -> groups.merge( g, !t.ignoreMissingDependencies(), Boolean::logicalOr ) );
                    }
                }
            }
        }
        if ( groups.isEmpty() )
        {
            return List.of();
        }
        List<String> stopping = new ArrayList<>();
        List<String> partial = new ArrayList<>();
        for ( var group : groups.entrySet() )
        {
            Set<TestRef> members = model.groupMembers().getOrDefault( group.getKey(), Set.of() );
            boolean inside = members.stream().anyMatch( r -> inPackage.contains( r.className() ) );
            if ( !inside && group.getValue() )
            {
                stopping.add( group.getKey() );
            }
            else if ( inside && members.stream().anyMatch( r -> !inPackage.contains( r.className() ) ) )
            {
                partial.add( group.getKey() );
            }
        }
        StringBuilder warning = new StringBuilder( "Tests in package " + packageName + " depend on groups "
                + groups.keySet() + ", whose tests a package run does not add: TestNG for Eclipse warns the same "
                + "before a package run. " );
        if ( stopping.isEmpty() && partial.isEmpty() )
        {
            warning.append( "All of them have their tests in the package, so this run is complete." );
        }
        else
        {
            if ( !stopping.isEmpty() )
            {
                warning.append( "Groups with no test in the package, on which TestNG stops the whole run without "
                        + "running a test: " ).append( stopping ).append( ". " );
            }
            if ( !partial.isEmpty() )
            {
                warning.append( "Groups with tests outside the package too, which this run leaves out: " )
                        .append( partial ).append( ". " );
            }
            warning.append( "To run the tests with their dependencies, use a suite file or a class or method target." );
        }
        return List.of( warning.toString().trim() );
    }

    /**
     * Upstream {@code launchSuiteConfiguration}: stores the suite's absolute file system path
     * and names the configuration {@code <project>_<project-relative path, '/' as '.'>}.
     */
    private Target suiteTarget( IJavaProject javaProject, String suiteFile ) throws Rejected
    {
        IProject project = javaProject.getProject();
        // As upstream's createLaunchSuites, a path to an existing file is taken as it is - the
        // testng-failed.xml a rerun of the failures launches lies in the output directory.
        java.io.File onDisk = new java.io.File( suiteFile );
        if ( onDisk.isAbsolute() && onDisk.isFile() )
        {
            boolean failedSuite = onDisk.toPath().normalize()
                    .equals( outputDirectory( javaProject ).resolve( FAILED_SUITE_FILE ).normalize() );
            // Upstream's launchFailedSuiteConfiguration names it <project>_<project>-testng-failed.xml.
            String defaultName = project.getName() + "_"
                    + ( failedSuite ? project.getName() + "-" + FAILED_SUITE_FILE : onDisk.getName() );
            return new Target( TestNGLaunchType.SUITE, defaultName, List.of(), List.of(), List.of(),
                    List.of( onDisk.getAbsolutePath() ), List.of(), List.of(), Map.of() );
        }
        IFile file = project.getFile( IPath.fromPortableString( suiteFile.replace( '\\', '/' ) ) );
        if ( !file.exists() || file.getLocation() == null )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_FOUND,
                    "Suite file '" + suiteFile + "' not found in project '" + project.getName()
                            + "'. Give a project-relative path, e.g. 'src/test/resources/testng.xml'." ) );
        }
        String defaultName = project.getName() + "_" + file.getProjectRelativePath().toString().replace( '/', '.' );
        return new Target( TestNGLaunchType.SUITE, defaultName, List.of(), List.of(), List.of(),
                List.of( file.getLocation().toOSString() ), List.of(), List.of(), Map.of() );
    }

    /**
     * What the launch dialog saves for a group run ({@code updateLaunchConfiguration}). The
     * group runner builds a suite whose classes are exactly {@code GROUP_LIST_CLASS}, so those
     * classes have to be found or the run would select from no classes at all and execute
     * nothing; see {@link #findGroupDeclaringClasses}.
     */
    private Target groupTarget( IJavaProject javaProject, String groups ) throws Rejected, CoreException
    {
        List<String> groupNames = splitGroups( groups );
        if ( groupNames.isEmpty() )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "groups names no group: give one or more comma-separated group names." ) );
        }
        Map<String, Set<String>> declaringClasses = findGroupDeclaringClasses( javaProject );
        List<String> undeclared = groupNames.stream().filter( g -> !declaringClasses.containsKey( g ) ).toList();
        if ( !undeclared.isEmpty() )
        {
            String known = declaringClasses.isEmpty() ? "none" : String.join( ", ", new TreeSet<>( declaringClasses.keySet() ) );
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_FOUND,
                    "No TestNG test in project '" + javaProject.getElementName()
                            + "' or the projects it requires is in group(s) " + undeclared
                            + ". Groups declared there: " + known + "." ) );
        }
        Set<String> classes = new TreeSet<>();
        groupNames.forEach( g -> classes.addAll( declaringClasses.get( g ) ) );
        Map<String, String> classMethods = new LinkedHashMap<>();
        classes.forEach( c -> classMethods.put( c, "" ) );
        String defaultName = javaProject.getElementName() + " groups " + String.join( ",", groupNames );
        return new Target( TestNGLaunchType.GROUP, defaultName, List.of(), List.of(), List.of(), List.of(),
                groupNames, List.copyOf( classes ), classMethods );
    }

    // --- writing ---

    private void write( ILaunchConfigurationWorkingCopy wc, String projectName, Target target, String vmArgs,
            String programArgs, String groupFilters ) throws CoreException
    {
        wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, projectName );
        wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, REMOTE_TESTNG_MAIN );
        wc.setAttribute( ATTR_TYPE, target.type().value );

        TARGET_ATTRIBUTES.forEach( wc::removeAttribute );
        switch ( target.type() )
        {
            case CLASS, METHOD, PACKAGE ->
            {
                wc.setAttribute( ATTR_CLASS_TEST_LIST, new ArrayList<>( target.classes() ) );
                wc.setAttribute( ATTR_METHOD_TEST_LIST, new ArrayList<>( target.methods() ) );
                wc.setAttribute( ATTR_PACKAGE_TEST_LIST, new ArrayList<>( target.packages() ) );
                wc.setAttribute( ATTR_ALL_METHODS_LIST, new LinkedHashMap<>( target.classMethods() ) );
                // Only these three shortcuts write the listeners; the suite shortcut and the
                // dialog leave whatever is there.
                wc.setAttribute( ATTR_PRE_DEFINED_LISTENERS, preDefinedListeners( projectName ) );
            }
            case SUITE -> wc.setAttribute( ATTR_SUITE_TEST_LIST, new ArrayList<>( target.suites() ) );
            case GROUP ->
            {
                wc.setAttribute( ATTR_CLASS_TEST_LIST, new ArrayList<String>() );
                wc.setAttribute( ATTR_PACKAGE_TEST_LIST, new ArrayList<String>() );
                wc.setAttribute( ATTR_GROUP_LIST, new ArrayList<>( target.groups() ) );
                wc.setAttribute( ATTR_GROUP_CLASS_LIST, new ArrayList<>( target.groupClasses() ) );
                wc.setAttribute( ATTR_ALL_METHODS_LIST, new LinkedHashMap<>( target.classMethods() ) );
            }
        }

        if ( vmArgs != null )
        {
            wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_VM_ARGUMENTS, vmArgs );
        }
        // The group filters are this tool's: those of an earlier request are replaced, never
        // left behind to filter a re-targeted configuration.
        String base = programArgs != null ? programArgs
                : withoutGroupFilters( wc.getAttribute( IJavaLaunchConfigurationConstants.ATTR_PROGRAM_ARGUMENTS, "" ) );
        String arguments = ( groupFilters + " " + base ).trim();
        if ( arguments.isEmpty() )
        {
            wc.removeAttribute( IJavaLaunchConfigurationConstants.ATTR_PROGRAM_ARGUMENTS );
        }
        else
        {
            wc.setAttribute( IJavaLaunchConfigurationConstants.ATTR_PROGRAM_ARGUMENTS, arguments );
        }
    }

    private static final Pattern GROUP_FILTER = Pattern.compile( "(^|\\s)-(groups|excludegroups)\\s+(\"[^\"]*\"|\\S+)" );

    /**
     * TestNG's {@code -groups} and {@code -excludegroups}, which apply to every suite of the
     * run, the ones TestNG for Eclipse generates included; TestNG still runs the methods an
     * included test depends on.
     */
    static String groupFilterArguments( List<String> include, List<String> exclude )
    {
        StringBuilder arguments = new StringBuilder();
        if ( !include.isEmpty() )
        {
            arguments.append( "-groups \"" ).append( String.join( ",", include ) ).append( '"' );
        }
        if ( !exclude.isEmpty() )
        {
            arguments.append( arguments.isEmpty() ? "" : " " ).append( "-excludegroups \"" )
                    .append( String.join( ",", exclude ) ).append( '"' );
        }
        return arguments.toString();
    }

    static String withoutGroupFilters( String arguments )
    {
        return GROUP_FILTER.matcher( arguments ).replaceAll( "$1" ).trim().replaceAll( "\\s{2,}", " " );
    }

    /**
     * The listeners TestNG's preferences pre-define for the project, falling back to the
     * workspace-wide setting, as upstream's {@code PreferenceStoreUtil.getPreDefinedListeners}
     * reads them. Read from the preference node by name, so no TestNG class is needed.
     */
    private static String preDefinedListeners( String projectName )
    {
        var preferences = Platform.getPreferencesService();
        String projectValue = preferences.getString( TESTNG_PREFERENCE_NODE,
                projectName + PREF_PRE_DEFINED_LISTENERS, "", null );
        String value = projectValue.isBlank()
                ? preferences.getString( TESTNG_PREFERENCE_NODE, PREF_PRE_DEFINED_LISTENERS, "", null )
                : projectValue;
        return value.trim();
    }

    /**
     * Where TestNG for Eclipse tells TestNG to write its reports for this project: the
     * project's {@code .outdir} preference, else the workspace one, else {@code test-output},
     * appended to the project's location exactly as upstream's
     * {@code PreferenceStoreUtil.getOutputAbsolutePath} appends it.
     */
    static java.nio.file.Path outputDirectory( IJavaProject javaProject )
    {
        String outdir = testNGPreference( javaProject.getElementName(), ".outdir" );
        if ( outdir.isBlank() )
        {
            outdir = "test-output";
        }
        return java.nio.file.Path.of( javaProject.getProject().getLocation().toOSString() + "/" + outdir );
    }

    /**
     * Whether TestNG's preferences turn its default listeners off for the project
     * ({@code -usedefaultlisteners false}), which also turns off the XML report.
     */
    static boolean defaultListenersDisabled( String projectName )
    {
        return Boolean.parseBoolean( testNGPreference( projectName, ".disabledListeners" ) );
    }

    /** A TestNG for Eclipse preference: the project's own value, else the workspace one. */
    private static String testNGPreference( String projectName, String key )
    {
        var preferences = Platform.getPreferencesService();
        String projectValue = preferences.getString( TESTNG_PREFERENCE_NODE, projectName + key, "", null );
        return projectValue.isBlank() ? preferences.getString( TESTNG_PREFERENCE_NODE, key, "", null ) : projectValue;
    }

    // --- lookups ---

    static IJavaProject resolveJavaProject( String projectName ) throws Rejected, CoreException
    {
        if ( !notBlank( projectName ) )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR, "projectName is required." ) );
        }
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject( projectName.trim() );
        if ( !project.exists() )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.PROJECT_NOT_FOUND,
                    "Project '" + projectName + "' does not exist. Use listProjects to find it." ) );
        }
        if ( !project.isOpen() )
        {
            throw new Rejected( Diagnostic.retryable( DiagnosticCode.PROJECT_NOT_FOUND,
                    "Project '" + projectName + "' is closed." ) );
        }
        if ( !project.hasNature( JavaCore.NATURE_ID ) )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.PROJECT_NOT_FOUND,
                    "Project '" + projectName + "' is not a Java project." ) );
        }
        return JavaCore.create( project );
    }

    private static IType findTestType( IJavaProject javaProject, String className )
            throws Rejected, JavaModelException
    {
        IType type = javaProject.findType( className );
        if ( type == null || !type.exists() )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.TEST_CLASS_NOT_FOUND,
                    "Class '" + className + "' not found in project '" + javaProject.getElementName() + "'." ) );
        }
        return type;
    }

    /** TestNG runs inherited test methods too, so the superclasses count. */
    private static boolean declaresOrInheritsMethod( IType type, String methodName ) throws JavaModelException
    {
        if ( hasMethodNamed( type, methodName ) )
        {
            return true;
        }
        for ( IType superclass : type.newSupertypeHierarchy( null ).getAllSuperclasses( type ) )
        {
            if ( hasMethodNamed( superclass, methodName ) )
            {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMethodNamed( IType type, String methodName ) throws JavaModelException
    {
        for ( IMethod m : type.getMethods() )
        {
            if ( m.getElementName().equals( methodName ) )
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The TestNG tests in the project's own source, or in one package or class of it: the
     * concrete classes TestNG runs, each test with the groups and dependencies TestNG reads
     * for it. Read from source alone, so TestNG for Eclipse is not needed.
     */
    public TestNGTestsResponse findTests( String projectName, String packageName, String className )
    {
        try
        {
            IJavaProject javaProject = resolveJavaProject( projectName );
            String project = javaProject.getElementName();
            if ( notBlank( packageName ) && notBlank( className ) )
            {
                throw new Rejected( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                        "Give packageName or className, not both." ) );
            }
            TestModel model = new TestModel( javaProject, buildDependencyIndex( javaProject ) );
            Set<IType> candidates = new LinkedHashSet<>();
            String scope = null;
            if ( notBlank( className ) )
            {
                IType type = findType( javaProject, className.trim() );
                if ( type == null || type.isBinary() || !type.getJavaProject().equals( javaProject ) )
                {
                    throw new Rejected( Diagnostic.fatal( DiagnosticCode.TEST_CLASS_NOT_FOUND,
                            "Class '" + className.trim() + "' not found in the source of project '" + project + "'." ) );
                }
                candidates.add( type );
                scope = "class " + type.getFullyQualifiedName();
            }
            else
            {
                List<IPackageFragment> fragments = new ArrayList<>();
                if ( notBlank( packageName ) )
                {
                    fragments.addAll( sourcePackages( javaProject, packageName.trim() ) );
                    if ( fragments.isEmpty() )
                    {
                        throw new Rejected( Diagnostic.fatal( DiagnosticCode.RESOURCE_NOT_FOUND,
                                "Package '" + packageName.trim() + "' not found in the source folders of project '"
                                        + project + "'." ) );
                    }
                    scope = "package " + packageName.trim();
                }
                else
                {
                    for ( IPackageFragmentRoot root : javaProject.getPackageFragmentRoots() )
                    {
                        if ( root.getKind() == IPackageFragmentRoot.K_SOURCE && root.getJavaProject().equals( javaProject ) )
                        {
                            for ( var child : root.getChildren() )
                            {
                                fragments.add( (IPackageFragment) child );
                            }
                        }
                    }
                }
                candidates.addAll( candidateTestTypes( model, fragments ) );
            }
            List<TestNGTestsResponse.TestNGClass> classes = new ArrayList<>();
            List<String> disabled = new ArrayList<>();
            for ( IType type : candidates )
            {
                if ( !TestModel.isInstantiable( type ) )
                {
                    continue;
                }
                List<TestNGTestsResponse.TestNGTest> tests = new ArrayList<>();
                for ( Map.Entry<String, TestMethod> test : model.testsOf( type ).entrySet() )
                {
                    TestMethod t = test.getValue();
                    if ( !t.enabled() )
                    {
                        disabled.add( type.getFullyQualifiedName() + "." + test.getKey() );
                        continue;
                    }
                    tests.add( new TestNGTestsResponse.TestNGTest( test.getKey(), List.copyOf( t.groups() ),
                            List.copyOf( t.dependsOnMethods() ), List.copyOf( t.dependsOnGroups() ) ) );
                }
                if ( !tests.isEmpty() )
                {
                    var resource = type.getResource();
                    classes.add( new TestNGTestsResponse.TestNGClass( type.getFullyQualifiedName(),
                            resource == null ? null : resource.getProjectRelativePath().toString(),
                            UnitTestService.likelyRequiresPdeHarness( type ), tests ) );
                }
            }
            classes.sort( java.util.Comparator.comparing( TestNGTestsResponse.TestNGClass::className ) );
            java.util.Collections.sort( disabled );
            return TestNGTestsResponse.of( project, scope, classes, disabled );
        }
        catch ( Rejected e )
        {
            return TestNGTestsResponse.failure( projectName, e.diagnostic );
        }
        catch ( CoreException e )
        {
            logger.error( "Error finding TestNG tests", e );
            return TestNGTestsResponse.failure( projectName, Diagnostic.fatal( DiagnosticCode.INTERNAL_ERROR,
                    "The TestNG tests could not be read: " + e.getMessage() ) );
        }
    }

    /**
     * The types of the fragments that may hold TestNG tests: those of a compilation unit that
     * names TestNG, and those extending one of them - a test base class may be all that
     * mentions it.
     */
    private static Set<IType> candidateTestTypes( TestModel model, List<IPackageFragment> fragments )
            throws JavaModelException
    {
        List<IType> mentioning = new ArrayList<>();
        Set<IType> others = new HashSet<>();
        for ( IPackageFragment fragment : fragments )
        {
            for ( ICompilationUnit unit : fragment.getCompilationUnits() )
            {
                String source = unit.getSource();
                ( source != null && source.contains( "testng" ) ? mentioning : others )
                        .addAll( Arrays.asList( unit.getAllTypes() ) );
            }
        }
        Set<IType> candidates = new LinkedHashSet<>( mentioning );
        Set<IType> subtypes = model.subtypesOf( mentioning );
        others.stream().filter( subtypes::contains ).forEach( candidates::add );
        return candidates;
    }

    /** The package's fragments in the project's own source folders; empty when it has none. */
    private static List<IPackageFragment> sourcePackages( IJavaProject javaProject, String packageName )
            throws JavaModelException
    {
        List<IPackageFragment> fragments = new ArrayList<>();
        for ( IPackageFragmentRoot root : javaProject.getPackageFragmentRoots() )
        {
            if ( root.getKind() == IPackageFragmentRoot.K_SOURCE && root.getJavaProject().equals( javaProject )
                    && root.getPackageFragment( packageName ).exists() )
            {
                fragments.add( root.getPackageFragment( packageName ) );
            }
        }
        return fragments;
    }

    private static void validateName( ILaunchManager launchManager, String name ) throws Rejected
    {
        try
        {
            launchManager.isValidLaunchConfigurationName( name );
        }
        catch ( IllegalArgumentException e )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.VALIDATION_ERROR,
                    "'" + name + "' cannot be a launch configuration name: " + e.getMessage()
                            + " Pass a different configurationName." ) );
        }
    }

    /**
     * A configuration of another type is the user's and is never overwritten. One whose type
     * cannot even be resolved - a TestNG configuration left behind after TestNG was uninstalled
     * reads like that - is let through only for the missing-TestNG diagnostic to report.
     */
    private static void rejectUnlessTestNG( ILaunchConfiguration existing, String name,
            ILaunchConfigurationType testNGType ) throws Rejected
    {
        String typeId;
        String typeName;
        try
        {
            ILaunchConfigurationType existingType = existing.getType();
            typeId = existingType.getIdentifier();
            typeName = existingType.getName();
        }
        catch ( CoreException e )
        {
            if ( testNGType == null )
            {
                return;
            }
            typeId = null;
            typeName = "an unknown type";
        }
        if ( !TESTNG_LAUNCH_TYPE_ID.equals( typeId ) )
        {
            throw new Rejected( Diagnostic.fatal( DiagnosticCode.RESOURCE_ALREADY_EXISTS,
                    "A launch configuration named '" + name + "' already exists with type '" + typeName
                            + "' and is left unchanged. Pass a different configurationName." ) );
        }
    }

    static ILaunchConfiguration findByName( ILaunchManager launchManager, String name ) throws CoreException
    {
        for ( ILaunchConfiguration config : launchManager.getLaunchConfigurations() )
        {
            if ( config.getName().equals( name ) )
            {
                return config;
            }
        }
        return null;
    }

    // --- groups and dependencies ---

    /** Comma-separated, as upstream's {@code StringUtils.stringToList} splits; order kept, duplicates dropped. */
    private static List<String> splitGroups( String groups )
    {
        return List.copyOf( new LinkedHashSet<>( Arrays.stream( groups.split( "," ) ).map( String::trim )
                .filter( s -> !s.isEmpty() ).toList() ) );
    }

    /**
     * Group name to the concrete classes TestNG runs its tests in, across the project and the
     * projects it requires: those declaring it in {@code @Test(groups=...)}, at class or
     * method level, as upstream's {@code GroupSelector} finds them, and also - unlike the
     * selector - the concrete subclasses of a class declaring it, which inherit its tests.
     * For a group declared only in an abstract base class, those subclasses are the only
     * classes it runs in: TestNG cannot instantiate the base class.
     */
    Map<String, Set<String>> findGroupDeclaringClasses( IJavaProject javaProject ) throws CoreException
    {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        TestModel model = new TestModel( javaProject, buildDependencyIndex( javaProject ) );
        model.groupMembers().forEach( ( group, tests ) -> tests
                .forEach( t -> result.computeIfAbsent( group, k -> new TreeSet<>() ).add( t.className() ) ) );
        return result;
    }

    /** One test method in the class it is run in: the unit a dependency closure is made of. */
    public record TestRef( String className, String method )
    {
        @Override
        public String toString()
        {
            return className + "." + method;
        }
    }

    /**
     * A dependency closure: the tests to run, those asked for first, then each dependency in
     * the order it was reached; and the entries that name no test TestNG runs - none at all,
     * or only one that is disabled or not a test - which make TestNG stop the whole run
     * unless the test declaring them says {@code ignoreMissingDependencies}.
     */
    record Closure( List<TestRef> tests, List<String> unresolved )
    {
    }

    /**
     * Every test that {@code starts} depend on, transitively, through {@code dependsOnMethods}
     * and {@code dependsOnGroups} - upstream's {@code findMethodTransitiveClosure} over
     * {@code DependencyInfo}, which TestNG for Eclipse runs before a method or class launch.
     * Where upstream reads the annotations differently from TestNG, they are read as TestNG
     * reads them at run time (see {@link TestModel}): class-level {@code @Test} attributes
     * apply to the class's tests and its subclasses' ones; a {@code dependsOnMethods} entry may
     * be a regular expression ({@code "init.*"}); and a test inherited from a superclass, as a
     * dependency or a group member, is recorded under the concrete class it runs in, not under
     * the (often abstract) class declaring it, which TestNG skips.
     */
    Closure resolveClosure( IJavaProject javaProject, List<TestRef> starts ) throws CoreException
    {
        TestModel model = new TestModel( javaProject, buildDependencyIndex( javaProject ) );
        Map<String, IType> types = new HashMap<>();
        LinkedHashSet<TestRef> result = new LinkedHashSet<>( starts );
        Deque<TestRef> work = new ArrayDeque<>( starts );
        Set<String> unresolved = new LinkedHashSet<>();
        while ( !work.isEmpty() )
        {
            TestRef ref = work.poll();
            IType type = types.computeIfAbsent( ref.className(), c -> findType( javaProject, c ) );
            TestMethod test = type == null ? null : model.testsOf( type ).get( ref.method() );
            if ( test == null || !test.enabled() )
            {
                continue; // TestNG does not run it, so it depends on nothing
            }
            for ( String entry : test.dependsOnMethods() )
            {
                List<TestRef> found = new ArrayList<>();
                String notRun = null;
                for ( TestRef candidate : resolveMethodDependency( javaProject, model, type, entry ) )
                {
                    // A plain or qualified name may name a method TestNG does not run, which it
                    // reports as "not annotated with @Test or not included" and stops the run.
                    IType candidateType = types.computeIfAbsent( candidate.className(), c -> findType( javaProject, c ) );
                    TestMethod dependency = candidateType == null ? null
                            : model.testsOf( candidateType ).get( candidate.method() );
                    if ( dependency != null && dependency.enabled() )
                    {
                        found.add( candidate );
                    }
                    else
                    {
                        notRun = dependency == null ? "which is not a test" : "which is disabled";
                    }
                }
                if ( found.isEmpty() && !test.ignoreMissingDependencies() )
                {
                    unresolved.add( ref + " dependsOnMethods '" + entry + "'" + ( notRun == null ? "" : ", " + notRun ) );
                }
                for ( TestRef dependency : found )
                {
                    if ( !dependency.equals( ref ) && result.add( dependency ) )
                    {
                        work.add( dependency );
                    }
                }
            }
            for ( String group : test.dependsOnGroups() )
            {
                Set<TestRef> members = model.groupMembers().getOrDefault( group, Set.of() );
                if ( members.isEmpty() && !test.ignoreMissingDependencies() )
                {
                    unresolved.add( ref + " dependsOnGroups '" + group + "'" );
                }
                for ( TestRef dependency : members )
                {
                    if ( result.add( dependency ) )
                    {
                        work.add( dependency );
                    }
                }
            }
        }
        return new Closure( List.copyOf( result ), List.copyOf( unresolved ) );
    }

    /**
     * Upstream's {@code JDTUtil.fuzzyFindMethodInProject}: {@code com.x.Other.m} names a
     * method of another class, a plain name one of the class being run or its superclasses.
     * Any other entry is matched as TestNG's {@code MethodHelper} matches it, as a regular
     * expression: one without a dot against the names of the tests in the class being run;
     * one with a dot against the {@code declaringClass.method} name of every test in the
     * project and the projects it requires, and failing that, with all before its last dot
     * replaced by the class being run - so {@code "init.*"}, whose dot is the regex's, names
     * every test of that class. The entry is not trimmed: TestNG does not trim it either, and
     * an entry with a stray space makes TestNG run nothing, so it is reported unresolved.
     */
    private static List<TestRef> resolveMethodDependency( IJavaProject javaProject, TestModel model, IType context,
            String entry ) throws JavaModelException
    {
        String name = entry;
        int dot = name.lastIndexOf( '.' );
        if ( dot > 0 )
        {
            IType other = findType( javaProject, name.substring( 0, dot ) );
            String method = name.substring( dot + 1 );
            if ( other != null && declaresOrInheritsMethod( other, method ) )
            {
                return List.of( new TestRef( other.getFullyQualifiedName(), method ) );
            }
        }
        if ( declaresOrInheritsMethod( context, name ) )
        {
            return List.of( new TestRef( context.getFullyQualifiedName(), name ) );
        }
        String regex = name.replace( "$", "\\$" );
        Pattern pattern;
        try
        {
            pattern = Pattern.compile( regex );
        }
        catch ( PatternSyntaxException e )
        {
            return List.of();
        }
        if ( dot < 0 )
        {
            return model.enabledTestsOf( context ).stream().filter( m -> pattern.matcher( m ).matches() )
                    .map( m -> new TestRef( context.getFullyQualifiedName(), m ) ).toList();
        }
        Map<String, List<TestRef>> all = model.testsByCanonicalName();
        List<TestRef> found = matching( all, pattern );
        if ( found.isEmpty() )
        {
            try
            {
                found = matching( all, Pattern.compile( context.getFullyQualifiedName() + regex.substring( regex.lastIndexOf( '.' ) ) ) );
            }
            catch ( PatternSyntaxException e )
            {
                return List.of();
            }
        }
        return found;
    }

    private static List<TestRef> matching( Map<String, List<TestRef>> tests, Pattern pattern )
    {
        List<TestRef> found = new ArrayList<>();
        tests.forEach( ( canonical, refs ) -> {
            if ( pattern.matcher( canonical ).matches() )
            {
                found.addAll( refs );
            }
        } );
        return found;
    }

    /**
     * Whether the type or a superclass says {@code keyword} anywhere in its source - the
     * cheap test that spares a launch without dependencies the project scan, as upstream's
     * {@code methodHasDependencies} and {@code findDependsOnMethodsOrGroups} spare it.
     */
    private static boolean mayDeclare( IType type, String keyword ) throws JavaModelException
    {
        for ( IType t : typeAndSuperclasses( type ) )
        {
            ICompilationUnit unit = t.getCompilationUnit();
            String source = unit == null ? null : unit.getSource();
            if ( source != null && source.contains( keyword ) )
            {
                return true;
            }
        }
        return false;
    }

    private static List<IType> typeAndSuperclasses( IType type ) throws JavaModelException
    {
        List<IType> types = new ArrayList<>();
        types.add( type );
        types.addAll( Arrays.asList( type.newSupertypeHierarchy( null ).getAllSuperclasses( type ) ) );
        return types;
    }

    /** The class, the type itself or a superclass, that declares the named method. */
    private static IType declaringType( IType type, String methodName ) throws JavaModelException
    {
        for ( IType t : typeAndSuperclasses( type ) )
        {
            if ( hasMethodNamed( t, methodName ) )
            {
                return t;
            }
        }
        return null;
    }

    /** A source or binary type by fully qualified name; {@code $} for nested types is accepted too. */
    private static IType findType( IJavaProject javaProject, String name )
    {
        try
        {
            IType type = javaProject.findType( name.replace( '$', '.' ) );
            return type != null && type.exists() ? type : null;
        }
        catch ( JavaModelException e )
        {
            return null;
        }
    }

    /**
     * Whether a source element carries TestNG's {@code @Test}, the simple name resolved in
     * the context of {@code type}. Used for the classes the dependency index leaves out
     * because they declare no group or dependency.
     */
    private static boolean isTestNGTest( IType type, IAnnotatable element ) throws JavaModelException
    {
        return testNGAnnotation( type, element, TESTNG_TEST_ANNOTATION ) != null;
    }

    /**
     * The annotation of type {@code qualifiedName} on an element, its simple name resolved in
     * the context of {@code type}; null when there is none.
     */
    private static IAnnotation testNGAnnotation( IType type, IAnnotatable element, String qualifiedName )
            throws JavaModelException
    {
        String simpleName = qualifiedName.substring( qualifiedName.lastIndexOf( '.' ) + 1 );
        for ( IAnnotation annotation : element.getAnnotations() )
        {
            String name = annotation.getElementName();
            if ( qualifiedName.equals( name ) )
            {
                return annotation;
            }
            if ( simpleName.equals( name ) && !type.isBinary() )
            {
                String[][] resolved = type.resolveType( name );
                if ( resolved != null && resolved.length == 1
                        && qualifiedName.equals( resolved[0][0] + "." + resolved[0][1] ) )
                {
                    return annotation;
                }
            }
        }
        return null;
    }

    /**
     * A boolean attribute of an annotation, when written as a literal; {@code fallback} when
     * the annotation is missing, leaves the attribute out, or gives it as an expression.
     */
    private static boolean booleanMember( IAnnotation annotation, String member, boolean fallback )
            throws JavaModelException
    {
        if ( annotation == null )
        {
            return fallback;
        }
        for ( var pair : annotation.getMemberValuePairs() )
        {
            if ( member.equals( pair.getMemberName() ) && pair.getValue() instanceof Boolean value )
            {
                return value;
            }
        }
        return fallback;
    }

    /**
     * Whether the package of a source type carries TestNG's {@code @Ignore} in its
     * {@code package-info.java}, which {@code IgnoreListener} reads from the class's package.
     */
    private static boolean packageIgnored( IType type ) throws JavaModelException
    {
        if ( type.isBinary() || type.getPackageFragment() == null )
        {
            return false;
        }
        ICompilationUnit info = type.getPackageFragment().getCompilationUnit( "package-info.java" );
        if ( !info.exists() )
        {
            return false;
        }
        for ( var declaration : info.getPackageDeclarations() )
        {
            for ( IAnnotation annotation : declaration.getAnnotations() )
            {
                String name = annotation.getElementName();
                if ( TESTNG_IGNORE_ANNOTATION.equals( name ) || ( "Ignore".equals( name )
                        && ( info.getImport( TESTNG_IGNORE_ANNOTATION ).exists()
                                || info.getImport( "org.testng.annotations.*" ).exists() ) ) )
                {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * A test as TestNG sees it in the class it runs in: its own {@code @Test} attributes
     * followed by the class-level ones, without repeats, as TestNG's {@code JDK15TagFactory}
     * joins them.
     *
     * @param enabled false when the {@code @Test} that applies - the method's own, else the
     *            class-level one - says {@code enabled = false}, or when TestNG's
     *            {@code IgnoreListener} finds {@code @Ignore} on the method, the class, a
     *            superclass or the package: TestNG then does not run the test, and a test
     *            depending on it stops the whole run
     * @param ignoreMissingDependencies the applying {@code @Test} says so: TestNG then runs
     *            the test although a dependency matches nothing
     */
    record TestMethod( Set<String> groups, Set<String> dependsOnMethods, Set<String> dependsOnGroups, boolean enabled,
            boolean ignoreMissingDependencies )
    {
    }

    /**
     * The project's tests as TestNG sees them at run time, read from the annotation index.
     * <ul>
     * <li>The class-level {@code @Test} attributes of the class being run <em>and of every
     * superclass</em> apply to each of its tests ({@code findInheritedStringArray}).</li>
     * <li>A class is the one it is run as: inherited methods are its tests too, and a
     * method's own {@code @Test} is the one on its most derived declaration.</li>
     * <li>A method is a test when it carries {@code @Test}, or when it is public and the
     * class or a superclass carries a class-level {@code @Test}.</li>
     * <li>Abstract classes are never run ({@code TestNGClassFinder} skips them), so a group's
     * tests are found in the concrete classes declaring or inheriting them.</li>
     * </ul>
     */
    static final class TestModel
    {
        private final IJavaProject javaProject;
        private final Map<String, TestClassInfo> index;
        private final Map<String, Map<String, TestMethod>> tests = new HashMap<>();
        private Map<String, Set<TestRef>> groupMembers;

        TestModel( IJavaProject javaProject, Map<String, TestClassInfo> index )
        {
            this.javaProject = javaProject;
            this.index = index;
        }

        /** Test method name to the test, for the tests TestNG runs in {@code type}. */
        Map<String, TestMethod> testsOf( IType type ) throws JavaModelException
        {
            String key = type.getFullyQualifiedName();
            Map<String, TestMethod> cached = tests.get( key );
            if ( cached != null )
            {
                return cached;
            }
            // Binary superclasses - java.lang.Object at the least - are not indexed and declare no tests.
            List<IType> chain = new ArrayList<>();
            for ( IType t : typeAndSuperclasses( type ) )
            {
                if ( !t.isBinary() )
                {
                    chain.add( t );
                }
            }
            boolean classTest = false;
            // The class-level @Test TestNG falls back to for a method without its own, and
            // whether @Ignore on the class, a superclass or the class's package ignores them all.
            IAnnotation classAnnotation = null;
            boolean classIgnored = packageIgnored( type );
            for ( IType t : typeAndSuperclasses( type ) )
            {
                if ( classAnnotation == null )
                {
                    classAnnotation = testNGAnnotation( t, t, TESTNG_TEST_ANNOTATION );
                }
                classIgnored |= testNGAnnotation( t, t, TESTNG_IGNORE_ANNOTATION ) != null;
            }
            Set<String> classGroups = new LinkedHashSet<>();
            Set<String> classDependsOnMethods = new LinkedHashSet<>();
            Set<String> classDependsOnGroups = new LinkedHashSet<>();
            for ( IType t : chain )
            {
                TestClassInfo info = index.get( t.getFullyQualifiedName() );
                if ( info != null )
                {
                    classTest |= info.classTest;
                    classGroups.addAll( info.groups );
                    classDependsOnMethods.addAll( info.dependsOnMethods );
                    classDependsOnGroups.addAll( info.dependsOnGroups );
                }
                else
                {
                    classTest |= isTestNGTest( t, t );
                }
            }
            Map<String, TestMethod> result = new LinkedHashMap<>();
            Set<String> seen = new HashSet<>();
            for ( int i = 0; i < chain.size(); i++ )
            {
                IType t = chain.get( i );
                TestClassInfo info = index.get( t.getFullyQualifiedName() );
                for ( IMethod m : t.getMethods() )
                {
                    int flags = m.getFlags();
                    if ( m.isConstructor() || ( i > 0 && Flags.isPrivate( flags ) ) || !seen.add( m.getElementName() ) )
                    {
                        continue;
                    }
                    TestMethodInfo own = info == null ? null : info.methods.get( m.getElementName() );
                    boolean annotated = own != null || ( info == null && isTestNGTest( t, m ) );
                    if ( !annotated && !( classTest && Flags.isPublic( flags ) ) )
                    {
                        continue;
                    }
                    Set<String> groups = new LinkedHashSet<>();
                    Set<String> dependsOnMethods = new LinkedHashSet<>();
                    Set<String> dependsOnGroups = new LinkedHashSet<>();
                    if ( own != null )
                    {
                        groups.addAll( own.groups );
                        dependsOnMethods.addAll( own.dependsOnMethods );
                        dependsOnGroups.addAll( own.dependsOnGroups );
                    }
                    groups.addAll( classGroups );
                    dependsOnMethods.addAll( classDependsOnMethods );
                    dependsOnGroups.addAll( classDependsOnGroups );
                    IAnnotation ownAnnotation = testNGAnnotation( t, m, TESTNG_TEST_ANNOTATION );
                    IAnnotation applying = ownAnnotation != null ? ownAnnotation : classAnnotation;
                    boolean enabled = booleanMember( applying, "enabled", true ) && !classIgnored
                            && ( i == 0 || !packageIgnored( t ) )
                            && testNGAnnotation( t, m, TESTNG_IGNORE_ANNOTATION ) == null;
                    result.put( m.getElementName(), new TestMethod( groups, dependsOnMethods, dependsOnGroups, enabled,
                            booleanMember( applying, "ignoreMissingDependencies", false ) ) );
                }
            }
            tests.put( key, result );
            return result;
        }

        /** The names of the tests TestNG runs in {@code type}: those {@link TestMethod#enabled()}. */
        List<String> enabledTestsOf( IType type ) throws JavaModelException
        {
            return testsOf( type ).entrySet().stream().filter( e -> e.getValue().enabled() ).map( Map.Entry::getKey )
                    .toList();
        }

        /**
         * Group name to its tests, each in the concrete class it runs in: the classes that
         * declare a group, at class or method level, and their subclasses, which inherit it.
         */
        Map<String, Set<TestRef>> groupMembers() throws JavaModelException
        {
            if ( groupMembers != null )
            {
                return groupMembers;
            }
            Set<IType> candidates = new LinkedHashSet<>();
            ITypeHierarchy hierarchy = null;
            for ( TestClassInfo info : index.values() )
            {
                if ( !info.declaresGroups() )
                {
                    continue;
                }
                IType type = findType( javaProject, info.name );
                if ( type == null )
                {
                    continue;
                }
                candidates.add( type );
                if ( !Flags.isFinal( type.getFlags() ) )
                {
                    if ( hierarchy == null )
                    {
                        hierarchy = sourceHierarchy();
                    }
                    candidates.addAll( Arrays.asList( hierarchy.getAllSubtypes( type ) ) );
                }
            }
            Map<String, Set<TestRef>> members = new LinkedHashMap<>();
            for ( IType type : candidates )
            {
                if ( !isInstantiable( type ) )
                {
                    continue;
                }
                String name = type.getFullyQualifiedName();
                for ( Map.Entry<String, TestMethod> test : testsOf( type ).entrySet() )
                {
                    if ( !test.getValue().enabled() )
                    {
                        continue; // TestNG leaves a disabled test out of its groups
                    }
                    for ( String group : test.getValue().groups() )
                    {
                        members.computeIfAbsent( group, k -> new LinkedHashSet<>() )
                                .add( new TestRef( name, test.getKey() ) );
                    }
                }
            }
            groupMembers = members;
            return members;
        }

        /** The type hierarchy of every source type of the project and the projects it requires. */
        private Map<String, List<TestRef>> byCanonicalName;

        /**
         * Every test of the project and the projects it requires, by the name TestNG matches a
         * {@code dependsOnMethods} regular expression against: the class declaring the method,
         * a dot and its name. An inherited test is listed under each concrete class running it.
         */
        Map<String, List<TestRef>> testsByCanonicalName() throws JavaModelException
        {
            if ( byCanonicalName != null )
            {
                return byCanonicalName;
            }
            List<IPackageFragment> fragments = new ArrayList<>();
            for ( IJavaProject project : projectAndRequired( javaProject ) )
            {
                for ( IPackageFragmentRoot root : project.getPackageFragmentRoots() )
                {
                    if ( root.getKind() == IPackageFragmentRoot.K_SOURCE && root.getJavaProject().equals( project ) )
                    {
                        for ( var child : root.getChildren() )
                        {
                            fragments.add( (IPackageFragment) child );
                        }
                    }
                }
            }
            byCanonicalName = new LinkedHashMap<>();
            for ( IType type : candidateTestTypes( this, fragments ) )
            {
                if ( !isInstantiable( type ) )
                {
                    continue;
                }
                for ( String method : enabledTestsOf( type ) )
                {
                    IType declaring = declaringType( type, method );
                    String canonical = ( declaring == null ? type : declaring ).getFullyQualifiedName() + "." + method;
                    byCanonicalName.computeIfAbsent( canonical, k -> new ArrayList<>() )
                            .add( new TestRef( type.getFullyQualifiedName(), method ) );
                }
            }
            return byCanonicalName;
        }

        /** Every source subtype of the types, in the project and the projects it requires. */
        Set<IType> subtypesOf( List<IType> types ) throws JavaModelException
        {
            Set<IType> result = new HashSet<>();
            ITypeHierarchy hierarchy = null;
            for ( IType type : types )
            {
                if ( Flags.isFinal( type.getFlags() ) )
                {
                    continue;
                }
                if ( hierarchy == null )
                {
                    hierarchy = sourceHierarchy();
                }
                result.addAll( Arrays.asList( hierarchy.getAllSubtypes( type ) ) );
            }
            return result;
        }

        private ITypeHierarchy sourceHierarchy() throws JavaModelException
        {
            IRegion region = JavaCore.newRegion();
            for ( IJavaProject project : projectAndRequired( javaProject ) )
            {
                for ( IPackageFragmentRoot root : project.getPackageFragmentRoots() )
                {
                    if ( root.getKind() == IPackageFragmentRoot.K_SOURCE && root.getJavaProject().equals( project ) )
                    {
                        region.add( root );
                    }
                }
            }
            return javaProject.newTypeHierarchy( region, null );
        }

        /** A source class TestNG can instantiate: not abstract, an interface, anonymous or local. */
        static boolean isInstantiable( IType type ) throws JavaModelException
        {
            return type.exists() && !type.isBinary() && type.isClass() && !type.isAnonymous() && !type.isLocal()
                    && !Flags.isAbstract( type.getFlags() );
        }
    }

    /**
     * What the TestNG {@code @Test} annotations of one class declare: the class-level
     * {@code groups}/{@code dependsOnMethods}/{@code dependsOnGroups}, and the method-level
     * ones by method name.
     */
    static final class TestClassInfo
    {
        final String name;
        final boolean concrete;
        /** Whether the class itself carries {@code @Test}, which makes its public methods tests. */
        boolean classTest;
        final Set<String> groups = new LinkedHashSet<>();
        final List<String> dependsOnMethods = new ArrayList<>();
        final List<String> dependsOnGroups = new ArrayList<>();
        /** Every method carrying {@code @Test}, by name, with what that annotation declares. */
        final Map<String, TestMethodInfo> methods = new LinkedHashMap<>();

        TestClassInfo( String name, boolean concrete )
        {
            this.name = name;
            this.concrete = concrete;
        }

        boolean declaresGroups()
        {
            return !groups.isEmpty() || methods.values().stream().anyMatch( m -> !m.groups.isEmpty() );
        }
    }

    static final class TestMethodInfo
    {
        final Set<String> groups = new LinkedHashSet<>();
        final List<String> dependsOnMethods = new ArrayList<>();
        final List<String> dependsOnGroups = new ArrayList<>();
    }

    /**
     * Class binary name to what its TestNG annotations declare, for every class across the
     * project and the projects it requires whose source says {@code groups} or
     * {@code dependsOn} - upstream's {@code DependencyInfo}, read from the AST with bindings
     * so that a constant used as a group name resolves to its value.
     */
    Map<String, TestClassInfo> buildDependencyIndex( IJavaProject javaProject ) throws CoreException
    {
        Map<String, TestClassInfo> result = new LinkedHashMap<>();
        for ( IJavaProject project : projectAndRequired( javaProject ) )
        {
            List<ICompilationUnit> units = new ArrayList<>();
            for ( IPackageFragmentRoot root : project.getPackageFragmentRoots() )
            {
                if ( root.getKind() != IPackageFragmentRoot.K_SOURCE || !root.getJavaProject().equals( project ) )
                {
                    continue;
                }
                for ( var child : root.getChildren() )
                {
                    for ( ICompilationUnit unit : ( (IPackageFragment) child ).getCompilationUnits() )
                    {
                        // Cheap pre-filter: a unit that says neither declares no group or dependency.
                        String source = unit.getSource();
                        if ( source != null && ( source.contains( "groups" ) || source.contains( "dependsOn" ) ) )
                        {
                            units.add( unit );
                        }
                    }
                }
            }
            if ( units.isEmpty() )
            {
                continue;
            }
            ASTParser parser = ASTParser.newParser( AST.getJLSLatest() );
            parser.setProject( project );
            parser.setResolveBindings( true );
            parser.createASTs( units.toArray( ICompilationUnit[]::new ), new String[0], new ASTRequestor()
            {
                @Override
                public void acceptAST( ICompilationUnit source, CompilationUnit ast )
                {
                    ast.accept( new TestAnnotationCollector( result ) );
                }
            }, null );
        }
        return result;
    }

    private static List<IJavaProject> projectAndRequired( IJavaProject javaProject ) throws JavaModelException
    {
        List<IJavaProject> projects = new ArrayList<>();
        projects.add( javaProject );
        var model = JavaCore.create( ResourcesPlugin.getWorkspace().getRoot() );
        for ( String required : javaProject.getRequiredProjectNames() )
        {
            IJavaProject p = model.getJavaProject( required );
            if ( p != null && p.exists() && p.getProject().isOpen() )
            {
                projects.add( p );
            }
        }
        return projects;
    }

    /** Collects the attributes of TestNG {@code @Test} annotations, class by class. */
    private static final class TestAnnotationCollector extends ASTVisitor
    {
        private final Map<String, TestClassInfo> result;

        TestAnnotationCollector( Map<String, TestClassInfo> result )
        {
            this.result = result;
        }

        @Override
        public boolean visit( TypeDeclaration type )
        {
            if ( type.isInterface() )
            {
                return true;
            }
            String className = binaryName( type );
            if ( className == null )
            {
                return true;
            }
            TestClassInfo info = new TestClassInfo( className, !Modifier.isAbstract( type.getModifiers() ) );
            Annotation classTest = testAnnotation( type.modifiers() );
            if ( classTest != null )
            {
                info.classTest = true;
                read( classTest, info.groups, info.dependsOnMethods, info.dependsOnGroups );
            }
            for ( MethodDeclaration method : type.getMethods() )
            {
                String name = method.getName().getIdentifier();
                Annotation methodTest = testAnnotation( method.modifiers() );
                if ( methodTest != null )
                {
                    TestMethodInfo m = info.methods.computeIfAbsent( name, k -> new TestMethodInfo() );
                    read( methodTest, m.groups, m.dependsOnMethods, m.dependsOnGroups );
                }
            }
            result.put( className, info );
            return true;
        }

        private static Annotation testAnnotation( List<?> modifiers )
        {
            for ( Object modifier : modifiers )
            {
                if ( modifier instanceof Annotation annotation && isTestNGTest( annotation ) )
                {
                    return annotation;
                }
            }
            return null;
        }

        private static void read( Annotation annotation, Set<String> groups, List<String> dependsOnMethods,
                List<String> dependsOnGroups )
        {
            if ( !( annotation instanceof NormalAnnotation normal ) )
            {
                return;
            }
            for ( Object o : normal.values() )
            {
                MemberValuePair pair = (MemberValuePair) o;
                switch ( pair.getName().getIdentifier() )
                {
                    case "groups" -> groups.addAll( values( pair.getValue() ) );
                    case "dependsOnGroups" -> dependsOnGroups.addAll( values( pair.getValue() ) );
                    case "dependsOnMethods" -> dependsOnMethods.addAll( values( pair.getValue() ) );
                    default -> { }
                }
            }
        }

        /**
         * The resolved annotation type when bindings resolve; otherwise upstream's own test,
         * a type name of {@code Test} or ending in {@code .Test}.
         */
        private static boolean isTestNGTest( Annotation node )
        {
            IAnnotationBinding binding = node.resolveAnnotationBinding();
            if ( binding != null && binding.getAnnotationType() != null )
            {
                return TESTNG_TEST_ANNOTATION.equals( binding.getAnnotationType().getQualifiedName() );
            }
            String name = node.getTypeName().getFullyQualifiedName();
            return "Test".equals( name ) || name.endsWith( ".Test" );
        }

        /**
         * The values of a string or string-array member, exactly as written: TestNG does not
         * split them, so {@code groups = "a, b"} is the one group {@code "a, b"}.
         */
        private static List<String> values( Expression value )
        {
            List<String> values = new ArrayList<>();
            if ( value instanceof ArrayInitializer array )
            {
                for ( Object e : array.expressions() )
                {
                    addConstant( values, (Expression) e );
                }
            }
            else
            {
                addConstant( values, value );
            }
            return values;
        }

        private static void addConstant( List<String> values, Expression e )
        {
            if ( e instanceof StringLiteral literal )
            {
                values.add( literal.getLiteralValue() );
                return;
            }
            Object constant = e.resolveConstantExpressionValue();
            if ( constant instanceof String s )
            {
                values.add( s );
            }
        }

        /** The name TestNG loads the class by, {@code $} for nested classes as JDT's {@code IType} spells it. */
        private static String binaryName( TypeDeclaration type )
        {
            ITypeBinding binding = type.resolveBinding();
            if ( binding != null && binding.getBinaryName() != null )
            {
                return binding.getBinaryName();
            }
            if ( type.isLocalTypeDeclaration() )
            {
                return null;
            }
            StringBuilder name = new StringBuilder( type.getName().getIdentifier() );
            ASTNode n = type.getParent();
            for ( ; n instanceof AbstractTypeDeclaration outer; n = n.getParent() )
            {
                name.insert( 0, outer.getName().getIdentifier() + "$" );
            }
            if ( n instanceof CompilationUnit cu && cu.getPackage() != null )
            {
                name.insert( 0, cu.getPackage().getName().getFullyQualifiedName() + "." );
            }
            return name.toString();
        }
    }

    // --- plumbing ---

    private static boolean notBlank( String s )
    {
        return s != null && !s.isBlank();
    }

    /** A request refused before anything was saved, carrying the diagnostic to return. */
    static final class Rejected extends Exception
    {
        private static final long serialVersionUID = 1L;

        final transient Diagnostic diagnostic;

        Rejected( Diagnostic diagnostic )
        {
            super( diagnostic.message(), null, false, false );
            this.diagnostic = diagnostic;
        }
    }
}
