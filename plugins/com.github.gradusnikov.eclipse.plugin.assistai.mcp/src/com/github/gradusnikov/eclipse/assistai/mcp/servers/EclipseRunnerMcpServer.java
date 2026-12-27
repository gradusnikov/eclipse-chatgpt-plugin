package com.github.gradusnikov.eclipse.assistai.mcp.servers;

import java.util.List;
import java.util.Optional;

import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ActiveLaunchesResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.BreakpointResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.BreakpointsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.EvaluationResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.HotCodeReplaceResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LaunchConfigurationsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LaunchResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.SkipAllBreakpointsResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.StackTraceResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.StepResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.StopApplicationResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestNGLaunchConfigurationResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.services.JavaLaunchService;
import com.github.gradusnikov.eclipse.assistai.mcp.results.LaunchConfigurationDeletedResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TestNGLaunchService;

import jakarta.inject.Inject;

@Creatable
@McpServer(name = "eclipse-runner")
public class EclipseRunnerMcpServer
{
    @Inject
    private JavaLaunchService javaLaunchService;

    @Inject
    private TestNGLaunchService testNGLaunchService;

    @Tool(name = "runJavaApplication", longExecution = true,
          description = "Launches a Java application in run mode. Specify the project and fully qualified main class. "
              + "If timeout > 0, waits for the process to finish; if timeout = 0, launches in background and returns immediately. "
              + "workingDirectory sets the folder the program runs in, relative to the project ('.' is the project root); omit it to set no working directory. "
              + "exitCode is the one fact that says whether the program worked and is a field of its own, null when the process is still running or the VM reported none - never a sentinel. "
              + "timedOut says the wait ran out rather than the program finishing. stdout and stderr are separate, each with its own truncated flag and pre-truncation totalChars.",
          type = "object", outputType = LaunchResponse.class)
    public LaunchResponse runJavaApplication(
            @ToolParam(name = "projectName", description = "The name of the project containing the main class") String projectName,
            @ToolParam(name = "mainClass", description = "The fully qualified name of the main class (e.g., 'com.example.Main')") String mainClass,
            @ToolParam(name = "programArgs", description = "Optional program arguments passed to the main method", required = false) String programArgs,
            @ToolParam(name = "vmArgs", description = "Optional JVM arguments (e.g., '-Xmx512m -Dfoo=bar')", required = false) String vmArgs,
            @ToolParam(name = "workingDirectory", description = "Optional working directory for the launched program, a folder relative to the named project ('.' is the project root). Omit to set no working directory (the default)", required = false) String workingDirectory,
            @ToolParam(name = "timeout", type = "integer", description = "Timeout in seconds to wait for completion. Use 0 to launch in background without waiting. Default: 30", required = false) String timeout)
    {
        int timeoutSeconds = Optional.ofNullable(timeout).map(Integer::parseInt).orElse(30);
        return javaLaunchService.runJavaApplication(projectName, mainClass, programArgs, vmArgs, workingDirectory, timeoutSeconds);
    }

    @Tool(name = "debugJavaApplication", longExecution = true,
          description = "Launches a Java application in debug mode. The application will stop at breakpoints. Use toggleBreakpoint to set breakpoints before launching. "
              + "Same result shape as runJavaApplication: status, exitCode (null when still running), timedOut, and separate stdout/stderr with truncation counts. "
              + "workingDirectory sets the folder the program runs in, relative to the project ('.' is the project root); omit it to set no working directory.",
          type = "object", outputType = LaunchResponse.class)
    public LaunchResponse debugJavaApplication(
            @ToolParam(name = "projectName", description = "The name of the project containing the main class") String projectName,
            @ToolParam(name = "mainClass", description = "The fully qualified name of the main class (e.g., 'com.example.Main')") String mainClass,
            @ToolParam(name = "programArgs", description = "Optional program arguments passed to the main method", required = false) String programArgs,
            @ToolParam(name = "vmArgs", description = "Optional JVM arguments (e.g., '-Xmx512m -Dfoo=bar')", required = false) String vmArgs,
            @ToolParam(name = "workingDirectory", description = "Optional working directory for the launched program, a folder relative to the named project ('.' is the project root). Omit to set no working directory (the default)", required = false) String workingDirectory,
            @ToolParam(name = "timeout", type = "integer", description = "Timeout in seconds to wait for completion. Use 0 to launch in background without waiting. Default: 0", required = false) String timeout)
    {
        int timeoutSeconds = Optional.ofNullable(timeout).map(Integer::parseInt).orElse(0);
        return javaLaunchService.debugJavaApplication(projectName, mainClass, programArgs, vmArgs, workingDirectory, timeoutSeconds);
    }

