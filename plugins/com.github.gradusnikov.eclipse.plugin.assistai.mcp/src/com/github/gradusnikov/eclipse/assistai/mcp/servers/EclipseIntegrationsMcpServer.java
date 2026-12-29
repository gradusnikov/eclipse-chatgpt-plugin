package com.github.gradusnikov.eclipse.assistai.mcp.servers;

import java.util.Base64;
import java.util.List;
import java.util.Optional;

import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.results.CallHierarchyResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ClassOutlineResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.CompilationProblemsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ConsoleOutputResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DeadCodeResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogClearResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogMarkResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogStatusResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.FileListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ImportSuggestionsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.JarExportResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.JavaDocResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LintFilesResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.MarkdownOutlineResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.MavenBuildResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.MavenDependenciesResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.MavenProjectListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.MethodMetricsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.MethodSearchResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.MethodSourceResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.OpenFileResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.OpenProjectResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.PackageSummaryResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ProblemMarkResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ProjectLayoutResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ProjectLifecycleResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ProjectListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ProjectPropertiesResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.QuickFixResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ReferencesResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.SearchReplaceResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.SearchResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestClassesResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestNGTestsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunListResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TypeHierarchyResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TypeResolutionResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TypeSearchResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.WorkspaceBuildResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.WorkspaceOverviewResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.services.CodeAnalysisService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.CodeDiscoveryService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.CodeEditingService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.CodeMetricsService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.ConsoleService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.EditorService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.ErrorLogService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.JarExportService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.MarkdownService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.JavaDocService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.MavenService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.OutlineService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.ProjectService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.ResourceService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.SearchService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TestNGLaunchService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TestNGRunService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TestRunHistoryService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.UnitTestService;
import com.github.gradusnikov.eclipse.assistai.mcp.services.WorkspaceBuildService;
import com.github.gradusnikov.eclipse.assistai.resources.ResourceReadResult;
import com.github.gradusnikov.eclipse.assistai.tools.Javadocs;

import io.modelcontextprotocol.spec.McpSchema;
import jakarta.inject.Inject;

@Creatable
@McpServer( name = "eclipse-ide" )
public class EclipseIntegrationsMcpServer
{
    @Inject
    private JavaDocService      javaDocService;

    @Inject
    private ProjectService      projectService;

    @Inject
    private CodeAnalysisService codeAnalysisService;

    @Inject
    private ResourceService     resourceService;

    @Inject
    private SearchService       searchService;

    @Inject
    private EditorService       editorService;

    @Inject
    private ConsoleService      consoleService;

    @Inject
    private ErrorLogService     errorLogService;

    @Inject
    private CodeEditingService  codeEditingService;

    @Inject
    private UnitTestService     unitTestService;

    @Inject
    private TestRunHistoryService testRunHistoryService;

    @Inject
    private TestNGRunService    testNGRunService;

    @Inject
    private TestNGLaunchService testNGLaunchService;

    @Inject
    private MavenService        mavenService;

    @Inject
    private WorkspaceBuildService workspaceBuildService;

    @Inject
    private JarExportService    jarExportService;

    @Inject
    private OutlineService      outlineService;

    @Inject
    private MarkdownService     markdownService;

    @Inject
    private CodeDiscoveryService codeDiscoveryService;

    @Inject
    private CodeMetricsService  codeMetricsService;


    @Tool( name = "formatCode", description = "Formats code according to the current Eclipse formatter settings.", type = "object" )
    public String formatCode( @ToolParam( name = "code", description = "The code to be formatted", required = true )
    String code, @ToolParam( name = "projectName", description = "Optional project name to use project-specific formatter settings", required = false )
    String projectName )
    {
        return codeEditingService.formatCode( code, projectName );
    }

    @Tool( name = "getJavaDoc", description = "Renders the Javadoc of a Java type and of the members it declares as Markdown, the way the IDE's hover does: "
            + "an undocumented override reports its supertype's text with javadocInherited=true, and {@inheritDoc} is expanded. "
            + "javadoc is the type's own comment (null when it has none); members lists each field, method and member type with its declaration as label. "
            + "memberName restricts members to one name - every overload of a method. "
            + "A member type of class A in package x.y is named x.y.A.B, and a type name must match its compilation unit name to be found. "
            + "status separates OK, NO_JAVADOC (the type exists and nothing in it is documented - read the source instead), MEMBER_NOT_FOUND "
            + "and TYPE_NOT_FOUND (no open project resolves the name - fix it). projectName says which project answered.",
            type = "object", outputType = JavaDocResponse.class )
    public JavaDocResponse getJavaDoc(
            @ToolParam( name = "fullyQualifiedName", description = "A fully qualified name of the compilation unit", required = true )
            String fullyQualifiedClassName,
            @ToolParam( name = "memberName", description = "A field, method or member type name to document instead of every member (e.g. 'save')", required = false )
            String memberName,
            @ToolParam( name = "javadoc", description = "FULL (default): each whole comment as Markdown, with parameters, return and exceptions; SUMMARY: the first sentence only", required = false )
            String javadoc )
    {
        return javaDocService.getJavaDoc( fullyQualifiedClassName, memberName, Javadocs.Detail.parse( javadoc, Javadocs.Detail.FULL ) );
    }

    @Tool( name = "getSource", description = "Get source for a workspace or referenced-library class. Prefers original/attached source and decompiles binary classes when source is unavailable. "
            + "origin says which of the three it is: only WORKSPACE_SOURCE can be edited, and version.modificationStamp is the token an edit passes as expectedModificationStamp.",
            type = "object", outputType = ResourceReadResult.class )
    public ResourceReadResult getSource(
            @ToolParam( name = "fullyQualifiedClassName", description = "A fully qualified class name of the Java class", required = true )
            String fullyQualifiedClassName,
            @ToolParam( name = "startLine", type = "integer", description = "1-based first line to return; omit for the beginning of the file", required = false )
            String startLine,
            @ToolParam( name = "endLine", type = "integer", description = "1-based last line to return, inclusive; omit for the end of the file", required = false )
            String endLine )
    {
        return javaDocService.getSourceWithResource( fullyQualifiedClassName,
                parseLine( startLine ), parseLine( endLine ) );
    }

    /** A line-number argument arrives as text; anything that is not a number means "unbounded". */
    private static int parseLine( String value )
    {
        try
        {
            return value == null || value.isBlank() ? 0 : Integer.parseInt( value.trim() );
        }
        catch ( NumberFormatException e )
        {
            return 0;
        }
    }

    @Tool( name = "explainTypeResolution", description = "Explains how a Java type resolves on one Eclipse project's classpath: which classpath root and entry supplied it, "
            + "whether that root is a workspace folder or an external archive, whether source is attached, and where its class file is. "
            + "sourceOrigin is the same enum getSource and readProjectResource report - WORKSPACE_SOURCE, ATTACHED_SOURCE or DECOMPILED_CLASS - and says what getSource would return. "
            + "A type whose source is in the workspace also reports projectName and a project-relative filePath the reading and editing tools take; "
            + "a type from a JAR reports neither, even when the JAR is inside a project. "
            + "status separates a type that is not on the classpath from a project name that does not exist.",
            type = "object", outputType = TypeResolutionResponse.class )
    public TypeResolutionResponse explainTypeResolution(
            @ToolParam( name = "projectName", description = "The exact open Eclipse Java project name", required = true ) String projectName,
            @ToolParam( name = "fullyQualifiedClassName", description = "The fully qualified Java type name", required = true ) String fullyQualifiedClassName )
    {
        return javaDocService.explainTypeResolution( projectName, fullyQualifiedClassName );
    }

    @Tool( name = "getClassOutline", description = "Returns the outline of a Java class: its declaration plus fields, method signatures (no bodies) and inner types, "
            + "each with the first sentence of its Javadoc, so the outline says what the members do and not only how they are called. "
            + "Every entry carries a 1-based startLine and endLine, so one member can be read with readProjectResource(projectName, filePath, startLine, endLine) "
            + "instead of fetching the whole file. Much cheaper than getSource; use this first, then getMethodSource or readProjectResource for the member you want. "
            + "javadoc=FULL renders each member's whole comment as Markdown and NONE leaves documentation out; a method with no comment of its own reports "
            + "its supertype's text with javadocInherited=true. The type may be a library class: with attached source the outline reads that, and without it "
            + "the class is decompiled. sourceOrigin says which (WORKSPACE_SOURCE, ATTACHED_SOURCE or DECOMPILED_CLASS); for a library class projectName and "
            + "filePath are null and its members are read with getMethodSource or getFilteredSource by class name instead. "
            + "status reports TYPE_NOT_FOUND, NO_SOURCE (a class that could not be decompiled either) or ACCESS_DENIED rather than an empty outline.",
            type = "object", outputType = ClassOutlineResponse.class )
    public ClassOutlineResponse getClassOutline(
            @ToolParam( name = "fullyQualifiedClassName", description = "A fully qualified class name (e.g. 'com.example.MyClass')", required = true )
            String fullyQualifiedClassName,
            @ToolParam( name = "includeFields", type = "boolean", description = "Whether to include field declarations (default: true)", required = false )
            String includeFields,
            @ToolParam( name = "javadoc", description = "How much of each member's Javadoc to include: SUMMARY (default) is the first sentence, FULL the whole comment as Markdown, NONE leaves it out", required = false )
            String javadoc )
    {
        boolean fields = Optional.ofNullable( includeFields ).map( Boolean::parseBoolean ).orElse( true );
        return codeAnalysisService.getClassOutline( fullyQualifiedClassName, fields, Javadocs.Detail.parse( javadoc, Javadocs.Detail.SUMMARY ) );
    }

    @Tool( name = "getMethodSource", description = "Returns the source of specific method(s) of one class. Accepts comma-separated method names to retrieve several in one call. "
            + "Each method comes back as exact source with its own 1-based range, so its lines can be passed straight to the editing tools; "
            + "a requested name that matches nothing is listed in notFound rather than mentioned in a comment. "
            + "version.modificationStamp is the token an edit passes as expectedModificationStamp. Use after getClassOutline to read only the methods you need. "
            + "Works for library classes too, from attached source or a decompilation: sourceOrigin says which, and only WORKSPACE_SOURCE can be edited.",
            type = "object", outputType = MethodSourceResponse.class )
    public MethodSourceResponse getMethodSource(
            @ToolParam( name = "fullyQualifiedClassName", description = "A fully qualified class name (e.g. 'com.example.MyClass')", required = true )
            String fullyQualifiedClassName,
            @ToolParam( name = "methodNames", description = "Comma-separated method names to retrieve (e.g. 'findById,save,delete')", required = true )
            String methodNames,
            @ToolParam( name = "methodSignature", description = "Optional parameter type hint to disambiguate overloaded methods (e.g. 'String')", required = false )
            String methodSignature, @ToolParam( name = "includeJavadoc", type = "boolean", description = "Whether to include Javadoc comments (default: true)", required = false )
            String includeJavadoc )
    {
        boolean javadoc = Optional.ofNullable( includeJavadoc ).map( Boolean::parseBoolean ).orElse( true );
        return outlineService.getMethodSource( fullyQualifiedClassName, methodNames, methodSignature, javadoc );
    }

