package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.RunStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.SkippedTestResult;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestCaseResult;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestSummary;

/**
 * Reads a {@code testng-results.xml} that TestNG 7.12 wrote for two classes covering what
 * a run reports: a pass, a failed assertion, an exception, a data provider, a test that
 * skips itself, dependencies on a failed method, on a skipped one and on a failed group,
 * and a failed {@code @BeforeClass}.
 */
public class TestNGResultsTest
{
    @TempDir
    static Path directory;

    private static TestNGResults.Report report;

    private static TestRunResponse response;

    @BeforeAll
    static void read() throws Exception
    {
        Path file = directory.resolve( TestNGResults.RESULTS_FILE );
        try ( InputStream in = TestNGResultsTest.class.getResourceAsStream( "testng-results-fixture.xml" ) )
        {
            Files.copy( in, file );
        }
        report = TestNGResults.read( file );
        response = TestNGResults.toResponse( report, null, "Demo", List.of( "demo.ResultsTest" ), List.of(), null, 42 );
    }

    @Test
    public void countsTestsAndAFailedConfigurationMethod()
    {
        assertEquals( new TestSummary( 12, 2, 2, 3, 5 ), response.summary(),
                "TestNG's own 11 tests, plus the failed @BeforeClass as an error" );
        assertEquals( RunStatus.COMPLETED_WITH_FAILURES, response.status() );
        assertEquals( 42, response.durationMillis() );
    }

    @Test
    public void anAssertionFailsAndAnyOtherExceptionErrs()
    {
        Map<String, TestCaseResult> failures = byName( response.failedTests(), TestCaseResult::methodName );

        assertEquals( TestStatus.FAILED, failures.get( "assertionFails" ).status() );
        assertTrue( failures.get( "assertionFails" ).message().contains( "expected [5] but found [4]" ),
                failures.get( "assertionFails" ).message() );
        assertEquals( TestStatus.ERROR, failures.get( "throwsError" ).status() );
        assertTrue( failures.get( "throwsError" ).message().startsWith( "java.lang.IllegalStateException: boom" ),
                failures.get( "throwsError" ).message() );
        assertEquals( TestStatus.ERROR, failures.get( "setUp [configuration]" ).status() );
        assertEquals( "demo.BrokenSetupTest", failures.get( "setUp [configuration]" ).className() );
    }

    @Test
    public void aDataProviderInvocationCarriesItsArguments()
    {
        Map<String, TestCaseResult> failures = byName( response.failedTests(), TestCaseResult::methodName );

        assertEquals( TestStatus.FAILED, failures.get( "withData(2, null)" ).status() );
    }

    @Test
    public void aSkipNamesWhatBlockedIt()
    {
        Map<String, SkippedTestResult> skipped = byName( response.skippedTests(), SkippedTestResult::methodName );

        assertEquals( List.of( "demo.ResultsTest.assertionFails (failed)" ), skipped.get( "needsAssertion" ).blockedBy() );
        assertEquals( List.of( "demo.ResultsTest.needsAssertion (skipped)" ), skipped.get( "needsNeeds" ).blockedBy(),
                "a skip cascades: the blocker is the dependency itself, which was skipped" );
        assertEquals( List.of( "demo.ResultsTest.setupFails (failed)" ), skipped.get( "needsSetup" ).blockedBy(),
                "a group's members are read from the report" );
        assertEquals( List.of( "demo.BrokenSetupTest.setUp [configuration] (failed)" ),
                skipped.get( "usesDatabase" ).blockedBy() );
        assertTrue( skipped.get( "needsAssertion" ).reason().contains( "depends on not successfully finished methods" ),
                skipped.get( "needsAssertion" ).reason() );
    }

    @Test
    public void aTestThatSkipsItselfIsBlockedByNothing()
    {
        SkippedTestResult skipsItself = byName( response.skippedTests(), SkippedTestResult::methodName )
                .get( "skipsItself" );

        assertEquals( List.of(), skipsItself.blockedBy() );
        assertEquals( "not today", skipsItself.reason() );
    }

    @Test
    public void theTestsThatDidNotPassAreListedOnceEach()
    {
        assertEquals( List.of( "demo.BrokenSetupTest.usesDatabase", "demo.ResultsTest.assertionFails",
                "demo.ResultsTest.setupFails", "demo.ResultsTest.throwsError", "demo.ResultsTest.skipsItself",
                "demo.ResultsTest.withData", "demo.ResultsTest.needsAssertion", "demo.ResultsTest.needsSetup",
                "demo.ResultsTest.needsNeeds" ), report.notPassing() );
    }

    private static <T> Map<String, T> byName( List<T> items, Function<T, String> name )
    {
        return items.stream().collect( Collectors.toMap( name, Function.identity() ) );
    }
}