    @Tool(name = "stopApplication",
          description = "Stops the running or debugging Java applications matching the launch configuration name or main class name (substring match, case-insensitive). "
              + "status is NO_MATCH when nothing was running that matched - a state, not a failure - OK when at least one was stopped, FAILED when matches existed and none could be. "
              + "terminated is a list of launches, so a name containing a comma is still one entry; totalMatched beside it shows a partial stop.",
          type = "object", outputType = StopApplicationResponse.class)
    public StopApplicationResponse stopApplication(
            @ToolParam(name = "nameOrClass", description = "A substring to match against the application name or main class (e.g., 'Main' or 'com.example')") String nameOrClass)
    {
        return javaLaunchService.stopApplication(nameOrClass);
    }

    @Tool(name = "listActiveLaunches",
          description = "Lists the applications Eclipse is currently running or debugging. "
              + "Each launch reports name, mode (run/debug), mainType, projectName, a terminated flag, and its processes with the operating system pid where the debug plug-in recorded one. "
              + "Nothing running is an empty launches list with totalLaunches = 0, not a message.",
          type = "object", outputType = ActiveLaunchesResponse.class)
    public ActiveLaunchesResponse listActiveLaunches()
    {
        return javaLaunchService.listActiveLaunches();
    }

    @Tool(name = "listLaunchConfigurations",
          description = "Lists all saved launch configurations in the workspace (name, type, and for Java applications the project and main class). "
              + "Each entry has: name, typeId, typeName, projectName, mainClass. "
              + "Use this to discover the exact name to pass to launchConfiguration, (eclipse-ide MCP server).runJUnitTests (launcherName), or (eclipse-pde MCP server).runJUnitPluginTests (launcherName). "
              + "Use typeFilter to narrow results: 'junit' for plain JUnit runs, 'junit-plugin' for PDE plug-in tests, "
              + "'testng' for TestNG runs (such as those createTestNGLaunchConfiguration saves), "
              + "or any substring of the type ID for other types.",
          type = "object", outputType = LaunchConfigurationsResponse.class)
    public LaunchConfigurationsResponse listLaunchConfigurations(
            @ToolParam(name = "typeFilter",
                       description = "Optional filter: 'junit' (org.eclipse.jdt.junit.launchconfig), "
                           + "'junit-plugin' (org.eclipse.pde.ui.JunitLaunchConfig), "
                           + "'testng' (org.testng.eclipse.launchconfig), "
                           + "'all' or omit for everything, or any substring of the type ID.",
                       required = false) String typeFilter)
    {
        return javaLaunchService.listLaunchConfigurations( typeFilter );
    }

    @Tool(name = "deleteTestNGLaunchConfiguration", confirm = "Delete the TestNG launch configuration {configurationName}?",
          description = "Deletes a saved TestNG launch configuration, such as one createTestNGLaunchConfiguration or runTestNGTests(configurationName=...) saved. "
              + "The name must be exact (names may contain commas, e.g. 'FooTest, ...'); a configuration of any other type is refused. "
              + "runTestNGTests without configurationName saves nothing, so there is nothing to clean up after it.",
          type = "object", outputType = LaunchConfigurationDeletedResponse.class)
    public LaunchConfigurationDeletedResponse deleteTestNGLaunchConfiguration(
            @ToolParam(name = "configurationName", description = "The exact name of the TestNG configuration to delete") String configurationName)
    {
        return testNGLaunchService.deleteLaunchConfiguration(configurationName);
    }

