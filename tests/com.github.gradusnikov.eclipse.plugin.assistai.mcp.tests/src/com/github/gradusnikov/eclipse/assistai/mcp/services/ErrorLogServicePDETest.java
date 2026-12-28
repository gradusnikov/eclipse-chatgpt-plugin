package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.McpJson;
import com.github.gradusnikov.eclipse.assistai.mcp.McpOutputSchemas;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory.ToolBinding;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory.ToolCallOutcome;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolExecutor;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.UserPrompter;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogClearResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogMarkResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogResponse.Entry;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogSeverity;
import com.github.gradusnikov.eclipse.assistai.mcp.results.ErrorLogStatusResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.SchemaTypes;
import com.github.gradusnikov.eclipse.assistai.mcp.servers.EclipseIntegrationsMcpServer;

import io.modelcontextprotocol.spec.McpSchema;

/**
 * Reading, marking and clearing a fixture Error Log, and the tool declarations over it.
 */
@Timeout( 60 )
public class ErrorLogServicePDETest
{
    private Path tempDir;
    private Path logFile;
    private ErrorLogService service;

    @BeforeEach
    public void setUp() throws IOException
    {
        tempDir = Files.createTempDirectory( "errorLogServiceTest" );
        logFile = tempDir.resolve( ".log" );
        service = new ErrorLogService( logFile );
    }

    @AfterEach
    public void tearDown() throws IOException
    {
        if ( tempDir == null || !Files.exists( tempDir ) )
        {
            return;
        }
        try ( Stream<Path> walk = Files.walk( tempDir ) )
        {
            for ( Path entry : walk.sorted( Comparator.reverseOrder() ).toList() )
            {
                Files.deleteIfExists( entry );
            }
        }
    }

    @Test
    public void parsesEntriesOldestFirstMappingSeveritiesMessagesAndStacks() throws IOException
    {
        writeLog( "!SESSION 2026-12-28 10:00:00.000 -----------------------------------------------\n"
                + "eclipse.buildId=1.0.0\n"
                + "java.version=21\n"
                + "!ENTRY org.example.alpha 4 0 2026-12-28 10:00:01.000\n"
                + "!MESSAGE Something failed\n"
                + "!STACK 0\n"
                + "java.lang.RuntimeException: boom\n"
                + "\tat org.example.Alpha.run(Alpha.java:12)\n"
                + "\tat org.example.Main.main(Main.java:5)\n"
                + "!ENTRY org.example.beta 2 10035 2026-12-28 10:00:02.500\n"
                + "!MESSAGE Warning line one\n"
                + "continuation of the warning\n"
                + "!STACK 0\n"
                + "java.lang.IllegalStateException: warn\n"
                + "\tat org.example.Beta.warn(Beta.java:7)\n"
                + "!ENTRY org.example.gamma 1 0 2026-12-28 10:00:03.750\n"
                + "!MESSAGE Informational note\n"
                + "!ENTRY org.example.delta 8 0 2026-12-28 10:00:04.000\n"
                + "!MESSAGE Cancelled task\n"
                + "!ENTRY org.example.eps 0 0 2026-12-28 10:00:05.000\n"
                + "!MESSAGE Unknown severity code\n" );

        ErrorLogResponse response = service.getErrorLog( null, null, null, null );

        assertEquals( List.of(), response.diagnostics() );
        assertEquals( 5, response.totalEntries() );
        assertEquals( 5, response.matchedEntries() );
        assertFalse( response.truncated() );
        assertFalse( response.sinceMark() );
        assertEquals( 5, response.entries().size() );

        Entry first = response.entries().get( 0 );
        assertEquals( "2026-12-28 10:00:01.000", first.time() );
        assertEquals( ErrorLogSeverity.ERROR, first.severity() );
        assertEquals( "org.example.alpha", first.plugin() );
        assertEquals( 0, first.code() );
        assertEquals( "Something failed", first.message() );
        assertEquals( "java.lang.RuntimeException: boom\n\tat org.example.Alpha.run(Alpha.java:12)\n"
                + "\tat org.example.Main.main(Main.java:5)", first.stack() );
        assertFalse( first.stackTruncated() );

        Entry second = response.entries().get( 1 );
        assertEquals( "2026-12-28 10:00:02.500", second.time() );
        assertEquals( ErrorLogSeverity.WARNING, second.severity() );
        assertEquals( "org.example.beta", second.plugin() );
        assertEquals( 10035, second.code() );
        assertEquals( "Warning line one\ncontinuation of the warning", second.message() );
        assertEquals( "java.lang.IllegalStateException: warn\n\tat org.example.Beta.warn(Beta.java:7)",
                second.stack() );

        Entry third = response.entries().get( 2 );
        assertEquals( ErrorLogSeverity.INFO, third.severity() );
        assertEquals( "org.example.gamma", third.plugin() );
        assertEquals( "Informational note", third.message() );
        assertNull( third.stack() );

        assertEquals( ErrorLogSeverity.CANCEL, response.entries().get( 3 ).severity() );
        assertEquals( "org.example.delta", response.entries().get( 3 ).plugin() );
        assertEquals( "Cancelled task", response.entries().get( 3 ).message() );
        assertEquals( ErrorLogSeverity.UNKNOWN, response.entries().get( 4 ).severity() );
        assertEquals( "org.example.eps", response.entries().get( 4 ).plugin() );
        assertEquals( "Unknown severity code", response.entries().get( 4 ).message() );
    }