    @Tool( name = "getFilteredSource", description = "Returns one class's source with the import block and the bodies of the methods you did not ask for left out. "
            + "The content is exact - no line-number prefixes and no '// ... collapsed' comments - and every omission is a range in omittedRanges, "
            + "so a caller that wants one back reads it with readProjectResource(projectName, filePath, startLine, endLine). "
            + "status is PARTIAL whenever anything was omitted. Works for library classes too - from attached source or a decompilation, with origin saying "
            + "which - so a large library class can be read with only the methods of interest expanded instead of whole through getSource.",
            type = "object", outputType = ResourceReadResult.class )
    public ResourceReadResult getFilteredSource(
            @ToolParam( name = "fullyQualifiedClassName", description = "A fully qualified class name (e.g. 'com.example.MyClass')", required = true )
            String fullyQualifiedClassName,
            @ToolParam( name = "excludeImports", type = "boolean", description = "Whether to collapse the import block (default: true)", required = false )
            String excludeImports,
            @ToolParam( name = "methodNames", description = "Comma-separated method names to fully expand. Methods not listed are collapsed to signatures. If omitted, all methods are expanded.", required = false )
            String methodNames )
    {
        boolean noImports = Optional.ofNullable( excludeImports ).map( Boolean::parseBoolean ).orElse( true );
        return outlineService.getFilteredSource( fullyQualifiedClassName, noImports, methodNames );
    }

    @Tool( name = "getProjectProperties", description = "Gets how a project is configured: its nature ids, the build descriptors in its root, and for a Java project its "
            + "compiler compliance level, output location and source folders. sourceFolders is the answer to 'where may a new class go?' and, like outputLocation, is "
            + "project-relative - the form the reading and editing tools take. status separates a name that does not exist (fix the name; listProjects has the real ones) "
            + "from a project that is closed (call openProject on its directory).",
            type = "object", outputType = ProjectPropertiesResponse.class )
    public ProjectPropertiesResponse getProjectProperties( @ToolParam( name = "projectName", description = "The name of the project to analyze", required = true )
    String projectName )
    {
        return projectService.getProjectProperties( projectName );
    }

    @Tool( name = "getProjectLayout", description = "Gets the file and folder tree of a project as nested nodes. Every node carries the project-relative filePath the reading and "
            + "editing tools take, and a folder reports childCount even when the walk stopped at it - so 'is there more under here?' is answerable. "
            + "truncated says whether maxDepth cut the listing short, and excludedCount how many entries .aiignore kept out. "
            + "For large projects use scopePath to limit to a subdirectory and/or maxDepth to limit tree depth.",
            type = "object", outputType = ProjectLayoutResponse.class )
    public ProjectLayoutResponse getProjectLayout( @ToolParam( name = "projectName", description = "The name of the project to analyze", required = true )
    String projectName,
            @ToolParam( name = "scopePath", description = "Optional path relative to the project root to limit the listing (e.g., 'src/main/java/com/example'). If omitted, shows the entire project.", required = false )
            String scopePath,
            @ToolParam( name = "maxDepth", type = "integer", description = "Optional maximum depth of the directory tree to display (e.g., 3 for 3 levels deep). If omitted, shows all levels.", required = false )
            String maxDepth )
    {
        Integer depth = Optional.ofNullable( maxDepth ).map( Integer::parseInt ).orElse( null );
        return projectService.getProjectLayout( projectName, scopePath, depth );
    }

    @Tool( name = "getMethodCallHierarchy", longExecution = true, description = "Finds the callers of a method, and what that method calls, to understand how it is used. "
            + "Each node reports projectName, filePath and a 1-based lineNumber - the same location triple findReferences returns - so a caller can be opened "
            + "without a follow-up search. depth is a field: 1 is a direct caller, 2 a caller of one of those. status distinguishes an unknown type from an unknown method.",
            type = "object", outputType = CallHierarchyResponse.class )
    public CallHierarchyResponse getMethodCallHierarchy(
            @ToolParam( name = "fullyQualifiedClassName", description = "The fully qualified name of the class containing the method", required = true )
            String fullyQualifiedClassName, @ToolParam( name = "methodName", description = "The name of the method to analyze", required = true )
            String methodName,
            @ToolParam( name = "methodSignature", description = "The signature of the method (optional, required if method is overloaded)", required = false )
            String methodSignature,
            @ToolParam( name = "maxDepth", type = "integer", description = "Maximum depth of the call hierarchy to retrieve (default: 3)", required = false )
            String maxDepth )
    {
        return codeAnalysisService.getMethodCallHierarchy( fullyQualifiedClassName, methodName, methodSignature,
                Optional.ofNullable( maxDepth ).map( Integer::parseInt ).orElse( 0 ) );
    }

    @Tool( name = "findDeadCode", longExecution = true, description = "Finds methods of ONE class that have no references anywhere in the workspace and are not recognizable entry points - "
            + "the check to run before deleting code, or to answer 'is anything in this class unused?'. Scoped to a single class on purpose: the reference search runs once per method, "
            + "so one class is fast while a whole project is not. "
            + "IMPORTANT: these are HEURISTIC CANDIDATES, not proof of dead code. The reference count is exact, but a method reported here can still be used through "
            + "reflection, dependency injection, serialization, a public API consumed outside the workspace, or a non-Java caller (JSP, Spring/XML config, scripting) - "
            + "none of which this search sees. Present the result as 'candidates to review', never as 'confirmed unused'. "
            + "Entry points are excluded before reporting: main(String[]), constructors, methods annotated with standard test/lifecycle/DI/web annotations "
            + "(@Test, @BeforeEach, @Inject, @PostConstruct, @Override, @Bean, @GetMapping, ...), and overrides of a supertype or interface method. "
            + "Each candidate reports projectName, filePath and a 1-based lineNumber - the same location triple findReferences returns - so it can be opened without a follow-up search. "
            + "status is TYPE_NOT_FOUND when no open project resolves the class name.",
            type = "object", outputType = DeadCodeResponse.class )
    public DeadCodeResponse findDeadCode(
            @ToolParam( name = "fullyQualifiedClassName", description = "The fully qualified name of the class whose methods to check (e.g. 'com.example.MyClass')", required = true )
            String fullyQualifiedClassName,
            @ToolParam( name = "maxResults", type = "integer", description = "Maximum number of candidates to list (default: 50). totalCandidates reports how many matched before truncation.", required = false )
            String maxResults )
    {
        return codeMetricsService.findDeadCode( fullyQualifiedClassName,
                Optional.ofNullable( maxResults ).map( Integer::parseInt ).orElse( null ) );
    }

    @Tool( name = "getMethodMetrics", longExecution = true, description = "Measures how connected each method of ONE class is: fanIn (how many distinct methods call it) and fanOut "
            + "(how many distinct methods it calls), counted one level deep from the live JDT call hierarchy. Scoped to a single class on purpose: the call hierarchy is built once per "
            + "method, so one class is fast while a whole project is not. A high fanIn marks a method much of the project depends on; a high fanOut marks one that coordinates many others "
            + "- both are where a refactoring has to be careful. Use minFanIn/minFanOut to keep only the hubs; the result is sorted with the most connected methods first. "
            + "Each method reports projectName, filePath and a 1-based lineNumber so it can be opened directly. status is TYPE_NOT_FOUND when no open project resolves the class name.",
            type = "object", outputType = MethodMetricsResponse.class )
    public MethodMetricsResponse getMethodMetrics(
            @ToolParam( name = "fullyQualifiedClassName", description = "The fully qualified name of the class whose methods to measure (e.g. 'com.example.MyClass')", required = true )
            String fullyQualifiedClassName,
            @ToolParam( name = "minFanOut", type = "integer", description = "Only report methods whose fanOut (distinct callees) is at least this (default: 0 = no floor)", required = false )
            String minFanOut,
            @ToolParam( name = "minFanIn", type = "integer", description = "Only report methods whose fanIn (distinct callers) is at least this (default: 0 = no floor)", required = false )
            String minFanIn,
            @ToolParam( name = "maxResults", type = "integer", description = "Maximum number of methods to list, highest total connectivity first (default: 50)", required = false )
            String maxResults )
    {
        return codeMetricsService.getMethodMetrics( fullyQualifiedClassName,
                Optional.ofNullable( minFanOut ).map( Integer::parseInt ).orElse( null ),
                Optional.ofNullable( minFanIn ).map( Integer::parseInt ).orElse( null ),
                Optional.ofNullable( maxResults ).map( Integer::parseInt ).orElse( null ) );
    }

    @Tool( name = "getCompilationErrors", description = "Retrieves compilation errors and problems from the current workspace, a specific project, or one folder or file within it. "
            + "Reads existing markers without refreshing or building; use buildWorkspace to compile saved changes first. "
            + "Reports errorCount/warningCount for everything that matched, before any truncation, so 'are there errors?' is answerable "
            + "even from a shortened listing. Each problem carries its markerId and quick-fix indices for executeQuickFix. "
            + "sinceMark=true reports only problems not covered by the last markProblems baseline, identified by project, file path, severity, message and problem id with multiplicity: "
            + "a line that moved or a marker a build recreated stays known, and a problem known at the mark, fixed and later reintroduced is still known until a new markProblems call. "
            + "With no baseline, sinceMark=true reports everything and sinceMark is false. totalProblems, the severity counts, files and truncated then describe the new problems only, "
            + "while knownProblems is how many pre-existing problems the baseline suppressed, counted before maxResults.",
            type = "object", outputType = CompilationProblemsResponse.class )
    public CompilationProblemsResponse getCompilationErrors(
            @ToolParam( name = "projectName", description = "The name of the specific project to check (optional, leave empty for all projects)", required = false )
            String projectName,
            @ToolParam( name = "resourcePath", description = "Project-relative path of a folder or file to restrict the report to, e.g. 'src/com/example' or 'src/com/example/Foo.java' (optional, requires projectName)", required = false )
            String resourcePath,
            @ToolParam( name = "severity", description = "Filter by severity level: 'ERROR', 'WARNING', 'INFO' or 'ALL' (default)", required = false )
            String severity, @ToolParam( name = "maxResults", type = "integer", description = "Maximum number of problems to return (default: 50)", required = false )
            String maxResults,
            @ToolParam( name = "sinceMark", type = "boolean", description = "If true, report only problems not covered by the last markProblems baseline (default: false). With no baseline set, every problem is reported", required = false )
            String sinceMark )
    {
        return codeAnalysisService.getCompilationErrors( projectName, resourcePath, severity,
                Optional.ofNullable( maxResults ).map( Integer::parseInt ).orElse( 0 ),
                Optional.ofNullable( sinceMark ).map( Boolean::parseBoolean ).orElse( false ) );
    }