    @Tool(name = "createTestNGLaunchConfiguration",
          description = "Creates and saves a TestNG launch configuration - the one Eclipse's 'Run As > TestNG Test' saves - without launching it. "
              + "Requires the TestNG for Eclipse plug-in; without it nothing is saved and diagnostics carry TESTNG_LAUNCH_TYPE_MISSING. "
              + "Give exactly one target: className (one or more, comma-separated), packageName, suiteFile, or groups; methodName (one or more, comma-separated) narrows a single className to those methods. groups given with another target filters it to those groups instead of being the target (-groups), and excludeGroups leaves out the tests of those groups (-excludegroups); TestNG still runs the methods an included test depends on. "
              + "For groups, the test classes declaring them in @Test(groups=...) are found in the project and the projects it requires, and reported as groupClasses. "
              + "If a TestNG configuration of the same name exists it is updated in place (created=false); a configuration of any other type with that name is never overwritten (RESOURCE_ALREADY_EXISTS). "
              + "Run it with (eclipse-ide MCP server).runTestNGTests(configurationName=...), which returns per-test results, or launchConfiguration(configurationName=...), and find it later with listLaunchConfigurations(typeFilter='testng'). "
              + "As in the IDE, a method or class target also gets every test it depends on, transitively, through dependsOnMethods and dependsOnGroups (across classes too), in the same configuration; these are listed in dependencies, and entries that name no test TestNG runs - none, or a disabled one or one that is not a test - in unresolvedDependencies, on which TestNG stops the whole run (unless the test says ignoreMissingDependencies). As in the IDE, a package target adds none, and warnings names the groups its tests depend on, which the run will not add. Priority does not add tests - it only orders those selected.",
          type = "object", outputType = TestNGLaunchConfigurationResponse.class)
    public TestNGLaunchConfigurationResponse createTestNGLaunchConfiguration(
            @ToolParam(name = "projectName", description = "The Eclipse project containing the tests (use listProjects to find it)") String projectName,
            @ToolParam(name = "className", description = "One or more fully qualified test class names, comma-separated (e.g. 'com.example.FooTest')", required = false) String className,
            @ToolParam(name = "methodName", description = "One or more test method names within className, comma-separated (e.g. 'testCreate'). Requires exactly one className", required = false) String methodName,
            @ToolParam(name = "packageName", description = "Fully qualified package whose tests to run (e.g. 'com.example.service')", required = false) String packageName,
            @ToolParam(name = "suiteFile", description = "Project-relative path of a TestNG suite file (e.g. 'src/test/resources/testng.xml'), or the absolute path of one outside the project", required = false) String suiteFile,
            @ToolParam(name = "groups", description = "Comma-separated TestNG group names (e.g. 'smoke,fast'): the target on their own, a filter on another target", required = false) String groups,
            @ToolParam(name = "excludeGroups", description = "Optional comma-separated TestNG group names whose tests are left out (e.g. 'slow,integration')", required = false) String excludeGroups,
            @ToolParam(name = "configurationName", description = "Optional name for the configuration. Default follows the IDE: the simple class name, 'Class.method', 'package <name>', or '<project>_<suite path with dots>' for a suite; '<project> groups <names>' for groups", required = false) String configurationName,
            @ToolParam(name = "vmArgs", description = "Optional JVM arguments (e.g. '-Xmx512m -Dfoo=bar')", required = false) String vmArgs,
            @ToolParam(name = "programArgs", description = "Optional program arguments passed to TestNG", required = false) String programArgs)
    {
        return testNGLaunchService.createLaunchConfiguration(new TestNGLaunchService.Request(projectName, className,
                methodName, packageName, suiteFile, groups, excludeGroups, List.of(), configurationName, vmArgs, programArgs));
    }