    @Test
    public void malformedLinesAreTolerated() throws IOException
    {
        writeLog( "random text before any entry\n"
                + "!MESSAGE orphan message\n"
                + "!STACK 0\n"
                + "orphan stack line\n"
                + "!ENTRY incomplete\n"
                + "!ENTRY org.example.bad x 0 2026-12-28 10:00:00.000\n"
                + "!MESSAGE not attached to a valid entry\n"
                + "!ENTRY org.example.ok 4 7 2026-12-28 11:00:00.000\n"
                + "!MESSAGE Fine entry\n"
                + "!STACK 0\n"
                + "at ok(Ok.java:1)\n" );

        ErrorLogResponse response = service.getErrorLog( null, null, null, null );

        assertEquals( List.of(), response.diagnostics() );
        assertEquals( 1, response.totalEntries() );
        Entry entry = response.entries().get( 0 );
        assertEquals( "2026-12-28 11:00:00.000", entry.time() );
        assertEquals( ErrorLogSeverity.ERROR, entry.severity() );
        assertEquals( "org.example.ok", entry.plugin() );
        assertEquals( 7, entry.code() );
        assertEquals( "Fine entry", entry.message() );
        assertEquals( "at ok(Ok.java:1)", entry.stack() );
    }

    @Test
    public void severityFilterIsCaseInsensitiveAndRejectsOtherValues() throws IOException
    {
        writeLog( entry( "p.err", 4, 0, "2026-12-28 10:00:01.000", "error", "at e(E.java:1)" )
                + entry( "p.warn", 2, 0, "2026-12-28 10:00:02.000", "warning", "at w(W.java:1)" )
                + entry( "p.info", 1, 0, "2026-12-28 10:00:03.000", "info" )
                + entry( "p.cancel", 8, 0, "2026-12-28 10:00:04.000", "cancel" ) );

        ErrorLogResponse errors = service.getErrorLog( null, "error", null, null );
        assertEquals( List.of(), errors.diagnostics() );
        assertEquals( List.of( ErrorLogSeverity.ERROR ),
                errors.entries().stream().map( Entry::severity ).toList() );
        assertEquals( "p.err", errors.entries().get( 0 ).plugin() );
        assertEquals( 4, errors.totalEntries() );
        assertEquals( 1, errors.matchedEntries() );
        assertFalse( errors.truncated() );

        ErrorLogResponse warnings = service.getErrorLog( null, "Warning", null, null );
        assertEquals( List.of( ErrorLogSeverity.WARNING ),
                warnings.entries().stream().map( Entry::severity ).toList() );

        ErrorLogResponse infos = service.getErrorLog( null, " INFO ", null, null );
        assertEquals( List.of( ErrorLogSeverity.INFO ), infos.entries().stream().map( Entry::severity ).toList() );

        for ( String invalid : List.of( "CANCEL", "UNKNOWN", "ALL", "bogus" ) )
        {
            ErrorLogResponse failed = service.getErrorLog( null, invalid, null, null );
            assertTrue( failed.entries().isEmpty(), invalid );
            assertEquals( DiagnosticCode.VALIDATION_ERROR, failed.diagnostics().get( 0 ).code(), invalid );
            assertEquals( 0, failed.totalEntries() );
        }
    }

    @Test
    public void maxEntriesDefaultsTo50CapsAt500AndSelectsTheNewest() throws IOException
    {
        StringBuilder fixture = new StringBuilder();
        for ( int i = 0; i < 520; i++ )
        {
            fixture.append( entry( "p." + i, 4, 0, "2026-12-28 10:00:00.000", "message " + i ) );
        }
        writeLog( fixture.toString() );

        ErrorLogResponse byDefault = service.getErrorLog( null, null, null, null );
        assertEquals( 520, byDefault.totalEntries() );
        assertEquals( 520, byDefault.matchedEntries() );
        assertTrue( byDefault.truncated() );
        assertEquals( 50, byDefault.entries().size() );
        assertEquals( "p.470", byDefault.entries().get( 0 ).plugin(), "the newest 50 are listed oldest first" );
        assertEquals( "p.519", byDefault.entries().get( 49 ).plugin() );

        ErrorLogResponse capped = service.getErrorLog( "1000", null, null, null );
        assertEquals( 500, capped.entries().size() );
        assertTrue( capped.truncated() );
        assertEquals( "p.20", capped.entries().get( 0 ).plugin() );
        assertEquals( "p.519", capped.entries().get( 499 ).plugin() );

        ErrorLogResponse three = service.getErrorLog( "3", null, null, null );
        assertEquals( List.of( "p.517", "p.518", "p.519" ),
                three.entries().stream().map( Entry::plugin ).toList() );
        assertEquals( 520, three.totalEntries() );
        assertEquals( 520, three.matchedEntries() );
        assertTrue( three.truncated() );

        for ( String invalid : List.of( "0", "-5", "abc" ) )
        {
            ErrorLogResponse failed = service.getErrorLog( invalid, null, null, null );
            assertTrue( failed.entries().isEmpty(), invalid );
            assertEquals( DiagnosticCode.VALIDATION_ERROR, failed.diagnostics().get( 0 ).code(), invalid );
        }
    }

    @Test
    public void sinceMarkReturnsOnlyNewEntriesAndWithoutAMarkReturnsAll() throws IOException
    {
        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" )
                + entry( "p.two", 2, 0, "2026-12-28 10:00:02.000", "second" ) );