    @Tool( name = "lintFiles", longExecution = true, inlineWaitParam = "",
            description = "Compiles Java files in memory with the JDT compiler on their saved content, without building the project and without writing markers or changing anything on disk. "
                    + "An open editor's unsaved changes do not leak in - the saved file is what is compiled, so save the editor first to lint its changes. "
                    + "Each file is independent: a missing file, a skipped file or a timeout does not hide the other files' results. "
                    + "JDT task markers (TODO, FIXME, XXX) are not compiler problems and are not reported. "
                    + "minSeverity keeps problems at or above the floor: ERROR, WARNING (default) or INFO; invalid values fail the call with VALIDATION_ERROR. "
                    + "JDT omits unused-import warnings in a file that has a mandatory error, so a broken file can report fewer optional warnings than a build. "
                    + "Per file, problems are sorted by line then column; maxProblemsPerFile truncates the listing (default 50, capped at 500) and sets truncated. "
                    + "totalProblems, errorCount, warningCount and infoCount count every problem that passed minSeverity before truncation, so 'are there errors?' stays answerable. "
                    + "timeout is the whole call's deadline in seconds (default 30); files not reached, or still compiling when it passes, report analyzed=false and timedOut=true, and complete is true only when every requested file has analyzed=true. "
                    + "A path outside the project, a non-Java file, a non-Java project or an unreadable file is skipped per file with skippedReason (PATH_OUTSIDE_PROJECT, NOT_JAVA_FILE, NOT_IN_JAVA_PROJECT, UNREADABLE_FILE, FILE_NOT_FOUND). "
                    + "An unknown project (PROJECT_NOT_FOUND), a closed project (RESOURCE_NOT_ACCESSIBLE) and invalid arguments (VALIDATION_ERROR) are call-level diagnostics with empty files. "
                    + "Lint problems carry no marker id and no quick fixes; as a long-running tool it is tracked as an operation, so getOperationStatus polls it, and cancelOperation cancels it (stopping the compile and discarding its working copies, with no result returned) - only deadline expiry reports unfinished files as timedOut=true.",
            type = "object", outputType = LintFilesResponse.class )
    public LintFilesResponse lintFiles(
            @ToolParam( name = "projectName", description = "The exact Eclipse project name (use listProjects to find it)", required = true )
            String projectName,
            @ToolParam( name = "paths", description = "Comma-separated project-relative paths of the Java files to lint (e.g. 'src/com/example/A.java,src/com/example/B.java')", required = true )
            String paths,
            @ToolParam( name = "minSeverity", description = "Lowest severity to report: 'ERROR', 'WARNING' (default) or 'INFO'; invalid values return VALIDATION_ERROR", required = false )
            String minSeverity,
            @ToolParam( name = "maxProblemsPerFile", type = "integer", description = "Maximum problems listed per file (default: 50, capped at 500); totals count before truncation", required = false )
            String maxProblemsPerFile,
            @ToolParam( name = "timeout", type = "integer", description = "Whole-call deadline in seconds (default: 30); files unfinished when it passes report timedOut=true, and 0 times out immediately", required = false )
            String timeout )
    {
        return codeAnalysisService.lintFiles( projectName, paths, minSeverity, maxProblemsPerFile, timeout );
    }

    @Tool( name = "markProblems", description = "Marks the current problem markers of the whole workspace in memory as a baseline for this Eclipse session: when the mark was taken and how many problems it holds of each severity. "
            + "A later getCompilationErrors(sinceMark=true) reports only problems the baseline does not cover. "
            + "A problem is identified by its project, file path, severity, message and JDT problem id, with multiplicity: a moved line or a marker a build recreated stays known, "
            + "and a problem known at the mark, fixed and later reintroduced is still known until a new markProblems call. "
            + "The mark is workspace-wide, lives for this Eclipse session and is replaced by each markProblems call.",
            type = "object", outputType = ProblemMarkResponse.class )
    public ProblemMarkResponse markProblems()
    {
        return codeAnalysisService.markProblems();
    }

    @Tool( name = "readProjectResource", description = "Read the content of a text resource from a specified project. "
            + "Returns the exact source text with no fence or line-number prefixes: the line the content starts at is returnedRange.startLine. "
            + "version.modificationStamp is the token to pass back as expectedModificationStamp when editing, so a write is rejected if the file "
            + "changed since the read. Supports line ranges and collapsing Java imports, which are reported in omittedRanges.",
            type = "object", outputType = ResourceReadResult.class )
    public ResourceReadResult readProjectResource( @ToolParam( name = "projectName", description = "The name of the project containing the resource", required = true )
    String projectName, @ToolParam( name = "resourcePath", description = "The path to the resource relative to the project root", required = true )
    String resourcePath,
            @ToolParam( name = "startLine", type = "integer", description = "Optional 1-based start line to read from. If omitted, reads from the beginning.", required = false )
            String startLine,
            @ToolParam( name = "endLine", type = "integer", description = "Optional 1-based end line to read to (inclusive). If omitted, reads to the end.", required = false )
            String endLine,
            @ToolParam( name = "excludeImports", type = "boolean", description = "If true, omits a Java import block to save tokens. The omitted lines are reported in omittedRanges. Default: false", required = false )
            String excludeImports )
    {
        int start = Optional.ofNullable( startLine ).map( Integer::parseInt ).orElse( 0 );
        int end = Optional.ofNullable( endLine ).map( Integer::parseInt ).orElse( 0 );
        boolean noImports = Optional.ofNullable( excludeImports ).map( Boolean::parseBoolean ).orElse( false );
        return resourceService.readResource( projectName, resourcePath, start, end, noImports );
    }

    @Tool( name = "readImageResource", description = "Reads a raster image from an Eclipse workspace project and returns it as MCP image content. Supported extensions: png, jpg, jpeg, gif, bmp, tif, tiff and ico. Maximum size: 20 MiB.", type = "object" )
    public McpSchema.ImageContent readImageResource(
            @ToolParam( name = "projectName", description = "The name of the project containing the image", required = true )
            String projectName, @ToolParam( name = "resourcePath", description = "The image path relative to the project root", required = true )
            String resourcePath )
    {
        ResourceService.ImageResource image = resourceService.readImageResource( projectName, resourcePath );
        String data = Base64.getEncoder().encodeToString( image.data() );
        var annotations = McpSchema.Annotations.builder().audience( List.of( McpSchema.Role.ASSISTANT ) ).build();
        return new McpSchema.ImageContent( annotations, data, image.mimeType(), null );
    }

    @Tool( name = "listProjects", description = "Lists the workspace projects. Each entry reports the projectName every other tool takes, "
            + "whether the project is open (a closed one cannot be read, searched or built until openProject runs), its nature ids "
            + "(org.eclipse.jdt.core.javanature for Java, org.eclipse.m2e.core.maven2Nature for Maven) and its filesystem location.",
            type = "object", outputType = ProjectListResponse.class )
    public ProjectListResponse listProjects()
    {
        return projectService.listProjects();
    }

    @Tool( name = "openProject", description = "Opens or imports a directory into the Eclipse workspace as a project. If the directory contains a .project file it is imported as-is; "
            + "if not, a description is created from the directory name. projectName is the name Eclipse assigned - taken from .project or from the directory name, and not "
            + "necessarily the last segment of directoryPath - and it is the argument every other tool takes next. status says which of three things happened: IMPORTED "
            + "(the workspace did not have it), OPENED (it had it, closed) or ALREADY_OPEN (nothing changed, which is an answer and not a failure).",
            type = "object", outputType = OpenProjectResponse.class )
    public OpenProjectResponse openProject( @ToolParam( name = "directoryPath", description = "The absolute filesystem path to the directory to open as a project" )
    String directoryPath )
    {
        return projectService.openProject( directoryPath );
    }

    @Tool( name = "closeProject", description = "Closes a project without removing it from the workspace: its files stay on disk and openProject reopens it. "
            + "status is CLOSED, ALREADY_CLOSED (it was already closed, which is an answer and not a failure) or FAILED, whose diagnostics name the reason - "
            + "PROJECT_NOT_FOUND for a name no project has. location is where the project's content lives on disk.",
            type = "object", outputType = ProjectLifecycleResponse.class )
    public ProjectLifecycleResponse closeProject( @ToolParam( name = "projectName", description = "The exact Eclipse project name (use listProjects to find it)", required = true )
    String projectName )
    {
        return projectService.closeProject( projectName );
    }

    @Tool( name = "deleteProject", confirm = "Delete project {projectName} from the workspace (delete contents: {deleteContents})?", description = "Deletes a project from the Eclipse workspace. "
            + "deleteContents (default false) is the choice the IDE's Delete dialog offers: false removes only the workspace entry and leaves the directory and every file on disk; "
            + "true deletes the directory too. A closed project can be deleted as well. status is DELETED (contents kept), DELETED_WITH_CONTENTS (directory removed) or FAILED, "
            + "whose diagnostics name the reason - PROJECT_NOT_FOUND for a name no project has. deletedContents repeats the choice, and location is the directory that was kept or removed.",
            type = "object", outputType = ProjectLifecycleResponse.class )
    public ProjectLifecycleResponse deleteProject(
            @ToolParam( name = "projectName", description = "The exact Eclipse project name (use listProjects to find it)", required = true )
            String projectName,
            @ToolParam( name = "deleteContents", type = "boolean", description = "If true, deletes the project's directory and content as well as its workspace entry. Default: false, which leaves every file on disk", required = false )
            String deleteContents )
    {
        // Every tool argument arrives as a String, so a declared Boolean parameter would
        // fail at Method.invoke with an argument type mismatch. Parse it here instead.
        boolean deleteTheContents = Optional.ofNullable( deleteContents ).map( Boolean::parseBoolean ).orElse( false );
        return projectService.deleteProject( projectName, deleteTheContents );
    }

