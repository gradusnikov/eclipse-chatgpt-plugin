package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * The result of compiling project-relative Java files in memory with JDT, without
 * building the project or touching its markers.
 * <p>
 * Every requested path has an entry in {@link #files()}, in request order. A file is
 * {@code analyzed} only when its private working copy was reconciled with problem
 * detection before the call's deadline; otherwise it reports {@code analyzed=false}
 * with either a {@link SkipReason} or {@code timedOut=true}. One skipped or timed-out
 * file does not hide the results of the others.
 * <p>
 * Totals count the problems that passed {@code minSeverity}, before
 * {@code maxProblemsPerFile} cuts a file's listing, so "are there errors?" stays
 * answerable from a shortened reply. Within a file, problems are sorted by line, then
 * column. These problems carry no marker id and no quick fixes: nothing was built, no
 * marker was written, and the files on disk were not changed. JDT's reconciler omits
 * unused-import warnings from a file that has a mandatory error, and task markers such
 * as TODO comments are not compiler problems and are not listed. Cancelling the
 * operation yields no result.
 *
 * @param projectName the project whose files were linted, echoed back
 * @param files one entry per requested path, in request order
 * @param totalProblems every problem of the listed files that passed {@code minSeverity},
 *            before per-file truncation; the sum of the three severity counts
 * @param complete true only when every requested file was analyzed
 * @param diagnostics why the call failed; empty when it ran, even if files were skipped
 *            or timed out
 */
public record LintFilesResponse(
    String projectName,
    List<FileResult> files,
    int totalProblems,
    int errorCount,
    int warningCount,
    int infoCount,
    boolean complete,
    List<Diagnostic> diagnostics
)
{
    /**
     * One requested file: compiled, skipped, or left unfinished by the deadline.
     *
     * @param filePath the normalised project-relative path, or the request as given when
     *            it could not be normalised
     * @param analyzed true only when the in-memory reconcile finished before the deadline
     * @param timedOut true when the file was not reached, or was still compiling, when
     *            the call's deadline passed
     * @param skippedReason why the file was not compiled; null when it was analyzed or
     *            timed out
     * @param truncated whether {@code maxProblemsPerFile} cut the problem listing
     * @param problems problems that passed {@code minSeverity}, sorted by line then
     *            column; empty unless {@code analyzed}
     */
    public record FileResult(
        String filePath,
        boolean analyzed,
        boolean timedOut,
        SkipReason skippedReason,
        boolean truncated,
        List<Problem> problems
    )
    {
    }

    /**
     * One JDT compiler problem found on a file's saved content.
     *
     * @param severity the compiler's severity, at or above the requested minimum
     * @param line 1-based line in the saved file
     * @param column 1-based column on {@code line}
     * @param message the compiler's message
     * @param problemId JDT's internal problem id, the constant from
     *            {@code org.eclipse.jdt.core.compiler.IProblem}; null when it carries none
     */
    public record Problem(
        CompilationProblemsResponse.Severity severity,
        int line,
        int column,
        String message,
        Integer problemId
    )
    {
    }

    /** Why a requested path was not compiled. */
    public enum SkipReason
    {
        /** The path names no file in the project. */
        FILE_NOT_FOUND,
        /** The file exists but is not a .java file. */
        NOT_JAVA_FILE,
        /** The path is absolute, drive-qualified or escapes the project root. */
        PATH_OUTSIDE_PROJECT,
        /** The project is not a Java project, so there is no Java model to reconcile. */
        NOT_IN_JAVA_PROJECT,
        /** The saved file could not be read or its compilation unit could not be prepared. */
        UNREADABLE_FILE
    }

    public static LintFilesResponse of( String projectName, List<FileResult> files, int totalProblems,
            int errorCount, int warningCount, int infoCount )
    {
        List<FileResult> copy = List.copyOf( files );
        boolean complete = !copy.isEmpty() && copy.stream().allMatch( FileResult::analyzed );
        return new LintFilesResponse( projectName, copy, totalProblems, errorCount, warningCount, infoCount,
                complete, Diagnostic.none() );
    }

    /** The call failed before any file could be linted; {@code files} is empty. */
    public static LintFilesResponse failed( String projectName, Diagnostic diagnostic )
    {
        return new LintFilesResponse( projectName, List.of(), 0, 0, 0, 0, false, List.of( diagnostic ) );
    }
}