        ErrorLogResponse beforeMark = service.getErrorLog( null, null, null, "true" );
        assertEquals( 2, beforeMark.entries().size() );
        assertFalse( beforeMark.sinceMark(), "with no mark set the whole log is returned" );
        assertEquals( List.of(), beforeMark.diagnostics() );

        ErrorLogMarkResponse marked = service.markErrorLog();
        assertEquals( List.of(), marked.diagnostics() );
        assertNotNull( marked.mark() );
        assertEquals( 2, marked.mark().entryCount() );
        assertEquals( Files.size( logFile ), marked.mark().sizeBytes() );
        assertFalse( marked.mark().markedAt().isBlank() );
        assertTrue( marked.mark().markedAtEpochMillis() > 0 );

        appendLog( entry( "p.three", 1, 0, "2026-12-28 10:00:03.000", "third" ) );

        ErrorLogResponse afterMark = service.getErrorLog( null, null, null, "true" );
        assertTrue( afterMark.sinceMark() );
        assertEquals( 1, afterMark.entries().size() );
        assertEquals( "p.three", afterMark.entries().get( 0 ).plugin() );
        assertEquals( 3, afterMark.totalEntries() );
        assertEquals( 1, afterMark.matchedEntries() );
        assertFalse( afterMark.truncated() );

        ErrorLogResponse whole = service.getErrorLog( null, null, null, "false" );
        assertEquals( 3, whole.entries().size() );
        assertFalse( whole.sinceMark() );