    @Tool( name = "getCurrentlyOpenedFile", description = "Gets the file the user currently has open in the Eclipse editor, with its exact content. "
            + "projectName and filePath are what the reading and editing tools take, and version.modificationStamp is the token an edit passes as "
            + "expectedModificationStamp. status is FAILED when no workspace file is open - a state of the workbench, not an error.",
            type = "object", outputType = ResourceReadResult.class )
    public ResourceReadResult getCurrentlyOpenedFile()
    {
        return editorService.readCurrentlyOpenedFile();
    }

    @Tool( name = "getEditorSelection", description = "Gets the text the user has selected in the active editor, as a range read of the open file. "
            + "returnedRange gives the exact 1-based start and end line and column of the selection, and totalLines the size of the whole file. "
            + "Nothing selected is an OK result with a zero-width range and empty content; status is FAILED only when no text editor is open.",
            type = "object", outputType = ResourceReadResult.class )
    public ResourceReadResult getEditorSelection()
    {
        return editorService.readEditorSelection();
    }

    @Tool( name = "openFile", description = "Shows a project file in an editor, optionally at a 1-based line and column, and returns no content. "
            + "The MCP editor preferences decide what happens: ONLY_IF_ALREADY_OPEN never opens an editor, KEEP_AT_MOST_N counts the editors this tool opens "
            + "against its limit, and bring-to-front says whether the shown editor is activated. "
            + "status is OPENED (an editor was opened for the file), ALREADY_OPEN (an editor already showed it; the requested position is still revealed), "
            + "NOT_OPENED (no editor shows the file and the policy did not open one; visible is false) or FAILED, whose diagnostics say why. "
            + "visible says whether an editor shows the file now; lineNumber and column are echoed, null when not supplied.",
            type = "object", outputType = OpenFileResponse.class )
    public OpenFileResponse openFile(
            @ToolParam( name = "projectName", description = "The exact Eclipse project name (use listProjects to find it)", required = true )
            String projectName,
            @ToolParam( name = "filePath", description = "The path to the file relative to the project root. Do not include project name!", required = true )
            String filePath,
            @ToolParam( name = "lineNumber", type = "integer", description = "Optional 1-based line to reveal; omit to leave the position alone", required = false )
            String lineNumber,
            @ToolParam( name = "column", type = "integer", description = "Optional 1-based column on lineNumber to place the caret at (default: 1). Requires lineNumber", required = false )
            String column )
    {
        return editorService.openFile( projectName, filePath, parseOptionalInt( lineNumber ), parseOptionalInt( column ) );
    }

    @Tool( name = "getConsoleOutput", description = "Retrieves the recent output of Eclipse console(s). A console is read from its end, so returnedRange says which lines came back "
            + "out of totalLines and truncated says whether maxLines left earlier ones out - raise maxLines to reach them, a console has no line-range read. "
            + "totalConsoles says how many consoles exist, so you can tell the only console from one of several.",
            type = "object", outputType = ConsoleOutputResponse.class )
    public ConsoleOutputResponse getConsoleOutput(
            @ToolParam( name = "consoleName", description = "Name of the specific console to retrieve (optional, leave empty for all or most recent console)", required = false )
            String consoleName, @ToolParam( name = "maxLines", type = "integer", description = "Maximum number of lines to retrieve (default: 100)", required = false )
            String maxLines,
            @ToolParam( name = "includeAllConsoles", type = "boolean", description = "If true, includes output from all available consoles. Default: false", required = false )
            String includeAllConsoles )
    {
        // Every tool argument arrives as a String, so a declared Boolean parameter would
        // fail at Method.invoke with an argument type mismatch. Parse it here instead.
        boolean allConsoles = Optional.ofNullable( includeAllConsoles ).map( Boolean::parseBoolean ).orElse( false );
        return consoleService.getConsoleOutput( consoleName,
                Optional.ofNullable( maxLines ).map( Integer::parseInt ).orElse( null ), allConsoles );
    }

    @Tool( name = "getErrorLog", description = "Reads entries from the Eclipse Error Log (the workspace log file), oldest first. Each entry reports time, severity, plugin (the bundle id), "
            + "message and, unless includeStack=false, its stack. A SUBENTRY record (a child of a MultiStatus entry) is reported as an entry of its own with its own bundle, severity and code, dated by its line or its nearest enclosing entry. "
            + "The log header's numeric severities map 1=INFO, 2=WARNING, 4=ERROR and 8=CANCEL; any other number is UNKNOWN. "
            + "severity filters on ERROR, WARNING or INFO (case-insensitive); CANCEL and UNKNOWN entries appear only without a filter. "
            + "maxEntries selects the newest matching entries (default: 50, capped at 500); totalEntries is everything in the file and matchedEntries is everything "
            + "that passed the filter and mark before maxEntries cut the list, so a truncated listing still says how much there is. "
            + "sinceMark=true returns only entries written after the last markErrorLog call; with no mark yet every entry is returned. "
            + "A mark is discarded on every read of the log (getErrorLog or getErrorLogStatus) when the file is smaller than the marked size or holds fewer entries than the marked count; getErrorLog then starts from the beginning, so a later regrow is not skipped. "
            + "The result's sinceMark says whether a mark was applied. Each stack is capped at 4000 characters and stackTruncated says when it was cut. "
            + "A missing or empty log file is an empty result, not an error.",
            type = "object", outputType = ErrorLogResponse.class )
    public ErrorLogResponse getErrorLog(
            @ToolParam( name = "maxEntries", type = "integer", description = "Maximum number of entries to return: the newest matching entries are selected and listed oldest first (default: 50, capped at 500)", required = false )
            String maxEntries,
            @ToolParam( name = "severity", description = "Filter by severity: 'ERROR', 'WARNING' or 'INFO' (case-insensitive). Omit for all severities", required = false )
            String severity,
            @ToolParam( name = "includeStack", type = "boolean", description = "Whether to include each entry's stack trace (default: true)", required = false )
            String includeStack,
            @ToolParam( name = "sinceMark", type = "boolean", description = "If true, return only entries written after the last markErrorLog call (default: false). With no mark set, all entries are returned", required = false )
            String sinceMark )
    {
        return errorLogService.getErrorLog( maxEntries, severity, includeStack, sinceMark );
    }

    @Tool( name = "markErrorLog", description = "Marks the current end of the Eclipse Error Log in memory: the entry count, file size and time when the log was at that position. "
            + "A later getErrorLog(sinceMark=true) returns only the entries written after it; clearErrorLog discards the mark as well. "
            + "The mark lives for this Eclipse session and is replaced by each markErrorLog call.",
            type = "object", outputType = ErrorLogMarkResponse.class )
    public ErrorLogMarkResponse markErrorLog()
    {
        return errorLogService.markErrorLog();
    }

    @Tool( name = "getErrorLogStatus", description = "Reports the Eclipse Error Log's absolute file path, size in bytes, entry count and the current markErrorLog position "
            + "(currentMark is null when no mark is set). A missing log file reports zero size and zero entries rather than an error.",
            type = "object", outputType = ErrorLogStatusResponse.class )
    public ErrorLogStatusResponse getErrorLogStatus()
    {
        return errorLogService.getErrorLogStatus();
    }

    @Tool( name = "clearErrorLog", confirm = "Clear the Eclipse Error Log? Its entries cannot be recovered.",
            description = "Empties the Eclipse Error Log file (truncates it to zero bytes) and clears the in-memory markErrorLog position. "
            + "Destructive: cleared entries cannot be recovered. clearedEntries is how many entries the log held before it was emptied; "
            + "cleared is false when the log file is missing or already empty, which is not an error. markCleared says whether a mark was discarded.",
            type = "object", outputType = ErrorLogClearResponse.class )
    public ErrorLogClearResponse clearErrorLog()
    {
        return errorLogService.clearErrorLog();
    }


    // Unit Test Service Tools

    @Tool( name = "runJUnitTests",
           description = "Starts a JUnit test run asynchronously and returns an operationId for polling. "
               + "Scope is inferred from parameters: className+methodName=single method, "
               + "className=single class, packageName=package, none=all tests in project. "
               + "Use getOperationStatus to poll progress and results. "
               + "For PDE plug-in tests, use runJUnitPluginTests in the eclipse-pde server instead. "
               + "Publishes typed intermediate results while running: "
               + "'summary' (pass/fail counts) and 'results' (per-test details). "
               + "getOperationStatus will show these automatically while the run is in progress. "
               + "Passing tests are counted, not listed. A failure carries the exception message, the frames in workspace source "
               + "(JUnit, runner, reflection and library frames are collapsed to counts) and the source location of the test frame.",
           type = "object",
           longExecution = true,
           outputType = TestRunResponse.class )
    public TestRunResponse runJUnitTests(
            @ToolParam( name = "projectName",
                        description = "The exact Eclipse project name containing the test classes (use listProjects to find it)",
                        required = true )
            String projectName,
            @ToolParam( name = "className",
                        description = "The fully qualified class name (e.g. 'com.example.MyServiceTest'). "
                            + "If omitted, runs all tests or package tests.",
                        required = false )
            String className,
            @ToolParam( name = "methodName",
                        description = "The test method name (e.g. 'testCreate'). Requires className.",
                        required = false )
            String methodName,
            @ToolParam( name = "packageName",
                        description = "The fully qualified package name (e.g. 'com.example.service'). Ignored if className is set.",
                        required = false )
            String packageName,
            @ToolParam( name = "timeout", type = "integer",
                        description = "Maximum time in seconds to wait for test completion (default: 60)",
                        required = false )
            String timeout,
            @ToolParam( name = "withCoverage", type = "boolean",
                        description = "If true, runs tests with code coverage (requires EclEmma/JaCoCo installed). Default: false",
                        required = false )
            String withCoverage,
            @ToolParam( name = "launcherName",
                        description = "Optional name of a saved launch configuration to use as the base "
                            + "(use (eclipse-runner MCP server).listLaunchConfigurations with typeFilter='junit' to find it). "
                            + "When set, all settings from that config are reused (VM args, classpath, env vars, etc.) "
                            + "and only the test target is overridden. The named configuration itself is never modified: "
                            + "the override is applied to a throwaway working copy that is launched directly.",
                        required = false )
            String launcherName,
            @ToolParam( name = "junitVersion",
                        description = "Which JUnit engine loader to launch with: 'auto' (detect from the project/class), "
                            + "'fromLauncher' (keep whatever TEST_KIND launcherName's saved config already has - only "
                            + "meaningful together with launcherName), or an explicit '3', '4', '5', or '6'. When "
                            + "omitted, the default is 'auto' - except when launcherName is set and the test target is not "
                            + "changed via the other arguments (running whatever the launcher is already scoped to), where the default is "
                            + "'fromLauncher'.",
                        required = false )
            String junitVersion,
            @ToolParam( name = "vmArgs",
                        description = "Optional JVM arguments for this run (e.g. '-javaagent:/path/agent.jar -Dfoo=bar'). They are added after the VM arguments launcherName's configuration already has, and are never saved to any launch configuration",
                        required = false )
            String vmArgs )
    {
        boolean coverage = Optional.ofNullable( withCoverage ).map( Boolean::parseBoolean ).orElse( false );
        int timeoutSeconds = Optional.ofNullable( timeout ).map( Integer::parseInt ).orElse( 60 );

        if ( className != null && !className.isBlank() && methodName != null && !methodName.isBlank() )
        {
            return unitTestService.runTestMethod( projectName, className, methodName, timeoutSeconds, coverage, launcherName, junitVersion, vmArgs );
        }
        else if ( className != null && !className.isBlank() )
        {
            return unitTestService.runClassTests( projectName, className, timeoutSeconds, coverage, launcherName, junitVersion, vmArgs );
        }
        else if ( packageName != null && !packageName.isBlank() )
        {
            return unitTestService.runPackageTests( projectName, packageName, timeoutSeconds, coverage, launcherName, junitVersion, vmArgs );
        }
        else
        {
            return unitTestService.runAllTests( projectName, timeoutSeconds, coverage, launcherName, junitVersion, vmArgs );
        }
    }