    @Tool(name = "launchConfiguration", longExecution = true,
          description = "Launches an existing saved launch configuration by name, exactly as it would run from Eclipse's Run/Debug Configurations dialog (reusing its classpath, program/VM arguments, environment variables, working directory, and agent settings such as JRebel). Use listLaunchConfigurations to find the name. Unlike runJavaApplication/debugJavaApplication, this does NOT create a throwaway configuration. If timeout > 0, waits for the process to finish; if timeout = 0, launches in background and returns immediately. Reports status, exitCode (null when still running), timedOut, and separate stdout/stderr with truncation counts. For test launches, use the dedicated runJUnitTests (eclipse-ide), runJUnitPluginTests (eclipse-pde) or runTestNGTests (eclipse-ide) tools instead — they provide structured test results, per-test status, and polling support that this generic launcher does not. runTestNGTests also runs a saved TestNG configuration by name.",
          type = "object", outputType = LaunchResponse.class)
    public LaunchResponse launchConfiguration(
            @ToolParam(name = "configurationName", description = "The exact name of the launch configuration to launch (e.g., 'Run Snapshot App No Data Compass Local')") String configurationName,
            @ToolParam(name = "mode", description = "Launch mode: 'run' or 'debug'. Default: 'run'", required = false) String mode,
            @ToolParam(name = "timeout", type = "integer", description = "Timeout in seconds to wait for completion. Use 0 to launch in background without waiting. Default: 0", required = false) String timeout)
    {
        int timeoutSeconds = Optional.ofNullable(timeout).map(Integer::parseInt).orElse(0);
        String launchMode = Optional.ofNullable(mode).filter(m -> !m.isBlank()).orElse("run");
        return javaLaunchService.launchConfiguration(configurationName, launchMode, timeoutSeconds);
    }

    @Tool(name = "toggleBreakpoint",
          description = "Sets a line breakpoint at the given location, or removes the one already there. "
              + "action says which way it went - SET, REMOVED or NONE - so a caller never has to read that out of a sentence. "
              + "The location is validated first: status is TYPE_NOT_FOUND when the project resolves no such type (a breakpoint there would never bind) and INVALID_LINE when the line is past the end of the file; in both cases nothing is created. "
              + "The resulting breakpoint is reported in the same shape listBreakpoints returns, with projectName and a project-relative filePath.",
          type = "object", outputType = BreakpointResponse.class)
    public BreakpointResponse toggleBreakpoint(
            @ToolParam(name = "projectName", description = "The name of the project containing the source file") String projectName,
            @ToolParam(name = "typeName", description = "The fully qualified type name (e.g., 'com.example.Main')") String typeName,
            @ToolParam(name = "lineNumber", type = "integer", description = "The 1-based line number where the breakpoint should be set") String lineNumber)
    {
        return javaLaunchService.toggleBreakpoint(projectName, typeName, Integer.parseInt(lineNumber));
    }

    @Tool(name = "listBreakpoints",
          description = "Lists all breakpoints currently set in the workspace. "
              + "Each breakpoint reports projectName and a project-relative filePath, which the reading and editing tools take directly, plus typeName, a 1-based lineNumber, enabled, condition and hitCount. "
              + "kind says what it watches (LINE, METHOD, WATCHPOINT, EXCEPTION, CLASS_PREPARE, OTHER) and suspendPolicy whether a hit suspends only the THREAD that hit it or the whole VM. "
              + "A condition can be kept but switched off: conditionEnabled says whether it is checked, and conditionSuspendWhen whether it suspends when TRUE or when its value changes (VALUE_CHANGES). "
              + "Eclipse has no setting to ignore a condition that fails to compile or throws: such a condition always suspends the thread and opens a 'Conditional Breakpoint Error' dialog in the IDE. "
              + "skipAllBreakpoints is true when Eclipse's Skip All Breakpoints switch is on, and then no breakpoint suspends anything. "
              + "No breakpoints is an empty breakpoints list with totalBreakpoints = 0, not a message.",
          type = "object", outputType = BreakpointsResponse.class)
    public BreakpointsResponse listBreakpoints()
    {
        return javaLaunchService.listBreakpoints();
    }

