package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * The outcome of closing or deleting a workspace project.
 * <p>
 * Closing and deleting are the two ways a project leaves the state the other tools
 * need, and they differ in what happens to the files: a closed project is still on
 * disk and {@code openProject} brings it back, while a deleted one is gone from the
 * workspace and - depending on the caller's choice - may also be gone from disk.
 * {@link Status} names those outcomes, so a caller never has to read a sentence to
 * tell "it was already closed" from "it was deleted".
 * <p>
 * {@link #deletedContents()} is the one field a status cannot imply on its own: it is
 * false when {@code deleteProject} kept the directory, true when it removed it, and
 * null when nothing was deleted at all - a close, or a failure.
 *
 * @param projectName the name {@code listProjects} reported before the call. Null when
 *            no project of that name exists, because a caller must not address one
 * @param location where the project's content lives on disk, read before the delete:
 *            after {@link Status#DELETED_WITH_CONTENTS} that directory no longer exists
 * @param deletedContents whether the directory and its content were deleted together
 *            with the workspace entry; false when they were kept, null when the call
 *            deleted nothing
 */
public record ProjectLifecycleResponse(
    Status status,
    String projectName,
    String location,
    Boolean deletedContents,
    List<Diagnostic> diagnostics
)
{
    public enum Status
    {
        /** The project was open and is now closed. Its files are still on disk. */
        CLOSED,
        /** The project was already closed. Nothing was changed, which is an answer, not a failure. */
        ALREADY_CLOSED,
        /** The project left the workspace; its directory and files were kept. */
        DELETED,
        /** The project left the workspace and its directory was deleted as well. */
        DELETED_WITH_CONTENTS,
        /** Nothing was closed or deleted - see diagnostics. */
        FAILED
    }

    public static ProjectLifecycleResponse of( Status status, String projectName, String location,
            Boolean deletedContents )
    {
        return new ProjectLifecycleResponse( status, projectName, location, deletedContents, Diagnostic.none() );
    }

    /**
     * Nothing was closed or deleted.
     * <p>
     * {@code projectName} is echoed only when the project existed and the workspace
     * refused to act on it; it stays null when there is no project of that name, so a
     * caller does not address one that does not exist.
     */
    public static ProjectLifecycleResponse failed( String projectName, Diagnostic diagnostic )
    {
        return new ProjectLifecycleResponse( Status.FAILED, projectName, null, null, List.of( diagnostic ) );
    }
}