    @Tool( name = "listTestRuns", type = "object", outputType = TestRunListResponse.class,
           description = "Lists the JUnit runs in the history of Eclipse's JUnit view, newest first, whoever started them: the user, this tool or another client. "
               + "Each has a runId for getTestRunResults, its name, project, status, start time and counts. "
               + "The view keeps only the newest runs (10 by default); whether they survive an Eclipse restart depends on the Eclipse version. TestNG runs are not among them." )
    public TestRunListResponse listTestRuns()
    {
        return testRunHistoryService.listTestRuns();
    }

    @Tool( name = "getTestRunResults", type = "object", outputType = TestRunResponse.class,
           description = "Returns the results of a JUnit run that was already started, in the shape runJUnitTests returns them: a run from listTestRuns, "
               + "or a JUnit XML results file, such as Maven Surefire writes for a run outside Eclipse. Without runId and file, the newest run in the JUnit view. "
               + "Failures from a file are located in the workspace project that has the test class. "
               + "durationMillis is the tests' own time. FAILED_TO_START with a diagnostic means there is no such run or file, or the file cannot be read." )
    public TestRunResponse getTestRunResults(
            @ToolParam( name = "runId", description = "The run to read, as listTestRuns gives it", required = false )
            String runId,
            @ToolParam( name = "file", description = "Absolute path of a JUnit XML file to read instead of a run", required = false )
            String file,
            @ToolParam( name = "showInJUnitView", type = "boolean",
                        description = "With file, also show it in Eclipse's JUnit view for the user, where it can push out the oldest run. Default: false",
                        required = false )
            String showInJUnitView )
    {
        return testRunHistoryService.getResults( runId, file,
                Optional.ofNullable( showInJUnitView ).map( Boolean::parseBoolean ).orElse( false ) );
    }

    @Tool( name = "runTestNGTests",
           description = "Runs TestNG tests through TestNG for Eclipse and returns their results in the shape runJUnitTests returns them: "
               + "pass/fail/skip counts, each failure with its exception message, the frames in workspace source and the source location, "
               + "and each skipped test with TestNG's reason and blockedBy - the dependencies, groups or failed configuration methods that kept it from running, each with how it ended. "
               + "A failed configuration method (@BeforeClass and the like) is listed among the failures, its name followed by [configuration], and counted as an error. "
               + "Data-provider invocations carry their arguments after the method name. "
               + "Give exactly one target: className (one or more, comma-separated), packageName, suiteFile, or groups; methodName (one or more, comma-separated) narrows a single className to those methods. groups given with another target filters it to those groups instead of being the target (-groups), and excludeGroups leaves out the tests of those groups (-excludegroups); TestNG still runs the methods an included test depends on. "
               + "rerunFailed, in place of a target, reruns the tests that failed or were skipped in the project's last TestNG run - this tool's or one started in the IDE - as the IDE's Rerun Failed Tests does: from the testng-failed.xml TestNG wrote, which keeps the run's parameters and group filters, holds what the tests depend on and, for a data provider, only the failed invocations; with the last run's VM arguments and environment unless vmArgs is given. "
               + "As in the IDE, a method or class target also runs every test it depends on through dependsOnMethods and dependsOnGroups. "
               + "Nothing is saved unless configurationName is given: then the configuration is saved under that name first; "
               + "with configurationName and no target, that saved TestNG configuration is run as it is. "
               + "Results are read from the testng-results.xml TestNG writes to the project's TestNG output directory, so runs in one project are run one at a time. "
               + "Without TestNG for Eclipse, a target still runs, with TestNG's own org.testng.TestNG on the project's classpath, the same tests and results, but nothing is saved and nothing shows in the TestNG view; configurationName then fails with TESTNG_LAUNCH_TYPE_MISSING, as does a project without TestNG on its classpath. A TEST_TARGET_INCOMPLETE diagnostic is a warning: a dependency matches no test TestNG runs - on which TestNG stops the whole run - or the run leaves out something its tests depend on, or a requested method is disabled or not a test. "
               + "As in the IDE, the workspace build is waited for, and the projects built if required, before the tests are launched.",
           type = "object",
           longExecution = true,
           outputType = TestRunResponse.class )
    public TestRunResponse runTestNGTests(
            @ToolParam( name = "projectName",
                        description = "The Eclipse project containing the tests (use listProjects to find it). With only configurationName, it may be omitted",
                        required = false )
            String projectName,
            @ToolParam( name = "className", description = "One or more fully qualified test class names, comma-separated (e.g. 'com.example.FooTest')", required = false )
            String className,
            @ToolParam( name = "methodName", description = "One or more test method names within className, comma-separated (e.g. 'testCreate'). Requires exactly one className", required = false )
            String methodName,
            @ToolParam( name = "packageName", description = "Fully qualified package whose tests to run (e.g. 'com.example.service')", required = false )
            String packageName,
            @ToolParam( name = "suiteFile", description = "Project-relative path of a TestNG suite file (e.g. 'src/test/resources/testng.xml'), or the absolute path of one outside the project", required = false )
            String suiteFile,
            @ToolParam( name = "groups", description = "Comma-separated TestNG group names (e.g. 'smoke,fast'): the target on their own, a filter on another target", required = false )
            String groups,
            @ToolParam( name = "excludeGroups", description = "Optional comma-separated TestNG group names whose tests are left out (e.g. 'slow,integration')", required = false )
            String excludeGroups,
            @ToolParam( name = "rerunFailed", type = "boolean",
                        description = "If true, rerun the tests that failed or were skipped in projectName's last TestNG run, from its testng-failed.xml as the IDE does, instead of a target. Default: false",
                        required = false )
            String rerunFailed,
            @ToolParam( name = "configurationName",
                        description = "Optional. With a target, save the configuration under this name before running it; "
                            + "without one, run the saved TestNG configuration of this name. Omit to run without saving anything",
                        required = false )
            String configurationName,
            @ToolParam( name = "vmArgs", description = "Optional JVM arguments (e.g. '-Xmx512m -Dfoo=bar')", required = false )
            String vmArgs,
            @ToolParam( name = "timeout", type = "integer",
                        description = "Maximum time in seconds to wait for the run (default: 60). Past it the call returns an operationId to poll with getOperationStatus while the run goes on",
                        required = false )
            String timeout,
            @ToolParam( name = "withCoverage", type = "boolean",
                        description = "If true, runs the tests with code coverage (requires EclEmma/JaCoCo installed). Default: false",
                        required = false )
            String withCoverage )
    {
        int timeoutSeconds = Optional.ofNullable( timeout ).filter( t -> !t.isBlank() ).map( Integer::parseInt ).orElse( 60 );
        boolean rerun = Optional.ofNullable( rerunFailed ).map( Boolean::parseBoolean ).orElse( false );
        boolean coverage = Optional.ofNullable( withCoverage ).map( Boolean::parseBoolean ).orElse( false );
        return testNGRunService.run( new TestNGLaunchService.Request( projectName, className, methodName, packageName,
                suiteFile, groups, excludeGroups, List.of(), configurationName, vmArgs, null ), rerun, coverage,
                timeoutSeconds );
    }

    @Tool( name = "findTestNGTests", type = "object", outputType = TestNGTestsResponse.class,
           description = "Lists a project's TestNG tests as TestNG runs them: each concrete test class with its source file, and each test with the groups, dependsOnMethods and dependsOnGroups TestNG reads for it - its own @Test merged with the class-level @Test of its class and superclasses, so an abstract base class's tests appear in each subclass and not on their own. "
               + "groups lists every group with its tests. Tests TestNG does not run - enabled = false, or @Ignore on the method, its class, a superclass or its package - are left out of both and listed in disabledTests. Scope it to a package or one class; without either, the whole project's own source. "
               + "likelyRequiresPdeHarness flags a class whose source uses workspace, UI or OSGi types: TestNG for Eclipse has no plug-in-test launcher, so runTestNGTests runs it in a plain JVM where those are missing. "
               + "Reads source only, so TestNG for Eclipse is not needed. Use it to choose a target for runTestNGTests or createTestNGLaunchConfiguration." )
    public TestNGTestsResponse findTestNGTests(
            @ToolParam( name = "projectName", description = "The Eclipse project to search (use listProjects to find it)" )
            String projectName,
            @ToolParam( name = "packageName", description = "Optional fully qualified package to limit the search to (e.g. 'com.example.service')", required = false )
            String packageName,
            @ToolParam( name = "className", description = "Optional fully qualified class to list the tests of (e.g. 'com.example.FooTest')", required = false )
            String className )
    {
        return testNGLaunchService.findTests( projectName, packageName, className );
    }

    @Tool( name = "findTestClasses", description = "Finds test classes and separates plain JUnit tests from PDE harness tests, which must follow the *PDETest naming convention. Flags likely PDE runtime usage in incorrectly named tests. Each class carries the project-relative path of its source file.", type = "object",
           outputType = TestClassesResponse.class )
    public TestClassesResponse findTestClasses(
            @ToolParam( name = "projectName", description = "The exact Eclipse project name to search (use listProjects to find it)", required = true )
            String projectName )
    {
        return unitTestService.findTestClasses( projectName );
    }