    @Tool(name = "setBreakpointEnabled",
          description = "Enables or disables the line breakpoint at a type and line, keeping it with its condition, hit count and suspend policy - what ticking or unticking it in the Breakpoints view does. "
              + "Use it instead of toggleBreakpoint or removeAllBreakpoints when a breakpoint is in the way: the user's breakpoint survives and can be switched back on. "
              + "action is ENABLED or DISABLED, and the summary says whether it was already so. status is BREAKPOINT_NOT_FOUND when no breakpoint is at that line; nothing is created. "
              + "A thread already suspended at the breakpoint stays suspended; resume it with resumeDebug.",
          type = "object", outputType = BreakpointResponse.class)
    public BreakpointResponse setBreakpointEnabled(
            @ToolParam(name = "projectName", description = "The project the breakpoint is in, as listBreakpoints reports it; echoed back in the result", required = false) String projectName,
            @ToolParam(name = "typeName", description = "The fully qualified type name, as listBreakpoints reports it (e.g., 'com.example.Main')") String typeName,
            @ToolParam(name = "lineNumber", type = "integer", description = "The 1-based line number of the breakpoint") String lineNumber,
            @ToolParam(name = "enabled", type = "boolean", description = "true to enable the breakpoint, false to disable it") String enabled)
    {
        return javaLaunchService.setBreakpointEnabled(projectName, typeName, Integer.parseInt(lineNumber),
                Boolean.parseBoolean(enabled));
    }

    @Tool(name = "setSkipAllBreakpoints",
          description = "Turns Eclipse's Skip All Breakpoints switch on or off - the toolbar button of the Breakpoints view. While it is on no breakpoint suspends anything, whatever its own enabled state; listBreakpoints reports it as skipAllBreakpoints. "
              + "Every breakpoint keeps its enabled state, condition and hit count, so turning it off brings back exactly what was there. "
              + "The user may have turned it on on purpose to get past standing breakpoints: when one breakpoint is in the way, prefer setBreakpointEnabled, and when you change this switch for your own work, put it back to wasSkipping when you are done. "
              + "skipAllBreakpoints is where the switch is now, wasSkipping where it was, and changed whether this call moved it.",
          type = "object", outputType = SkipAllBreakpointsResponse.class)
    public SkipAllBreakpointsResponse setSkipAllBreakpoints(
            @ToolParam(name = "skip", type = "boolean", description = "true to skip all breakpoints, false to let enabled breakpoints suspend again") String skip)
    {
        return javaLaunchService.setSkipAllBreakpoints(Boolean.parseBoolean(skip));
    }

    @Tool(name = "removeAllBreakpoints",
          description = "Removes breakpoints from the workspace. Without projectNames (or with a blank value) every breakpoint is removed. "
              + "With projectNames only breakpoints whose source project is one of the named open projects are removed; breakpoints in other projects and breakpoints whose project cannot be resolved are left alone. "
              + "projectNames are comma-separated exact names of open projects (use listProjects); an unknown or closed name is rejected before anything is removed. "
              + "The result says how many breakpoints were removed and, when scoped, how many breakpoints outside the named projects were left.",
          type = "object")
    public String removeAllBreakpoints(
            @ToolParam(name = "projectNames",
                       description = "Comma-separated exact names of open projects whose breakpoints to remove (use listProjects to find them). Omit or leave blank to remove every breakpoint in the workspace",
                       required = false) String projectNames)
    {
        return javaLaunchService.removeAllBreakpoints( projectNames );
    }

    @Tool(name = "getStackTrace",
          description = "Gets the stack trace of every thread of a debug session, plus the local variables of the top frame. "
              + "Each frame reports declaringType, methodName, projectName and a project-relative filePath with a 1-based lineNumber, so it can be opened with the reading tools; a frame outside the workspace, such as a JRE or library frame, reports no path. "
              + "sessionFound says whether any debug session matched and anyThreadSuspended whether the program is stopped at a breakpoint - neither is an error.",
          type = "object", outputType = StackTraceResponse.class)
    public StackTraceResponse getStackTrace(
            @ToolParam(name = "nameOrClass", description = "A substring to match against the debug session name or main class") String nameOrClass)
    {
        return javaLaunchService.getStackTrace(nameOrClass);
    }

