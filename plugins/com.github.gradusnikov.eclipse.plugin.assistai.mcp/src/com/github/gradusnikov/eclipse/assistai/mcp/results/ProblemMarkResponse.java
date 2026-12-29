package com.github.gradusnikov.eclipse.assistai.mcp.results;

/**
 * The problem baseline {@code markProblems} took.
 * <p>
 * The baseline lives in memory for the current Eclipse session; a later
 * {@code getCompilationErrors} with {@code sinceMark=true} suppresses the problems it
 * covers and reports only new ones. Each {@code markProblems} call replaces the
 * previous baseline.
 *
 * @param markedAt when the mark was taken, in ISO-8601 UTC
 * @param markedAtEpochMillis the same instant as epoch milliseconds
 * @param totalProblems how many workspace problems the baseline covers
 * @param errorCount how many of them are errors
 * @param warningCount how many of them are warnings
 * @param infoCount how many of them are infos
 */
public record ProblemMarkResponse(
    String markedAt,
    long markedAtEpochMillis,
    int totalProblems,
    int errorCount,
    int warningCount,
    int infoCount
)
{
}