    // Maven Service Tools

    @Tool( name = "buildWorkspace", longExecution = true, type = "object", outputType = WorkspaceBuildResponse.class,
            description = "Runs Eclipse's configured workspace builders in dependency order, like Project > Build All. "
                    + "Defaults to INCREMENTAL with refresh-before-build enabled; FULL is a full build, not a clean. "
                    + "Builds saved workspace resources and does not save dirty editors. "
                    + "SUCCESS means the build finished without error markers; COMPLETED_WITH_ERRORS means builders finished but errors remain. "
                    + "FAILED and CANCELLED are not success. buildCompleted records whether the build itself returned normally; phase identifies where the call stopped. "
                    + "problems is a post-build snapshot with total error/warning counts and bounded, errors-first details, or null when unavailable. "
                    + "hotCodeReplace says, for each debug session running a class the build changed, whether the VM took the new code; Eclipse's own dialog about it is not shown. "
                    + "Use getCompilationErrors for source context and quick fixes. "
                    + "If this call hands back an operationId, the build is still running: poll getOperationStatus for completion and its structured result, "
                    + "or use cancelOperation to request cancellation." )
    public WorkspaceBuildResponse buildWorkspace(
            @ToolParam( name = "buildKind", description = "INCREMENTAL (default) or FULL; to clean, use cleanProjects", required = false )
            final String buildKind,
            @ToolParam( name = "refreshBeforeBuild", description = "Refresh saved resources from disk before building: true (default) or false", required = false )
            final String refreshBeforeBuild,
            @ToolParam( name = "maxProblems", description = "Maximum problem details, 0 to 1000 (default: 100). Counts always include all problems", required = false )
            final String maxProblems )
    {
        return workspaceBuildService.buildWorkspace( buildKind, refreshBeforeBuild, maxProblems );
    }

    @Tool( name = "cleanProjects", longExecution = true, type = "object", outputType = WorkspaceBuildResponse.class,
            description = "Cleans projects and builds them again, like Project > Clean with 'Build immediately': each named "
                    + "project's builders discard their output and state (for Java, the output folder is emptied, which also "
                    + "removes stale class files written there by anything else), then the named projects and the projects they "
                    + "reference are built. Without projectNames it cleans and builds the whole workspace. Use it when the "
                    + "classes a test or launch runs do not match the sources - for example after files changed outside Eclipse "
                    + "or another build wrote into the output folder; an ordinary buildWorkspace is enough otherwise. "
                    + "Refreshes saved resources first unless refreshBeforeBuild=false, and does not save dirty editors. "
                    + "The result is buildWorkspace's, with buildKind CLEAN and scope naming the projects; problems covers "
                    + "only the named projects. SUCCESS means no error markers remain; COMPLETED_WITH_ERRORS means the build "
                    + "finished with errors; FAILED and CANCELLED are not success, and phase says whether it stopped in CLEAN "
                    + "or BUILD. If this call hands back an operationId, it is still running: poll getOperationStatus, or "
                    + "use cancelOperation." )
    public WorkspaceBuildResponse cleanProjects(
            @ToolParam( name = "projectNames", description = "Comma-separated exact names of open projects to clean (use listProjects to find them). Default: every project in the workspace", required = false )
            final String projectNames,
            @ToolParam( name = "refreshBeforeBuild", description = "Refresh saved resources from disk first: true (default) or false", required = false )
            final String refreshBeforeBuild,
            @ToolParam( name = "maxProblems", description = "Maximum problem details, 0 to 1000 (default: 100). Counts always include all problems", required = false )
            final String maxProblems )
    {
        return workspaceBuildService.cleanProjects( projectNames, refreshBeforeBuild, maxProblems );
    }

    @Tool( name = "exportJar", type = "object", outputType = JarExportResponse.class,
            confirm = "Write the JAR for {projectNames} to {outputPath} (an existing file is replaced)?",
            description = "Packages the compiled output folders of one or more open Java projects into one JAR file. "
                    + "Each named project contributes every file under its Java output folder (IJavaProject.getOutputLocation(), normally bin/), "
                    + "for example a library and its consumer project shipped together. Entries are written in sorted path order with forward slashes "
                    + "under a synthesized minimal Manifest-Version: 1.0 manifest; a META-INF/MANIFEST.MF inside an output folder is replaced by it. "
                    + "outputPath is an absolute file path outside the workspace projects; missing parent directories are created. "
                    + "The JAR is written beside outputPath and moved into place, so an existing file is replaced only once the new archive is complete, "
                    + "which overwritten reports. status is EXPORTED, or FAILED with no file written and a DiagnosticCode in diagnostics: "
                    + "PROJECT_NOT_FOUND or RESOURCE_NOT_ACCESSIBLE for an unknown or closed project, RESOURCE_NOT_ACCESSIBLE for a project, output "
                    + "or target excluded by .aiignore/.noai, RESOURCE_NOT_FOUND for a missing output folder or one with no packable files, "
                    + "RESOURCE_ALREADY_EXISTS when two projects output the same entry, VALIDATION_ERROR for bad arguments or a target inside a "
                    + "workspace project, and INTERNAL_ERROR when the archive cannot be written. sizeBytes is the JAR's size on disk and entryCount "
                    + "its entry count, including the manifest." )
    public JarExportResponse exportJar(
            @ToolParam( name = "projectNames", description = "Comma-separated exact names of open Java projects whose output folders to package together (use listProjects to find them)", required = true )
            final String projectNames,
            @ToolParam( name = "outputPath", description = "Absolute path of the JAR file to write, outside the workspace projects. Missing parent directories are created and an existing file is replaced", required = true )
            final String outputPath )
    {
        return jarExportService.exportJar( projectNames, outputPath );
    }

    @Tool( name = "runMavenBuild", longExecution = true, type = "object", outputType = MavenBuildResponse.class,
           description = "Runs a Maven build on a project exactly the way the IDE's Run As > Maven build does: through m2e's Maven launch "
            + "configuration, in a separate JVM with the configured Maven runtime, so the complete Maven log - [INFO] and [ERROR] lines, compiler "
            + "and test output, the reactor summary - lands in the Console view under the launch's name. goals takes everything you would type "
            + "after 'mvn', options included, and passes it to Maven verbatim: 'clean verify', 'test -Dtest=FooTest', 'install -DskipTests -pl module -am'. "
            + "The result reports status (SUCCESS, FAILURE, RUNNING when the wait ran out, CANCELLED, FAILED_TO_START), the exit code, mavenCommand "
            + "(the command line as Maven received it), errorLines (every distinct [ERROR] line, in order) and output (the last lines of the log, "
            + "where the verdict and reactor summary are). The whole log is in the console named launchName: read it with "
            + "getConsoleOutput(consoleName=launchName). The launch configuration is saved, so the build can be rerun from the IDE." )
    public MavenBuildResponse runMavenBuild(
            @ToolParam( name = "projectName", description = "The Eclipse project to build (use listMavenProjects to find it). A Maven artifactId or groupId:artifactId is accepted when no project has that name.", required = true )
            String projectName,
            @ToolParam( name = "goals", description = "Everything after 'mvn': phases, goals and any options, passed to Maven verbatim, e.g. 'clean verify' or 'test -Dtest=FooTest -DfailIfNoTests=false'", required = true )
            String goals,
            @ToolParam( name = "profiles", description = "Optional comma-separated profiles to activate (Maven's -P)", required = false )
            String profiles,
            @ToolParam( name = "properties", description = "Optional comma-separated key=value system properties, each passed as -Dkey=value. A value that itself contains a comma goes in goals instead, as -Dkey=value.", required = false )
            String properties,
            @ToolParam( name = "pomDirectory", description = "Optional project-relative directory holding the pom.xml to build - a module of a multi-module project. Default: the project root", required = false )
            String pomDirectory,
            @ToolParam( name = "offline", type = "boolean", description = "If true, works offline (-o). Default: false", required = false )
            String offline,
            @ToolParam( name = "updateSnapshots", type = "boolean", description = "If true, forces a check for updated snapshots and releases (-U). Default: false", required = false )
            String updateSnapshots,
            @ToolParam( name = "skipTests", type = "boolean", description = "If true, neither compiles nor runs tests (-Dmaven.test.skip=true -DskipTests). Default: false", required = false )
            String skipTests,
            @ToolParam( name = "debugOutput", type = "boolean", description = "If true, asks Maven for debug output and full stack traces (-X -e). Default: false", required = false )
            String debugOutput,
            @ToolParam( name = "timeout", type = "integer", description = "Seconds to wait for the build before this call returns an operationId instead. The build carries on; getOperationStatus reports its output and, once it ends, this same result. Default: 60", required = false )
            String timeout )
    {
        return mavenService.runMavenBuild( projectName, goals, profiles, properties, pomDirectory,
                Boolean.parseBoolean( offline ), Boolean.parseBoolean( updateSnapshots ),
                Boolean.parseBoolean( skipTests ), Boolean.parseBoolean( debugOutput ),
                Optional.ofNullable( timeout ).filter( t -> !t.isBlank() ).map( t -> Integer.parseInt( t.trim() ) ).orElse( 60 ) );
    }

    @Tool( name = "updateMavenProject", longExecution = true, description = "Runs the equivalent of the IDE's 'Maven > Update Project' action: re-reads the pom, re-resolves dependencies and reconfigures the project's classpath. Use this after editing a pom.xml - until it runs, the workspace does not see the change, so a newly added dependency is not on the classpath and code using it still fails to compile.", type = "object" )
    public String updateMavenProject(
            @ToolParam( name = "projectName", description = "The Eclipse project to update (use listMavenProjects to find it); a Maven artifactId or groupId:artifactId is accepted when no project has that name", required = true )
            String projectName,
            @ToolParam( name = "forceDependencyUpdate", type = "boolean", description = "If true, re-resolves snapshots and releases even when already cached (the 'Force Update of Snapshots/Releases' checkbox). Default: false", required = false )
            String forceDependencyUpdate,
            @ToolParam( name = "offline", type = "boolean", description = "If true, resolves only from the local repository without reaching the network. Default: false", required = false )
            String offline )
    {
        boolean force = Optional.ofNullable( forceDependencyUpdate ).map( Boolean::parseBoolean ).orElse( false );
        boolean workOffline = Optional.ofNullable( offline ).map( Boolean::parseBoolean ).orElse( false );
        return mavenService.updateMavenProject( projectName, force, workOffline );
    }