    /** The wait applied when the caller names none, for the four tools that move a program. */
    private static final int DEFAULT_STEP_TIMEOUT_SECONDS = 10;

    private static final String STEP_RESULT_DESCRIPTION =
            "Returns the location the program is at afterwards, not a confirmation: frame carries declaringType, methodName, "
          + "projectName, a project-relative filePath, a 1-based lineNumber and the frame's local variables, so no follow-up getStackTrace is needed. "
          + "status is SUSPENDED when it stopped again, TERMINATED when the program ended, TIMED_OUT when it had not stopped within the timeout (retryable), "
          + "RUNNING when timeout was 0 and nothing was waited for, NO_SUSPENDED_THREAD / THREAD_NOT_FOUND when there was nothing to act on, "
          + "and SESSION_NOT_FOUND when no debug session matched - which a caller must never read as success. threadName names the thread acted on.";

    @Tool(name = "resumeDebug", longExecution = true, inlineWaitParam = "",
          description = "Resumes a suspended debug session and waits for it to stop at the next breakpoint. " + STEP_RESULT_DESCRIPTION,
          type = "object", outputType = StepResponse.class)
    public StepResponse resumeDebug(
            @ToolParam(name = "nameOrClass", description = "A substring to match against the debug session name or main class") String nameOrClass,
            @ToolParam(name = "threadName", description = "Optional: the thread to resume. Omit to resume the whole session", required = false) String threadName,
            @ToolParam(name = "timeout", type = "integer", description = "Seconds to wait for the next suspend. Use 0 to resume without waiting. Default: 10", required = false) String timeout)
    {
        return javaLaunchService.resumeDebug(nameOrClass, threadName, stepTimeout(timeout));
    }

    @Tool(name = "stepOver", longExecution = true, inlineWaitParam = "",
          description = "Steps over the current line in a suspended debug session, executing it without entering method calls. " + STEP_RESULT_DESCRIPTION,
          type = "object", outputType = StepResponse.class)
    public StepResponse stepOver(
            @ToolParam(name = "nameOrClass", description = "A substring to match against the debug session name or main class") String nameOrClass,
            @ToolParam(name = "threadName", description = "Optional: the thread to step. Omit to take the first suspended thread", required = false) String threadName,
            @ToolParam(name = "timeout", type = "integer", description = "Seconds to wait for the step to complete. Use 0 not to wait. Default: 10", required = false) String timeout)
    {
        return javaLaunchService.stepOver(nameOrClass, threadName, stepTimeout(timeout));
    }

    @Tool(name = "stepInto", longExecution = true, inlineWaitParam = "",
          description = "Steps into the method call at the current line in a suspended debug session. " + STEP_RESULT_DESCRIPTION,
          type = "object", outputType = StepResponse.class)
    public StepResponse stepInto(
            @ToolParam(name = "nameOrClass", description = "A substring to match against the debug session name or main class") String nameOrClass,
            @ToolParam(name = "threadName", description = "Optional: the thread to step. Omit to take the first suspended thread", required = false) String threadName,
            @ToolParam(name = "timeout", type = "integer", description = "Seconds to wait for the step to complete. Use 0 not to wait. Default: 10", required = false) String timeout)
    {
        return javaLaunchService.stepInto(nameOrClass, threadName, stepTimeout(timeout));
    }

    @Tool(name = "stepReturn", longExecution = true, inlineWaitParam = "",
          description = "Runs until the current method returns to its caller, in a suspended debug session. " + STEP_RESULT_DESCRIPTION,
          type = "object", outputType = StepResponse.class)
    public StepResponse stepReturn(
            @ToolParam(name = "nameOrClass", description = "A substring to match against the debug session name or main class") String nameOrClass,
            @ToolParam(name = "threadName", description = "Optional: the thread to step. Omit to take the first suspended thread", required = false) String threadName,
            @ToolParam(name = "timeout", type = "integer", description = "Seconds to wait for the step to complete. Use 0 not to wait. Default: 10", required = false) String timeout)
    {
        return javaLaunchService.stepReturn(nameOrClass, threadName, stepTimeout(timeout));
    }

