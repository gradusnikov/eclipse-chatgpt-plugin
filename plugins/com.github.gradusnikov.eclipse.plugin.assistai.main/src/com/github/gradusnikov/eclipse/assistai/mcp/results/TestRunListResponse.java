package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.RunStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestSummary;

/**
 * The test runs in the history of Eclipse's JUnit view, newest first, whoever started them.
 */
public record TestRunListResponse(
    int totalRuns,
    List<TestRun> runs,
    String summaryText
)
{
    /**
     * One run.
     *
     * @param runId what getTestRunResults takes; null for a run whose tests have not
     *            started, which has no results yet
     * @param name the launch configuration, or for an imported file the name in the file
     * @param projectName null when the run names no project in the workspace
     * @param imported read from a results file rather than run by Eclipse
     * @param startedAt ISO-8601 in UTC; null for an imported run and for one that never started
     * @param summary the tests that finished
     * @param plannedTests the tests the run set out to do, so a stopped run shows what is missing
     */
    public record TestRun(
        String runId,
        String name,
        String projectName,
        RunStatus status,
        boolean imported,
        String startedAt,
        TestSummary summary,
        int plannedTests
    )
    {
    }

    public static TestRunListResponse of( List<TestRun> runs )
    {
        String summary = runs.isEmpty()
                ? "The JUnit view has no test runs. Its history starts empty when Eclipse starts."
                : runs.size() + ( runs.size() == 1 ? " test run" : " test runs" ) + " in the JUnit view, newest first.";
        return new TestRunListResponse( runs.size(), List.copyOf( runs ), summary );
    }
}