    @Tool( name = "getEffectivePom", longExecution = true, description = "Gets the effective POM for a Maven project.", type = "object" )
    public String getEffectivePom( @ToolParam( name = "projectName", description = "The Eclipse project name (use listMavenProjects to find it); a Maven artifactId or groupId:artifactId is accepted when no project has that name", required = true )
    String projectName )
    {
        return mavenService.getEffectivePom( projectName );
    }

    @Tool( name = "listMavenProjects", description = "Lists the Maven projects m2e knows about in the workspace. Each entry reports both names: the Eclipse projectName "
            + "every other tool takes, and the groupId/artifactId/version/packaging a Maven command line takes. The two are frequently different strings.",
            type = "object", outputType = MavenProjectListResponse.class )
    public MavenProjectListResponse listMavenProjects()
    {
        return mavenService.listMavenProjects();
    }

    @Tool( name = "getProjectDependencies", longExecution = true, description = "Lists the dependencies one project's pom declares. These come from the Maven project model - "
            + "what the pom declares after inheritance from its parent - and not from the resolved transitive graph; for the fully resolved form use getEffectivePom. "
            + "version is null when the pom does not state one here, which is the ordinary case for a dependency managed by a parent's dependencyManagement. "
            + "scope is 'compile' when the pom omits it, the default Maven itself applies.",
            type = "object", outputType = MavenDependenciesResponse.class )
    public MavenDependenciesResponse getProjectDependencies( @ToolParam( name = "projectName", description = "The Eclipse project name (use listMavenProjects to find it); a Maven artifactId or groupId:artifactId is accepted when no project has that name", required = true )
    String projectName )
    {
        return mavenService.getProjectDependencies( projectName );
    }

    // Code Analysis Tools

    @Tool( name = "getTypeHierarchy", longExecution = true, description = "Retrieves the type hierarchy of a Java class or interface as three separate lists: "
            + "superclasses (nearest first), implemented interfaces and subtypes. A type whose source is in the workspace also reports the projectName "
            + "and project-relative filePath the reading and editing tools take; one from a JAR or the JRE reports neither. "
            + "status is TYPE_NOT_FOUND when no open Java project knows the name. "
            + "javadoc=SUMMARY adds each type's first Javadoc sentence and FULL its whole comment; the default NONE keeps the answer structural.",
            type = "object", outputType = TypeHierarchyResponse.class )
    public TypeHierarchyResponse getTypeHierarchy(
            @ToolParam( name = "fullyQualifiedClassName", description = "The fully qualified name of the class (e.g., 'com.example.MyClass')", required = true )
            String fullyQualifiedClassName,
            @ToolParam( name = "javadoc", description = "How much of each type's Javadoc to include: NONE (default), SUMMARY (first sentence) or FULL (whole comment as Markdown)", required = false )
            String javadoc )
    {
        return codeAnalysisService.getTypeHierarchy( fullyQualifiedClassName, Javadocs.Detail.parse( javadoc, Javadocs.Detail.NONE ) );
    }

    @Tool( name = "findReferences", longExecution = true, description = "Finds all references/usages of a Java type, method, or field across the entire workspace. "
            + "Essential before renaming or deleting code elements: totalReferences of 0 means nothing uses it. "
            + "Each reference reports projectName, filePath and a 1-based lineNumber.",
            type = "object", outputType = ReferencesResponse.class )
    public ReferencesResponse findReferences(
            @ToolParam( name = "fullyQualifiedClassName", description = "The fully qualified name of the class containing the element", required = true )
            String fullyQualifiedClassName,
            @ToolParam( name = "elementName", description = "Optional method or field name to search for. If omitted, searches for references to the class itself.", required = false )
            String elementName )
    {
        return codeAnalysisService.findReferences( fullyQualifiedClassName, elementName );
    }

    @Tool( name = "executeQuickFix", longExecution = true, description = "Applies one quick fix proposal to a compilation problem. Use getCompilationErrors first for the markerId and the proposal index. "
            + "status is APPLIED, MARKER_NOT_FOUND (the id is stale - re-run getCompilationErrors), NO_PROPOSALS, INVALID_PROPOSAL_INDEX (pick from availableProposals) "
            + "or APPLY_FAILED. On APPLIED, markerResolved says whether the problem actually went away.",
            type = "object", outputType = QuickFixResponse.class )
    public QuickFixResponse executeQuickFix(
            @ToolParam( name = "markerId", type = "integer", description = "The Marker ID of the problem (from getCompilationErrors or getQuickFixes)", required = true )
            String markerId,
            @ToolParam( name = "proposalIndex", type = "integer", description = "The 0-based index of the quick fix proposal to apply (from the quick fixes list)", required = true )
            String proposalIndex )
    {
        return codeAnalysisService.executeQuickFix( Long.parseLong( markerId ), Integer.parseInt( proposalIndex ) );
    }

    @Tool( name = "getImportSuggestions", longExecution = true, description = "Finds import candidates for the unresolved types in a Java file. Each candidate is a bare fully qualified name, ready to use. "
            + "totalUnresolvedTypes of 0 means the file has no unresolved names; totalCandidates of 0 means it has some but the workspace offers nothing for them. "
            + "status separates PROJECT_NOT_FOUND from PROJECT_CLOSED, which is one openProject call away.",
            type = "object", outputType = ImportSuggestionsResponse.class )
    public ImportSuggestionsResponse getImportSuggestions( @ToolParam( name = "projectName", description = "The name of the project containing the file", required = true )
    String projectName, @ToolParam( name = "filePath", description = "The path to the Java file relative to the project root", required = true )
    String filePath )
    {
        return codeAnalysisService.getImportSuggestions( projectName, filePath );
    }

    // Search Service Tools

    @Tool( name = "fileSearch", longExecution = true, description = "Searches for a plain substring in workspace files using Eclipse's text search engine. "
            + "Each match reports projectName, filePath and a 1-based lineNumber, which can be passed straight to the reading and editing tools. "
            + "Pass projectNames to narrow the search to the named open projects; omit it to search every open project.",
            type = "object", outputType = SearchResponse.class )
    public SearchResponse fileSearch(
            @ToolParam( name = "containingText", description = "Text that must be contained in a line (plain substring, not regex)", required = true )
            String containingText,
            @ToolParam( name = "fileNamePatterns", description = "Optional comma-separated file name patterns (e.g. \"*.java,*.xml\"). If omitted, all files are searched.", required = false )
            String fileNamePatterns,
            @ToolParam( name = "projectNames", description = "Optional comma-separated exact names of open projects to search (use listProjects to find them). If omitted, all open projects are searched.", required = false )
            String projectNames,
            @ToolParam( name = "maxResults", type = "integer", description = "Maximum number of matches to return (default: 200). The response reports whether it was truncated.", required = false )
            String maxResults )
    {
        String[] patterns = splitFileNamePatterns( fileNamePatterns );
        return SearchResponse.from( containingText,
                searchService.fileSearch( containingText, patterns, projectNames ), searchLimit( maxResults ) );
    }

    @Tool( name = "fileSearchRegExp", longExecution = true, description = "Searches workspace files using a Java regular expression via Eclipse's text search engine. "
            + "Each match reports projectName, filePath and a 1-based lineNumber. "
            + "Pass projectNames to narrow the search to the named open projects; omit it to search every open project.",
            type = "object", outputType = SearchResponse.class )
    public SearchResponse fileSearchRegExp( @ToolParam( name = "pattern", description = "Java regular expression", required = true )
    String pattern,
            @ToolParam( name = "fileNamePatterns", description = "Optional comma-separated file name patterns (e.g. \"*.java,*.xml\"). If omitted, all files are searched.", required = false )
            String fileNamePatterns,
            @ToolParam( name = "projectNames", description = "Optional comma-separated exact names of open projects to search (use listProjects to find them). If omitted, all open projects are searched.", required = false )
            String projectNames,
            @ToolParam( name = "maxResults", type = "integer", description = "Maximum number of matches to return (default: 200). The response reports whether it was truncated.", required = false )
            String maxResults )
    {
        String[] patterns = splitFileNamePatterns( fileNamePatterns );
        return SearchResponse.from( pattern,
                searchService.fileSearchRegExp( pattern, patterns, projectNames ), searchLimit( maxResults ) );
    }

    /** Matches are capped by default: a workspace-wide search can return thousands. */
    private static int searchLimit( String maxResults )
    {
        if ( maxResults == null || maxResults.isBlank() )
        {
            return 200;
        }
        try
        {
            return Integer.parseInt( maxResults.trim() );
        }
        catch ( NumberFormatException e )
        {
            return 200;
        }
    }

    @Tool( name = "findFiles", description = "Finds workspace files matching the given glob patterns. "
            + "Each file reports projectName and a project-relative filePath, which is what the reading and editing tools take. "
            + "Pass projectNames to narrow the search to the named open projects; omit it or leave it blank to search every open project.",
            type = "object", outputType = FileListResponse.class )
    public FileListResponse findFiles(
            @ToolParam( name = "fileNamePatterns", description = "Comma-separated glob patterns (e.g. \"*.java, pom.xml\"). If omitted, defaults to '*'", required = false )
            String fileNamePatterns,
            @ToolParam( name = "projectNames", description = "Optional comma-separated exact names of open projects to search (use listProjects to find them). If omitted or blank, all open projects are searched.", required = false )
            String projectNames,
            @ToolParam( name = "maxResults", type = "integer", description = "Maximum number of results to return (default: 200)", required = false )
            String maxResults )
    {
        String[] patterns = splitFileNamePatterns( fileNamePatterns );
        int limit = Optional.ofNullable( maxResults ).map( Integer::parseInt ).orElse( 0 );
        return FileListResponse.from( patterns, resourceService.findFiles( patterns, projectNames, limit ), limit );
    }

    @Tool( name = "searchAndReplace", longExecution = true, description = "Search and replace across multiple files in the workspace using Eclipse's text search engine. "
            + "Reports per file how many occurrences were found and how many were replaced; the two differ when a file could not be fully updated. "
            + "Pass projectNames to narrow the search to the named open projects; omit it or leave it blank to search every open project.",
            type = "object", outputType = SearchReplaceResponse.class )
    public SearchReplaceResponse searchAndReplace( @ToolParam( name = "containingText", description = "Plain text to find (not regex)", required = true )
    String containingText, @ToolParam( name = "replacementText", description = "Replacement text (can be empty)", required = true )
    String replacementText,
            @ToolParam( name = "fileNamePatterns", description = "Optional comma-separated file name patterns (e.g. \"*.java,*.xml\"). If omitted, all files are searched.", required = false )
            String fileNamePatterns,
            @ToolParam( name = "projectNames", description = "Optional comma-separated exact names of open projects to search (use listProjects to find them). If omitted or blank, all open projects are searched.", required = false )
            String projectNames )
    {
        String[] patterns = splitFileNamePatterns( fileNamePatterns );
        return SearchReplaceResponse.from( containingText, replacementText,
                searchService.searchAndReplace( containingText, replacementText, patterns, projectNames ) );
    }