        ErrorLogResponse invalid = service.getErrorLog( null, null, null, "maybe" );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, invalid.diagnostics().get( 0 ).code() );
    }

    @Test
    public void sinceMarkStartsFromTheBeginningWhenTheFileShrankOrLostEntries() throws IOException
    {
        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" )
                + entry( "p.two", 4, 0, "2026-12-28 10:00:02.000", "second" )
                + entry( "p.three", 4, 0, "2026-12-28 10:00:03.000", "third" ) );
        assertEquals( 3, service.markErrorLog().mark().entryCount() );

        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" ) );
        ErrorLogResponse afterShrink = service.getErrorLog( null, null, null, "true" );
        assertFalse( afterShrink.sinceMark() );
        assertEquals( 1, afterShrink.entries().size() );
        assertEquals( "p.one", afterShrink.entries().get( 0 ).plugin() );
        assertNull( service.getErrorLogStatus().currentMark(), "an invalid mark is discarded, not kept" );

        // Rewrite the three entries, mark again, then drop to two entries while growing
        // past the marked size: only the count below the mark reveals the replacement.
        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" )
                + entry( "p.two", 4, 0, "2026-12-28 10:00:02.000", "second" )
                + entry( "p.three", 4, 0, "2026-12-28 10:00:03.000", "third" ) );
        long markedSize = service.markErrorLog().mark().sizeBytes();
        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" )
                + entry( "p.two", 4, 0, "2026-12-28 10:00:02.000", "second" )
                + "!MESSAGE " + "x".repeat( (int) markedSize ) + "\n" );
        assertTrue( Files.size( logFile ) >= markedSize );

        ErrorLogResponse afterCountDrop = service.getErrorLog( null, null, null, "true" );
        assertFalse( afterCountDrop.sinceMark() );
        assertEquals( 2, afterCountDrop.entries().size() );
        assertEquals( "p.one", afterCountDrop.entries().get( 0 ).plugin() );
        assertNull( service.getErrorLogStatus().currentMark(), "a count below the mark discards it too" );
    }

    @Test
    public void shrunkLogDiscardsTheMarkAndARegrowStartsFromTheBeginning() throws IOException
    {
        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" )
                + entry( "p.two", 4, 0, "2026-12-28 10:00:02.000", "second" ) );
        service.markErrorLog();
        assertNotNull( service.getErrorLogStatus().currentMark() );

        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" ) );
        ErrorLogResponse shrunk = service.getErrorLog( null, null, null, "true" );
        assertFalse( shrunk.sinceMark() );
        assertEquals( 1, shrunk.entries().size() );
        assertNull( service.getErrorLogStatus().currentMark(), "the stale mark is gone once the shrink is seen" );

        writeLog( entry( "p.a", 4, 0, "2026-12-28 10:00:01.000", "a" )
                + entry( "p.b", 4, 0, "2026-12-28 10:00:02.000", "b" )
                + entry( "p.c", 4, 0, "2026-12-28 10:00:03.000", "c" )
                + entry( "p.d", 4, 0, "2026-12-28 10:00:04.000", "d" ) );
        ErrorLogResponse regrown = service.getErrorLog( null, null, null, "true" );
        assertFalse( regrown.sinceMark(), "a discarded mark cannot revive when the log regrows" );
        assertEquals( List.of( "p.a", "p.b", "p.c", "p.d" ),
                regrown.entries().stream().map( Entry::plugin ).toList() );
        assertEquals( 4, regrown.totalEntries() );
        assertEquals( 4, regrown.matchedEntries() );
        assertNull( service.getErrorLogStatus().currentMark() );
    }

    @Test
    public void plainReadOrStatusDiscardsAMarkTheLogNoLongerMatches() throws IOException
    {
        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" )
                + entry( "p.two", 4, 0, "2026-12-28 10:00:02.000", "second" ) );
        service.markErrorLog();

        // A plain read, with sinceMark not asked for, still sees the shrink and drops the mark.
        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" ) );
        ErrorLogResponse plain = service.getErrorLog( null, null, null, null );
        assertEquals( 1, plain.entries().size() );
        assertFalse( plain.sinceMark() );

        writeLog( entry( "p.a", 4, 0, "2026-12-28 10:00:01.000", "a" )
                + entry( "p.b", 4, 0, "2026-12-28 10:00:02.000", "b" )
                + entry( "p.c", 4, 0, "2026-12-28 10:00:03.000", "c" )
                + entry( "p.d", 4, 0, "2026-12-28 10:00:04.000", "d" ) );
        ErrorLogResponse regrownAfterPlainRead = service.getErrorLog( null, null, null, "true" );
        assertFalse( regrownAfterPlainRead.sinceMark(),
                "the plain read discarded the mark before the log regrew" );
        assertEquals( List.of( "p.a", "p.b", "p.c", "p.d" ),
                regrownAfterPlainRead.entries().stream().map( Entry::plugin ).toList() );
        assertNull( service.getErrorLogStatus().currentMark() );

        // A status call alone validates the mark too; here the count drops below the
        // mark while the file grows past its size.
        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" )
                + entry( "p.two", 4, 0, "2026-12-28 10:00:02.000", "second" )
                + entry( "p.three", 4, 0, "2026-12-28 10:00:03.000", "third" ) );
        long markedSize = service.markErrorLog().mark().sizeBytes();
        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" )
                + entry( "p.two", 4, 0, "2026-12-28 10:00:02.000", "second" )
                + "!MESSAGE " + "x".repeat( (int) markedSize ) + "\n" );
        ErrorLogStatusResponse status = service.getErrorLogStatus();
        assertEquals( 2, status.entryCount() );
        assertNull( status.currentMark(), "status discards a mark the log no longer matches" );

        writeLog( entry( "p.a", 4, 0, "2026-12-28 10:00:01.000", "a" )
                + entry( "p.b", 4, 0, "2026-12-28 10:00:02.000", "b" )
                + entry( "p.c", 4, 0, "2026-12-28 10:00:03.000", "c" )
                + entry( "p.d", 4, 0, "2026-12-28 10:00:04.000", "d" ) );
        ErrorLogResponse regrownAfterStatus = service.getErrorLog( null, null, null, "true" );
        assertFalse( regrownAfterStatus.sinceMark(),
                "the status call discarded the mark before the log regrew" );
        assertEquals( List.of( "p.a", "p.b", "p.c", "p.d" ),
                regrownAfterStatus.entries().stream().map( Entry::plugin ).toList() );
        assertNull( service.getErrorLogStatus().currentMark() );
    }

    @Test
    public void subEntryRecordsBecomeSeparateEntries() throws IOException
    {
        writeLog( "!ENTRY org.example.parent 2 100 2026-12-28 10:00:01.000\n"
                + "!MESSAGE Parent warning\n"
                + "!STACK 0\n"
                + "parent stack line\n"
                + "!SUBENTRY 1 org.example.child 4 7 2026-12-28 10:00:01.250\n"
                + "!MESSAGE Child failure\n"
                + "!STACK 0\n"
                + "child stack line\n"
                + "!SUBENTRY 2 org.example.grandchild 4 0\n"
                + "!MESSAGE Grandchild failure\n" );

        ErrorLogResponse response = service.getErrorLog( null, null, null, null );
        assertEquals( List.of(), response.diagnostics() );
        assertEquals( 3, response.totalEntries() );
        assertEquals( 3, response.entries().size() );

        Entry parent = response.entries().get( 0 );
        assertEquals( "org.example.parent", parent.plugin() );
        assertEquals( ErrorLogSeverity.WARNING, parent.severity() );
        assertEquals( 100, parent.code() );
        assertEquals( "2026-12-28 10:00:01.000", parent.time() );
        assertEquals( "Parent warning", parent.message() );
        assertEquals( "parent stack line", parent.stack() );

        Entry child = response.entries().get( 1 );
        assertEquals( "org.example.child", child.plugin() );
        assertEquals( ErrorLogSeverity.ERROR, child.severity() );
        assertEquals( 7, child.code() );
        assertEquals( "2026-12-28 10:00:01.250", child.time() );
        assertEquals( "Child failure", child.message() );
        assertEquals( "child stack line", child.stack() );

        Entry grandchild = response.entries().get( 2 );
        assertEquals( "org.example.grandchild", grandchild.plugin() );
        assertEquals( ErrorLogSeverity.ERROR, grandchild.severity() );
        assertEquals( 0, grandchild.code() );
        assertEquals( "2026-12-28 10:00:01.250", grandchild.time(),
                "a SUBENTRY line without a date inherits its parent entry's date" );
        assertEquals( "Grandchild failure", grandchild.message() );
        assertNull( grandchild.stack() );

        ErrorLogResponse errors = service.getErrorLog( null, "ERROR", null, null );
        assertEquals( 3, errors.totalEntries() );
        assertEquals( 2, errors.matchedEntries() );
        assertEquals( List.of( "org.example.child", "org.example.grandchild" ),
                errors.entries().stream().map( Entry::plugin ).toList() );
    }

    @Test
    public void dateLessSiblingSubEntryInheritsItsParentDate() throws IOException
    {
        writeLog( "!ENTRY org.example.root 2 0 2026-12-28 10:00:00.000\n"
                + "!MESSAGE Root warning\n"
                + "!SUBENTRY 1 org.example.child.a 4 1 2026-12-28 10:00:05.000\n"
                + "!MESSAGE Child A\n"
                + "!SUBENTRY 1 org.example.child.b 4 2\n"
                + "!MESSAGE Child B\n"
                + "!SUBENTRY org.example.leaf 4 3\n"
                + "!MESSAGE Leaf\n" );

        ErrorLogResponse response = service.getErrorLog( null, null, null, null );

        assertEquals( 4, response.entries().size() );
        Entry root = response.entries().get( 0 );
        assertEquals( "org.example.root", root.plugin() );
        assertEquals( "2026-12-28 10:00:00.000", root.time() );
        Entry childA = response.entries().get( 1 );
        assertEquals( "org.example.child.a", childA.plugin() );
        assertEquals( "2026-12-28 10:00:05.000", childA.time() );
        Entry childB = response.entries().get( 2 );
        assertEquals( "org.example.child.b", childB.plugin() );
        assertEquals( 2, childB.code() );
        assertEquals( "2026-12-28 10:00:00.000", childB.time(),
                "a date-less sibling inherits the enclosing entry's date, not its sibling's" );
        Entry leaf = response.entries().get( 3 );
        assertEquals( "org.example.leaf", leaf.plugin() );
        assertEquals( 3, leaf.code() );
        assertEquals( "2026-12-28 10:00:00.000", leaf.time(),
                "a SUBENTRY line without a depth nests under the open entry and inherits its date" );
    }

    @Test
    public void hugeSubEntryDepthIsRejectedAsMalformed() throws IOException
    {
        writeLog( "!ENTRY org.example.before 4 1 2026-12-28 10:00:01.000\n"
                + "!MESSAGE Before\n"
                + "!SUBENTRY 2147483647 p 4 0 2026-01-01 00:00:00.000\n"
                + "!MESSAGE Must not attach\n"
                + "!ENTRY org.example.after 2 2 2026-12-28 10:00:02.000\n"
                + "!MESSAGE After\n" );

        ErrorLogResponse response = service.getErrorLog( null, null, null, null );

        assertEquals( List.of(), response.diagnostics() );
        assertEquals( 2, response.totalEntries() );
        assertEquals( List.of( "org.example.before", "org.example.after" ),
                response.entries().stream().map( Entry::plugin ).toList() );
        assertEquals( "Before", response.entries().get( 0 ).message() );
        assertEquals( "After", response.entries().get( 1 ).message() );
    }

    @Test
    public void subEntryDepthAboveTheBoundIsMalformed() throws IOException
    {
        writeLog( "!ENTRY org.example.root 4 0 2026-12-28 10:00:00.000\n"
                + "!MESSAGE Root\n"
                + "!SUBENTRY " + ErrorLogService.MAX_SUBENTRY_DEPTH + " org.example.deep 4 1\n"
                + "!MESSAGE Deep at the bound\n"
                + "!SUBENTRY " + ( ErrorLogService.MAX_SUBENTRY_DEPTH + 1 ) + " org.example.too.deep 4 2\n"
                + "!MESSAGE Too deep\n"
                + "!ENTRY org.example.after 2 0 2026-12-28 10:00:02.000\n"
                + "!MESSAGE After\n" );

        ErrorLogResponse response = service.getErrorLog( null, null, null, null );

        assertEquals( List.of(), response.diagnostics() );
        assertEquals( 3, response.totalEntries() );
        assertEquals( List.of( "org.example.root", "org.example.deep", "org.example.after" ),
                response.entries().stream().map( Entry::plugin ).toList() );
        Entry deep = response.entries().get( 1 );
        assertEquals( 1, deep.code() );
        assertEquals( "2026-12-28 10:00:00.000", deep.time() );
        assertEquals( "Deep at the bound", deep.message() );
        assertEquals( "After", response.entries().get( 2 ).message() );
    }

    @Test
    public void equinoxBlankSeparatorLinesAreTrimmedFromMessagesAndStacks() throws IOException
    {
        writeLog( "!SESSION 2026-12-28 10:00:00.000 -----------------------------------------------\n"
                + "eclipse.buildId=1.0.0\n"
                + "\n"
                + "!ENTRY org.example.one 4 0 2026-12-28 10:00:01.000\n"
                + "!MESSAGE First failure\n"
                + "!STACK 0\n"
                + "java.lang.RuntimeException: boom\n"
                + "\tat a(A.java:1)\n"
                + "\n"
                + "!ENTRY org.example.two 2 0 2026-12-28 10:00:02.000\n"
                + "!MESSAGE Second warning\n"
                + "!STACK 0\n"
                + "at b(B.java:2)\n"
                + "\n"
                + "!ENTRY org.example.three 1 0 2026-12-28 10:00:03.000\n"
                + "!MESSAGE Third note\n" );

        ErrorLogResponse response = service.getErrorLog( null, null, null, null );

        assertEquals( 3, response.entries().size() );
        Entry first = response.entries().get( 0 );
        assertEquals( "First failure", first.message() );
        assertEquals( "java.lang.RuntimeException: boom\n\tat a(A.java:1)", first.stack() );
        Entry second = response.entries().get( 1 );
        assertEquals( "Second warning", second.message() );
        assertEquals( "at b(B.java:2)", second.stack() );
        Entry third = response.entries().get( 2 );
        assertEquals( "Third note", third.message() );
        assertNull( third.stack() );
    }

    @Test
    public void internalBlankLinesInMessagesAndStacksAreKept() throws IOException
    {
        writeLog( "!ENTRY p.one 4 0 2026-12-28 10:00:01.000\n"
                + "!MESSAGE line one\n"
                + "\n"
                + "line three\n"
                + "!STACK 0\n"
                + "frame one\n"
                + "\n"
                + "frame two\n"
                + "\n"
                + "!ENTRY p.two 2 0 2026-12-28 10:00:02.000\n"
                + "!MESSAGE solo\n"
                + "\n" );

        ErrorLogResponse response = service.getErrorLog( null, null, null, null );

        assertEquals( 2, response.entries().size() );
        Entry first = response.entries().get( 0 );
        assertEquals( "line one\n\nline three", first.message() );
        assertEquals( "frame one\n\nframe two", first.stack() );
        assertEquals( "solo", response.entries().get( 1 ).message() );
    }

    @Test
    public void aMissingFileIsZeroEntriesNotAnError()
    {
        assertFalse( Files.exists( logFile ) );

        ErrorLogResponse response = service.getErrorLog( null, null, null, null );
        assertEquals( List.of(), response.diagnostics() );
        assertTrue( response.entries().isEmpty() );
        assertEquals( 0, response.totalEntries() );
        assertEquals( 0, response.matchedEntries() );
        assertFalse( response.truncated() );
        assertFalse( response.sinceMark() );

        ErrorLogStatusResponse status = service.getErrorLogStatus();
        assertEquals( List.of(), status.diagnostics() );
        assertEquals( logFile.toAbsolutePath().normalize().toString(), status.logFilePath() );
        assertTrue( Path.of( status.logFilePath() ).isAbsolute() );
        assertEquals( 0, status.sizeBytes() );
        assertEquals( 0, status.entryCount() );
        assertNull( status.currentMark() );

        ErrorLogMarkResponse marked = service.markErrorLog();
        assertEquals( List.of(), marked.diagnostics() );
        assertNotNull( marked.mark() );
        assertEquals( 0, marked.mark().entryCount() );
        assertEquals( 0, marked.mark().sizeBytes() );

        ErrorLogClearResponse cleared = service.clearErrorLog();
        assertEquals( List.of(), cleared.diagnostics() );
        assertFalse( cleared.cleared() );
        assertEquals( 0, cleared.clearedEntries() );
        assertTrue( cleared.markCleared() );
        assertFalse( Files.exists( logFile ) );
    }

    @Test
    public void stackIsCappedAndOmittedWhenIncludeStackIsFalse() throws IOException
    {
        writeLog( "!ENTRY p.big 4 0 2026-12-28 10:00:00.000\n"
                + "!MESSAGE big stack\n"
                + "!STACK 0\n"
                + "first line\n"
                + "a".repeat( ErrorLogService.MAX_STACK_CHARS + 500 ) + "\n" );

        ErrorLogResponse withStack = service.getErrorLog( null, null, null, null );
        Entry entry = withStack.entries().get( 0 );
        assertNotNull( entry.stack() );
        assertEquals( ErrorLogService.MAX_STACK_CHARS, entry.stack().length() );
        assertTrue( entry.stack().startsWith( "first line\n" ) );
        assertTrue( entry.stackTruncated() );

        ErrorLogResponse withoutStack = service.getErrorLog( null, null, "false", null );
        Entry bare = withoutStack.entries().get( 0 );
        assertEquals( "big stack", bare.message() );
        assertNull( bare.stack() );
        assertFalse( bare.stackTruncated() );

        ErrorLogResponse invalid = service.getErrorLog( null, null, "sometimes", null );
        assertEquals( DiagnosticCode.VALIDATION_ERROR, invalid.diagnostics().get( 0 ).code() );
    }

    @Test
    public void clearErrorLogEmptiesTheFileAndDiscardsTheMark() throws IOException
    {
        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first", "at a(A.java:1)" )
                + entry( "p.two", 2, 0, "2026-12-28 10:00:02.000", "second" ) );
        service.markErrorLog();

        ErrorLogStatusResponse before = service.getErrorLogStatus();
        assertEquals( List.of(), before.diagnostics() );
        assertNotNull( before.currentMark() );
        assertEquals( 2, before.entryCount() );
        assertEquals( Files.size( logFile ), before.sizeBytes() );
        assertEquals( logFile.toAbsolutePath().normalize().toString(), before.logFilePath() );

        ErrorLogClearResponse cleared = service.clearErrorLog();
        assertEquals( List.of(), cleared.diagnostics() );
        assertEquals( logFile.toAbsolutePath().normalize().toString(), cleared.logFilePath() );
        assertTrue( cleared.cleared() );
        assertEquals( 2, cleared.clearedEntries() );
        assertTrue( cleared.markCleared() );
        assertEquals( 0, Files.size( logFile ) );

        ErrorLogStatusResponse after = service.getErrorLogStatus();
        assertEquals( 0, after.sizeBytes() );
        assertEquals( 0, after.entryCount() );
        assertNull( after.currentMark(), "clearing the log discards its mark" );
        assertTrue( service.getErrorLog( null, null, null, null ).entries().isEmpty() );

        ErrorLogClearResponse again = service.clearErrorLog();
        assertFalse( again.cleared() );
        assertEquals( 0, again.clearedEntries() );
        assertFalse( again.markCleared() );
        assertEquals( List.of(), again.diagnostics() );
    }

    @Test
    public void clearErrorLogAsksForConfirmationBeforeClearing() throws Exception
    {
        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first" ) );
        service.markErrorLog();
        EclipseIntegrationsMcpServer server = server();
        Tool annotation = EclipseIntegrationsMcpServer.class.getMethod( "clearErrorLog" ).getAnnotation( Tool.class );
        assertFalse( annotation.confirm().isBlank() );
        ToolBinding binding = new ToolBinding( null, "clearErrorLog", new ToolExecutor( server ),
                ToolResponseFormat.PLAIN );
        McpServerFactory factory = new McpServerFactory( ILog.of( ErrorLogServicePDETest.class ), new OperationRegistry(),
                ToolResponseFormat.PLAIN,
                new ConfirmationGate( ConfirmationPolicy.ASK_OR_DENY, Duration.ofSeconds( 30 ), 4 ) );

        List<String> asked = new ArrayList<>();
        ToolCallOutcome denied = factory.callTool( binding,
                prompter( true, UserPrompter.Decision.DECLINED, asked ), Map.of() );
        McpSchema.CallToolResult deniedResult = ( (ToolCallOutcome.Completed) denied ).result();
        assertTrue( deniedResult.isError() );
        assertEquals( List.of( annotation.confirm() ), asked );
        assertTrue( ( (McpSchema.TextContent) deniedResult.content().get( 0 ) ).text().startsWith( "Declined by user" ) );
        assertTrue( Files.size( logFile ) > 0, "a declined confirmation must not clear the log" );
        assertNotNull( service.getErrorLogStatus().currentMark(), "a declined confirmation leaves the mark alone" );

        ToolCallOutcome accepted = factory.callTool( binding,
                prompter( true, UserPrompter.Decision.ACCEPTED, asked ), Map.of() );
        McpSchema.CallToolResult acceptedResult = ( (ToolCallOutcome.Completed) accepted ).result();
        assertFalse( acceptedResult.isError() );
        assertNotNull( acceptedResult.structuredContent() );
        ErrorLogClearResponse cleared = McpJson.convert( acceptedResult.structuredContent(),
                ErrorLogClearResponse.class );
        assertTrue( cleared.cleared() );
        assertEquals( 1, cleared.clearedEntries() );
        assertTrue( cleared.markCleared() );
        assertEquals( 0, Files.size( logFile ) );
        assertNull( service.getErrorLogStatus().currentMark() );

        writeLog( entry( "p.two", 4, 0, "2026-12-28 10:00:02.000", "second" ) );
        ToolCallOutcome unsupported = factory.callTool( binding, UserPrompter.UNSUPPORTED, Map.of() );
        McpSchema.CallToolResult unsupportedResult = ( (ToolCallOutcome.Completed) unsupported ).result();
        assertTrue( unsupportedResult.isError() );
        assertTrue( ( (McpSchema.TextContent) unsupportedResult.content().get( 0 ) ).text().contains( "cannot ask" ) );
        assertTrue( Files.size( logFile ) > 0, "a refused call must not clear the log" );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    public void toolsDeclareTheirAnnotationsForwardToTheServiceAndAdvertiseTheirShapes() throws Exception
    {
        Method get = EclipseIntegrationsMcpServer.class.getMethod( "getErrorLog", String.class, String.class,
                String.class, String.class );
        Tool getTool = get.getAnnotation( Tool.class );
        assertNotNull( getTool );
        assertEquals( "getErrorLog", getTool.name() );
        assertEquals( ErrorLogResponse.class, getTool.outputType() );
        assertFalse( getTool.longExecution() );
        assertTrue( getTool.confirm().isBlank() );
        assertEquals( List.of( "maxEntries", "severity", "includeStack", "sinceMark" ),
                Arrays.stream( get.getParameters() ).map( p -> p.getAnnotation( ToolParam.class ) ).map( ToolParam::name )
                        .toList() );
        assertArrayEquals( new String[] { "integer", "string", "boolean", "boolean" },
                Arrays.stream( get.getParameters() ).map( p -> p.getAnnotation( ToolParam.class ).type() )
                        .toArray( String[]::new ) );
        assertTrue( Arrays.stream( get.getParameters() ).allMatch( p -> !p.getAnnotation( ToolParam.class ).required() ) );

        Method mark = EclipseIntegrationsMcpServer.class.getMethod( "markErrorLog" );
        Tool markTool = mark.getAnnotation( Tool.class );
        assertEquals( "markErrorLog", markTool.name() );
        assertEquals( ErrorLogMarkResponse.class, markTool.outputType() );
        assertEquals( 0, mark.getParameterCount() );
        assertTrue( markTool.confirm().isBlank() );

        Method status = EclipseIntegrationsMcpServer.class.getMethod( "getErrorLogStatus" );
        Tool statusTool = status.getAnnotation( Tool.class );
        assertEquals( "getErrorLogStatus", statusTool.name() );
        assertEquals( ErrorLogStatusResponse.class, statusTool.outputType() );
        assertEquals( 0, status.getParameterCount() );

        Method clear = EclipseIntegrationsMcpServer.class.getMethod( "clearErrorLog" );
        Tool clearTool = clear.getAnnotation( Tool.class );
        assertEquals( "clearErrorLog", clearTool.name() );
        assertEquals( ErrorLogClearResponse.class, clearTool.outputType() );
        assertFalse( clearTool.confirm().isBlank() );
        assertEquals( 0, clear.getParameterCount() );

        writeLog( entry( "p.one", 4, 0, "2026-12-28 10:00:01.000", "first", "at a(A.java:1)" )
                + entry( "p.two", 2, 0, "2026-12-28 10:00:02.000", "second" ) );
        EclipseIntegrationsMcpServer server = server();

        ErrorLogResponse response = server.getErrorLog( "1", "ERROR", "false", null );
        assertEquals( 1, response.entries().size() );
        assertEquals( "p.one", response.entries().get( 0 ).plugin() );
        assertNull( response.entries().get( 0 ).stack() );

        ErrorLogMarkResponse marked = server.markErrorLog();
        assertNotNull( marked.mark() );
        assertEquals( 2, marked.mark().entryCount() );
        ErrorLogStatusResponse statusResponse = server.getErrorLogStatus();
        assertEquals( marked.mark(), statusResponse.currentMark() );
        ErrorLogClearResponse cleared = server.clearErrorLog();
        assertTrue( cleared.cleared() );
        assertEquals( 2, cleared.clearedEntries() );

        Map<String, Object> responseSchema = McpOutputSchemas.forType( ErrorLogResponse.class );
        Map<String, Object> responseProperties = (Map<String, Object>) responseSchema.get( "properties" );
        assertEquals( responseProperties.keySet(),
                McpJson.toMap( ErrorLogResponse.of( List.of(), 0, 0, false, false ) ).keySet() );
        Map<String, Object> entriesSchema = (Map<String, Object>) responseProperties.get( "entries" );
        assertEquals( "array", entriesSchema.get( "type" ) );
        Map<String, Object> entryProperties = SchemaTypes.propertiesOf( entriesSchema.get( "items" ) );
        assertEquals( List.of( "time", "severity", "plugin", "code", "message", "stack", "stackTruncated" ),
                List.copyOf( entryProperties.keySet() ) );
        assertEquals( List.of( "ERROR", "WARNING", "INFO", "CANCEL", "UNKNOWN" ),
                SchemaTypes.enumOf( entryProperties.get( "severity" ) ) );
        Entry sample = new Entry( "2026-12-28 10:00:01.000", ErrorLogSeverity.ERROR, "p.one", 0, "first",
                "at a(A.java:1)", false );
        Map<String, Object> serialized = McpJson.toMap( ErrorLogResponse.of( List.of( sample ), 1, 1, false, false ) );
        Map<String, Object> serializedEntry = ( (List<Map<String, Object>>) serialized.get( "entries" ) ).get( 0 );
        assertEquals( entryProperties.keySet(), serializedEntry.keySet() );

        Map<String, Object> statusSchema = McpOutputSchemas.forType( ErrorLogStatusResponse.class );
        Map<String, Object> statusProperties = (Map<String, Object>) statusSchema.get( "properties" );
        assertEquals( statusProperties.keySet(), McpJson.toMap( statusResponse ).keySet() );
        assertEquals( List.of( "markedAt", "markedAtEpochMillis", "entryCount", "sizeBytes" ),
                List.copyOf( SchemaTypes.propertiesOf( statusProperties.get( "currentMark" ) ).keySet() ) );

        Map<String, Object> markSchema = McpOutputSchemas.forType( ErrorLogMarkResponse.class );
        Map<String, Object> markProperties = (Map<String, Object>) markSchema.get( "properties" );
        assertEquals( markProperties.keySet(), McpJson.toMap( marked ).keySet() );

        Map<String, Object> clearSchema = McpOutputSchemas.forType( ErrorLogClearResponse.class );
        Map<String, Object> clearProperties = (Map<String, Object>) clearSchema.get( "properties" );
        assertEquals( clearProperties.keySet(), McpJson.toMap( cleared ).keySet() );
    }

    private EclipseIntegrationsMcpServer server() throws Exception
    {
        EclipseIntegrationsMcpServer server = new EclipseIntegrationsMcpServer();
        Field field = EclipseIntegrationsMcpServer.class.getDeclaredField( "errorLogService" );
        field.setAccessible( true );
        field.set( server, service );
        return server;
    }

    private static UserPrompter prompter( boolean canPrompt, UserPrompter.Decision decision, List<String> asked )
    {
        return new UserPrompter()
        {
            @Override
            public boolean canPrompt()
            {
                return canPrompt;
            }

            @Override
            public UserPrompter.Decision confirm( String message )
            {
                asked.add( message );
                return decision;
            }
        };
    }

    private static String entry( String plugin, int severity, int code, String time, String message,
            String... stackLines )
    {
        StringBuilder out = new StringBuilder();
        out.append( "!ENTRY " ).append( plugin ).append( ' ' ).append( severity ).append( ' ' ).append( code )
                .append( ' ' ).append( time ).append( '\n' );
        if ( message != null )
        {
            out.append( "!MESSAGE " ).append( message ).append( '\n' );
        }
        if ( stackLines.length > 0 )
        {
            out.append( "!STACK 0\n" );
            for ( String line : stackLines )
            {
                out.append( line ).append( '\n' );
            }
        }
        return out.toString();
    }

    private void writeLog( String content ) throws IOException
    {
        Files.writeString( logFile, content, StandardCharsets.UTF_8 );
    }

    private void appendLog( String content ) throws IOException
    {
        Files.writeString( logFile, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND );
    }
}
