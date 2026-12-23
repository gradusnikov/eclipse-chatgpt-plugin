package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * The outcome of packaging compiled project output into a JAR file.
 * <p>
 * {@link Status#EXPORTED} means the file at {@link #outputPath()} is the complete
 * archive; {@link Status#FAILED} means nothing was written and {@link #diagnostics()}
 * says why. The archive is built in a temporary file beside {@code outputPath} and
 * moved into place only when complete, so any failure - an unknown or closed project,
 * an output folder with nothing packable in it, a failed write - leaves an existing
 * file at {@code outputPath} untouched.
 * <p>
 * {@link #overwritten()} is the one fact the status cannot imply on its own: it is
 * false when the file was newly created, true when an existing file was replaced, and
 * null when nothing was written at all.
 *
 * @param outputPath the absolute path of the JAR, echoed so a caller need not repeat the
 *            argument that produced this result
 * @param overwritten whether an existing file at {@code outputPath} was replaced; null
 *            when nothing was written
 * @param sizeBytes the size of the written file on disk, or 0 when nothing was written
 * @param entryCount the number of entries in the JAR, including
 *            {@code META-INF/MANIFEST.MF}, or 0 when nothing was written
 * @param diagnostics why the export failed; empty when {@link Status#EXPORTED}
 */
public record JarExportResponse(
    Status status,
    String outputPath,
    Boolean overwritten,
    long sizeBytes,
    int entryCount,
    List<Diagnostic> diagnostics
)
{
    public enum Status
    {
        /** The JAR was written to outputPath. */
        EXPORTED,
        /** Nothing was written - see diagnostics. */
        FAILED
    }

    public static JarExportResponse exported( String outputPath, boolean overwritten, long sizeBytes, int entryCount )
    {
        return new JarExportResponse( Status.EXPORTED, outputPath, overwritten, sizeBytes, entryCount,
                Diagnostic.none() );
    }

    /**
     * Nothing was written.
     * <p>
     * {@code overwritten} stays null because there is no answer to "was a file
     * replaced?": the question is only reached once the archive is being written.
     */
    public static JarExportResponse failed( String outputPath, Diagnostic diagnostic )
    {
        return new JarExportResponse( Status.FAILED, outputPath, null, 0, 0, List.of( diagnostic ) );
    }
}