    @Tool( name = "getMarkdownOutline", description = "Returns the heading structure (table of contents) of a Markdown file. Each heading carries its level, its 1-based index - which is "
            + "what getMarkdownSection takes, and unambiguous where two sections share a title - and the line range of the section it opens. "
            + "A file with no headings comes back as an empty list, not as a failure. "
            + "Use this to understand a large Markdown document before fetching sections with getMarkdownSection.",
            type = "object", outputType = MarkdownOutlineResponse.class )
    public MarkdownOutlineResponse getMarkdownOutline( @ToolParam( name = "projectName", description = "The name of the project containing the Markdown file", required = true )
    String projectName,
            @ToolParam( name = "resourcePath", description = "The path to the Markdown file relative to the project root (e.g., 'docs/README.md')", required = true )
            String resourcePath )
    {
        return markdownService.getOutline( projectName, resourcePath );
    }

    @Tool( name = "getMarkdownSection", description = "Reads one section of a Markdown file, addressed by heading text or by its 1-based index in the outline. "
            + "Returns the exact section text with no line-number prefixes: returnedRange says which lines of the file it is, out of totalLines, "
            + "and version.modificationStamp is the token an edit passes as expectedModificationStamp. Use getMarkdownOutline first to see available headings.",
            type = "object", outputType = ResourceReadResult.class )
    public ResourceReadResult getMarkdownSection( @ToolParam( name = "projectName", description = "The name of the project containing the Markdown file", required = true )
    String projectName, @ToolParam( name = "resourcePath", description = "The path to the Markdown file relative to the project root", required = true )
    String resourcePath,
            @ToolParam( name = "heading", description = "The heading to find â either a 1-based index from the outline, or a text substring to match (case-insensitive)", required = true )
            String heading,
            @ToolParam( name = "includeSubsections", type = "boolean", description = "If true, includes all subsections under the matched heading. If false, returns only the content up to the next heading of any level. Default: true", required = false )
            String includeSubsections )
    {
        boolean includeSubs = Optional.ofNullable( includeSubsections ).map( Boolean::parseBoolean ).orElse( true );
        return markdownService.getSection( projectName, resourcePath, heading, includeSubs );
    }

    /**
     * Splits the comma-separated pattern list the tool descriptions document, e.g.
     * {@code "*.java, *.xml, test.http"}.
     * <p>
     * Every tool argument reaches this class as a String, so there is nothing else to
     * accept: the previous {@code Object} parameter only ever worked because Jackson
     * happened to hand over a List or a String, and a declared array would have failed
     * at {@code Method.invoke}.
     */
    private static String[] splitFileNamePatterns( String fileNamePatterns )
    {
        if ( fileNamePatterns == null || fileNamePatterns.isBlank() )
        {
            return new String[0];
        }
        return fileNamePatterns.trim().split( "\\s*,\\s*" );
    }

    private static Integer parseOptionalInt( String value )
    {
        if ( value == null || value.isBlank() )
        {
            return null;
        }
        try
        {
            return Integer.parseInt( value.trim() );
        }
        catch ( NumberFormatException e )
        {
            return null;
        }
    }


    @Tool( name = "searchTypes",
           longExecution = true,
           description = "Searches for Java types (classes, interfaces, enums, records, annotations) by name pattern. "
                       + "This is the primary discovery tool — use it FIRST when a user mentions a concept (e.g. 'payment handling', "
                       + "'authentication') and you need to find which classes implement it. "
                       + "Supports wildcards (* and ?), CamelCase matching (e.g. 'PS' finds 'PaymentService'), and prefix matching. "
                       + "Prefer this over fileSearch for finding types: it searches the JDT index (instant) rather than file contents, "
                       + "and supports CamelCase patterns that text search cannot. "
                       + "After finding types, use getClassOutline or getPackageSummary to understand them, "
                       + "then getMethodSource to read specific methods. "
                       + "javadoc=SUMMARY adds each shown type's first Javadoc sentence, which tells similar names apart without opening them; default NONE.",
           type = "object",
           outputType = TypeSearchResponse.class )
    public TypeSearchResponse searchTypes(
            @ToolParam( name = "pattern", description = "Type name pattern. Supports: "
                                                      + "wildcards (*Payment*, *Service, Error*), "
                                                      + "CamelCase (PS -> PaymentService, TxH -> TransactionHandler, CC -> CreditCard), "
                                                      + "prefix (Payment -> PaymentService, PaymentProcessor, ...), "
                                                      + "or package-qualified (com.example.*Service). "
                                                      + "Tips: try multiple patterns for a concept — e.g. for 'payment' try '*Payment*', '*Billing*', '*Transaction*'.", required = true )
            String pattern,
            @ToolParam( name = "maxResults", type = "integer", description = "Maximum number of results to return (default: 100)", required = false )
            String maxResults,
            @ToolParam( name = "javadoc", description = "How much of each type's Javadoc to include: NONE (default), SUMMARY (first sentence) or FULL (whole comment as Markdown)", required = false )
            String javadoc )
    {
        Integer limit = parseOptionalInt( maxResults );
        return codeDiscoveryService.searchTypes( pattern, limit, Javadocs.Detail.parse( javadoc, Javadocs.Detail.NONE ) );
    }

    @Tool( name = "searchMethods",
           longExecution = true,
           description = "Searches for methods by name pattern across the entire workspace. "
                       + "Use this when you know (or can guess) a method name but don't know which class contains it. "
                       + "For example, if a user says 'fix the error handling', search for '*error*' or 'handle*' to find relevant methods. "
                       + "Supports wildcards (* and ?), CamelCase matching, and prefix matching. "
                       + "Optionally filter by declaring type to narrow results. "
                       + "Returns the method name, declaring class, package, parameter types, and return type. "
                       + "After finding a method, use getMethodSource to read its implementation. "
                       + "javadoc=SUMMARY adds each shown method's first Javadoc sentence; an undocumented override reports its supertype's "
                       + "text with javadocInherited=true. Default NONE.",
           type = "object",
           outputType = MethodSearchResponse.class )
    public MethodSearchResponse searchMethods(
            @ToolParam( name = "pattern", description = "Method name pattern. Supports: "
                                                      + "wildcards (handle*Error, get*, *Payment, process*), "
                                                      + "CamelCase (pP -> processPayment — requires 2+ uppercase letters), "
                                                      + "or prefix (handle -> handleError, handleTimeout, ...). "
                                                      + "Note: CamelCase and prefix patterns are case-sensitive; use wildcards (*foo*) for case-insensitive matching.", required = true )
            String pattern,
            @ToolParam( name = "declaringTypePattern", description = "Optional pattern to filter by declaring type name (e.g. '*Service', 'Payment*'). "
                                                                   + "Useful when the method name is common (e.g. 'get*') and you want to narrow to specific classes.", required = false )
            String declaringTypePattern,
            @ToolParam( name = "maxResults", type = "integer", description = "Maximum number of results to return (default: 100)", required = false )
            String maxResults,
            @ToolParam( name = "javadoc", description = "How much of each method's Javadoc to include: NONE (default), SUMMARY (first sentence) or FULL (whole comment as Markdown)", required = false )
            String javadoc )
    {
        Integer limit = parseOptionalInt( maxResults );
        return codeDiscoveryService.searchMethods( pattern, declaringTypePattern, limit, Javadocs.Detail.parse( javadoc, Javadocs.Detail.NONE ) );
    }

    @Tool( name = "getPackageSummary",
           longExecution = true,
           description = "Returns a table-of-contents for a Java package: every type's name, kind (class/interface/enum/record), "
                       + "Javadoc first sentence, method count, field count, and implemented interfaces — all in one call. "
                       + "Use this after searchTypes or getWorkspaceOverview identifies a relevant package, "
                       + "to understand what the package contains without reading each file individually. "
                       + "The Javadoc summaries help you decide which types are relevant to the user's request. "
                       + "Follow up with getClassOutline or getMethodSource on specific types of interest.",
           type = "object",
           outputType = PackageSummaryResponse.class )
    public PackageSummaryResponse getPackageSummary(
            @ToolParam( name = "packageName", description = "Fully qualified package name (e.g. 'com.example.payment', 'org.acme.auth.service')", required = true )
            String packageName,
            @ToolParam( name = "projectName", description = "Optional project name to narrow the search. Useful in multi-project workspaces.", required = false )
            String projectName,
            @ToolParam( name = "javadoc", description = "How much of each type's Javadoc to include: SUMMARY (default) is the first sentence, FULL the whole comment as Markdown, NONE leaves it out", required = false )
            String javadoc )
    {
        return codeDiscoveryService.getPackageSummary( packageName, projectName, Javadocs.Detail.parse( javadoc, Javadocs.Detail.SUMMARY ) );
    }

    @Tool( name = "getWorkspaceOverview",
           longExecution = true,
           description = "Returns a high-level architectural map of the workspace: all projects, their source packages, "
                       + "and the type names in each package. Use this as the FIRST tool when orienting in an unfamiliar codebase "
                       + "or when you need to understand the overall project structure before making changes. "
                       + "Typical workflow: getWorkspaceOverview -> identify relevant packages -> getPackageSummary on those packages "
                       + "-> getClassOutline/getMethodSource on specific types. "
                       + "For large workspaces, use projectFilter to focus on specific projects.",
           type = "object",
           outputType = WorkspaceOverviewResponse.class )
    public WorkspaceOverviewResponse getWorkspaceOverview(
            @ToolParam( name = "projectFilter", description = "Optional substring to filter projects by name (e.g. 'payment' shows only payment-related projects, "
                                                            + "'service' shows service projects). Leave empty to see all projects.", required = false )
            String projectFilter,
            @ToolParam( name = "maxPackagesPerProject", type = "integer", description = "Maximum number of packages to show per project (default: 50). "
                                                                    + "Lower this for large projects to get a quick overview.", required = false )
            String maxPackagesPerProject )
    {
        Integer maxPkgs = parseOptionalInt( maxPackagesPerProject );
        return codeDiscoveryService.getWorkspaceOverview( projectFilter, maxPkgs );
    }

}