    private int stepTimeout( String timeout )
    {
        return Optional.ofNullable( timeout ).filter( t -> !t.isBlank() )
                .map( Integer::parseInt ).orElse( DEFAULT_STEP_TIMEOUT_SECONDS );
    }

    @Tool(name = "evaluateExpression",
          description = "Evaluates a Java expression in a suspended debug frame. The application must be stopped at a breakpoint. "
              + "value and declaredType are separate fields, so a result whose toString() contains a parenthesis is still readable, and nullResult distinguishes the null reference from a String holding \"null\". "
              + "status is OK only when there is a value: COMPILE_ERROR puts the compiler's own messages in errorMessages, EVALUATION_FAILED means the expression threw, "
              + "and TIMED_OUT / NO_SUSPENDED_THREAD / THREAD_NOT_FOUND / SESSION_NOT_FOUND each say why there is none. "
              + "threadName and frame name the context the expression was evaluated in.",
          type = "object", outputType = EvaluationResponse.class)
    public EvaluationResponse evaluateExpression(
            @ToolParam(name = "nameOrClass", description = "A substring to match against the debug session name or main class") String nameOrClass,
            @ToolParam(name = "expression", description = "The Java expression to evaluate (e.g., 'myList.size()', 'x + y', 'this.toString()')") String expression,
            @ToolParam(name = "threadName", description = "Optional: the suspended thread whose top frame to evaluate in. Omit to take the first suspended thread", required = false) String threadName)
    {
        return javaLaunchService.evaluateExpression(nameOrClass, expression, threadName);
    }

    @Tool(name = "setConditionalBreakpoint",
          description = "Sets a breakpoint that only triggers when a condition evaluates to true, replacing any breakpoint already at that location. "
              + "The condition comes back in its own field of the reported breakpoint, so a condition containing ':' no longer has to be recovered by splitting a sentence. "
              + "action is SET or REPLACED. The location is validated first: TYPE_NOT_FOUND or INVALID_LINE means nothing was created.",
          type = "object", outputType = BreakpointResponse.class)
    public BreakpointResponse setConditionalBreakpoint(
            @ToolParam(name = "projectName", description = "The name of the project containing the source file") String projectName,
            @ToolParam(name = "typeName", description = "The fully qualified type name (e.g., 'com.example.Main')") String typeName,
            @ToolParam(name = "lineNumber", type = "integer", description = "The 1-based line number where the breakpoint should be set") String lineNumber,
            @ToolParam(name = "condition", description = "A Java boolean expression (e.g., 'i > 100', 'name.equals(\"test\")')") String condition,
            @ToolParam(name = "hitCount", type = "integer", description = "Optional: breakpoint triggers only after being hit N times. Default: 0 (disabled)", required = false) String hitCount)
    {
        int hitCountInt = Optional.ofNullable(hitCount).map(Integer::parseInt).orElse(0);
        return javaLaunchService.setConditionalBreakpoint(projectName, typeName,
                Integer.parseInt(lineNumber), condition, hitCountInt);
    }

    @Tool(name = "hotCodeReplace", longExecution = true,
          description = "Rebuilds the debugged project and reports whether the new bytecode actually reached the running JVM - the observed outcome, not that a build was triggered. "
              + "status is SUCCEEDED when the VM took it, OBSOLETE_METHODS when it did but frames already on the stack still run the old code, FAILED when the VM refused (a schema change: the running code is unchanged), "
              + "NOT_SUPPORTED when the VM cannot hot swap at all, IN_SYNC when nothing needed replacing, and TIMED_OUT when the VM is out of sync and reported nothing. "
              + "projectName is the project that was rebuilt; null means the launch named none and the whole workspace was built.",
          type = "object", outputType = HotCodeReplaceResponse.class)
    public HotCodeReplaceResponse hotCodeReplace(
            @ToolParam(name = "nameOrClass", description = "A substring to match against the debug session name or main class") String nameOrClass)
    {
        return javaLaunchService.hotCodeReplace(nameOrClass);
    }
}
