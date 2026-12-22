package com.github.gradusnikov.eclipse.assistai.mcp.services;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.eclipse.jdt.core.IJavaProject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import com.github.gradusnikov.eclipse.assistai.mcp.results.Diagnostic;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.CoverageResult;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.RunStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.SkippedTestResult;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestCaseResult;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestStatus;
import com.github.gradusnikov.eclipse.assistai.mcp.results.TestRunResponse.TestSummary;
import com.github.gradusnikov.eclipse.assistai.tools.StackTraces;

/**
 * What a TestNG run reported, read from the {@code testng-results.xml} TestNG's default
 * {@code XMLReporter} writes into the output directory at the end of a run.
 * <p>
 * TestNG for Eclipse streams results over a socket to its own result view and offers no
 * listener to anyone else, so the report file is the one record of a run that another
 * plug-in can read. It holds everything a caller acts on: each test's status, its
 * exception and full stack trace, data-provider parameters, the methods and groups it
 * depends on, and every group's members - which is what makes a skip explainable.
 */
public final class TestNGResults
{
    /** The report's file name, inside TestNG's output directory. */
    public static final String RESULTS_FILE = "testng-results.xml";

    /** The longest skip reason kept; TestNG's own lists every instance of every dependency. */
    private static final int MAX_REASON_CHARS = 600;

    /**
     * One {@code <test-method>} element: a test, or a configuration method when
     * {@code config} is set.
     *
     * @param dependsOnMethods fully qualified, as TestNG records them; each may be a
     *            regular expression
     */
    public record Entry( String className, String method, boolean config, String status, boolean retried,
            String exceptionClass, String message, String fullTrace, long durationMillis, List<String> params,
            List<String> dependsOnMethods, List<String> dependsOnGroups )
    {
        /** {@code Class.method}, the form TestNG's dependency names take. */
        String qualifiedName()
        {
            return className + "." + method;
        }

        /** The method, with its data-provider arguments when it has any. */
        String displayName()
        {
            String name = config ? method + " [configuration]" : method;
            return params.isEmpty() ? name : name + "(" + String.join( ", ", params ) + ")";
        }

        boolean passed()
        {
            return "PASS".equals( status );
        }
    }

    /**
     * A parsed report.
     *
     * @param groups each group's members as {@code Class.method}
     */
    public record Report( List<Entry> entries, Map<String, Set<String>> groups )
    {
        /** The tests, without configuration methods and without the attempts a retry replaced. */
        public List<Entry> tests()
        {
            return entries.stream().filter( e -> !e.config() && !e.retried() ).toList();
        }

        /** The {@code Class.method} of each test that did not pass, once each, in report order. */
        public List<String> notPassing()
        {
            Set<String> names = new LinkedHashSet<>();
            tests().stream().filter( e -> !e.passed() ).forEach( e -> names.add( e.qualifiedName() ) );
            return List.copyOf( names );
        }
    }

    private TestNGResults()
    {
    }

    public static Report read( Path file ) throws IOException
    {
        try ( InputStream in = Files.newInputStream( file ) )
        {
            Document document = newBuilder().parse( in );
            List<Entry> entries = new ArrayList<>();
            Map<String, Set<String>> groups = new LinkedHashMap<>();
            for ( Element group : elements( document.getDocumentElement(), "group" ) )
            {
                Set<String> members = groups.computeIfAbsent( group.getAttribute( "name" ), k -> new LinkedHashSet<>() );
                for ( Element method : elements( group, "method" ) )
                {
                    members.add( method.getAttribute( "class" ) + "." + method.getAttribute( "name" ) );
                }
            }
            for ( Element testClass : elements( document.getDocumentElement(), "class" ) )
            {
                String className = testClass.getAttribute( "name" );
                for ( Element method : children( testClass, "test-method" ) )
                {
                    entries.add( entry( className, method ) );
                }
            }
            return new Report( List.copyOf( entries ), groups );
        }
        catch ( SAXException | ParserConfigurationException e )
        {
            throw new IOException( "Cannot read " + file + ": " + e.getMessage(), e );
        }
    }

    /**
     * The report as a {@link TestRunResponse}, in the shape {@code runJUnitTests} returns.
     * <p>
     * TestNG does not tell a failed assertion from any other exception, so an
     * {@code AssertionError} (or a known assertion-library failure) is {@code FAILED} and
     * anything else {@code ERROR}, the distinction JUnit draws. A configuration method
     * that failed ({@code @BeforeClass} and the like) is listed among the failures as an
     * error, its name followed by {@code [configuration]}, and counted, so a run whose
     * setup broke never reads as green.
     */
    public static TestRunResponse toResponse( Report report, IJavaProject javaProject, String projectName,
            List<String> requestedClasses, List<Diagnostic> diagnostics, CoverageResult coverage,
            long durationMillis )
    {
        int passed = 0;
        int failed = 0;
        int errors = 0;
        int skipped = 0;
        List<TestCaseResult> failures = new ArrayList<>();
        List<SkippedTestResult> skips = new ArrayList<>();
        Map<String, Set<String>> statuses = statuses( report.tests() );
        for ( Entry e : report.entries() )
        {
            if ( e.retried() || ( e.config() && !"FAIL".equals( e.status() ) ) )
            {
                continue;
            }
            switch ( e.status() )
            {
                case "PASS" -> passed++;
                case "FAIL" -> {
                    TestStatus status = !e.config() && isAssertion( e.exceptionClass() ) ? TestStatus.FAILED
                            : TestStatus.ERROR;
                    if ( status == TestStatus.FAILED )
                    {
                        failed++;
                    }
                    else
                    {
                        errors++;
                    }
                    failures.add( failure( e, status, javaProject ) );
                }
                default -> {
                    skipped++;
                    skips.add( new SkippedTestResult( e.className(), e.displayName(), reason( e ),
                            blockedBy( e, report, statuses ) ) );
                }
            }
        }
        TestSummary counts = new TestSummary( passed + failed + errors + skipped, passed, failed, errors, skipped );
        RunStatus status = TestRunResponse.terminalStatus( counts );
        return new TestRunResponse( status, projectName, List.copyOf( requestedClasses ), counts,
                List.copyOf( failures ), List.copyOf( skips ), coverage, List.copyOf( diagnostics ),
                TestRunResponse.describe( status, counts ), durationMillis );
    }

    private static TestCaseResult failure( Entry e, TestStatus status, IJavaProject javaProject )
    {
        StackTraces.Abridged trace = e.fullTrace() == null ? StackTraces.Abridged.NONE
                : UnitTestService.abridgeTrace( javaProject, e.fullTrace() );
        String message = trace.message() != null ? trace.message()
                : e.exceptionClass() == null ? null
                        : e.message() == null ? e.exceptionClass() : e.exceptionClass() + ": " + e.message();
        return new TestCaseResult( e.className(), e.displayName(), status, message, trace.frames(),
                trace.truncated(), UnitTestService.resolveSourceLocation( javaProject, e.className(), e.fullTrace() ),
                e.durationMillis() / 1000.0 );
    }

    private static boolean isAssertion( String exceptionClass )
    {
        return exceptionClass != null && ( exceptionClass.endsWith( "AssertionError" )
                || exceptionClass.endsWith( "AssertionFailedError" ) || exceptionClass.endsWith( "ComparisonFailure" ) );
    }

    /** TestNG's own reason for the skip - its message - shortened when it lists many instances. */
    private static String reason( Entry e )
    {
        String message = e.message();
        if ( message == null || message.isBlank() )
        {
            return e.exceptionClass();
        }
        message = message.strip();
        return message.length() <= MAX_REASON_CHARS ? message : message.substring( 0, MAX_REASON_CHARS ) + " ...";
    }

    /** {@code Class.method} to the statuses its results ended with - several for a data provider. */
    private static Map<String, Set<String>> statuses( List<Entry> tests )
    {
        Map<String, Set<String>> statuses = new LinkedHashMap<>();
        tests.forEach( e -> statuses.computeIfAbsent( e.qualifiedName(), k -> new LinkedHashSet<>() ).add( e.status() ) );
        return statuses;
    }

    /**
     * What kept a skipped test from running, each as {@code Class.method (how it ended)}:
     * the methods it depends on that did not pass (an entry is a regular expression to
     * TestNG, so it is matched as one), the members of the groups it depends on that did
     * not pass, a dependency with nothing in the run, and - when none of those explains
     * the skip - the configuration methods that failed or were skipped, those of its own
     * class first. A test that skipped itself ({@code SkipException}) is blocked by nothing.
     */
    static List<String> blockedBy( Entry skip, Report report, Map<String, Set<String>> statuses )
    {
        Set<String> blockers = new LinkedHashSet<>();
        for ( String dependency : skip.dependsOnMethods() )
        {
            List<String> matched = matching( dependency, statuses.keySet() );
            if ( matched.isEmpty() )
            {
                blockers.add( dependency + " (not in this run)" );
            }
            matched.forEach( m -> notPassed( m, statuses.get( m ) ).ifPresent( blockers::add ) );
        }
        for ( String group : skip.dependsOnGroups() )
        {
            Set<String> members = report.groups().getOrDefault( group, Set.of() );
            if ( members.isEmpty() )
            {
                blockers.add( "group '" + group + "' (no test in this run)" );
            }
            for ( String member : members )
            {
                notPassed( member, statuses.getOrDefault( member, Set.of() ) ).ifPresent( blockers::add );
            }
        }
        if ( blockers.isEmpty() && !"org.testng.SkipException".equals( skip.exceptionClass() ) )
        {
            List<Entry> brokenConfigs = report.entries().stream()
                    .filter( e -> e.config() && !e.passed() && !e.retried() ).toList();
            brokenConfigs.stream().filter( e -> e.className().equals( skip.className() ) )
                    .forEach( e -> blockers.add( configBlocker( e ) ) );
            if ( blockers.isEmpty() )
            {
                brokenConfigs.forEach( e -> blockers.add( configBlocker( e ) ) );
            }
        }
        return List.copyOf( blockers );
    }

    private static String configBlocker( Entry config )
    {
        return config.qualifiedName() + " [configuration] (" + label( config.status() ) + ")";
    }

    private static java.util.Optional<String> notPassed( String test, Set<String> statuses )
    {
        if ( statuses.isEmpty() )
        {
            return java.util.Optional.of( test + " (not in this run)" );
        }
        if ( statuses.equals( Set.of( "PASS" ) ) )
        {
            return java.util.Optional.empty();
        }
        String worst = statuses.contains( "FAIL" ) ? "FAIL" : "SKIP";
        return java.util.Optional.of( test + " (" + label( worst ) + ")" );
    }

    private static String label( String status )
    {
        return switch ( status )
        {
            case "PASS" -> "passed";
            case "FAIL" -> "failed";
            default -> "skipped";
        };
    }

    /** The tests a {@code dependsOnMethods} entry names: as TestNG reads it, a regular expression. */
    private static List<String> matching( String dependency, Set<String> tests )
    {
        if ( tests.contains( dependency ) )
        {
            return List.of( dependency );
        }
        try
        {
            Pattern pattern = Pattern.compile( dependency.replace( "$", "\\$" ) );
            return tests.stream().filter( t -> pattern.matcher( t ).matches() ).toList();
        }
        catch ( PatternSyntaxException e )
        {
            return List.of();
        }
    }

    // --- XML ---

    private static Entry entry( String className, Element method )
    {
        String exceptionClass = null;
        String message = null;
        String trace = null;
        Element exception = first( method, "exception" );
        if ( exception != null )
        {
            exceptionClass = exception.getAttribute( "class" );
            message = text( first( exception, "message" ) );
            trace = text( first( exception, "full-stacktrace" ) );
        }
        List<String> params = new ArrayList<>();
        Element paramsElement = first( method, "params" );
        if ( paramsElement != null )
        {
            for ( Element param : children( paramsElement, "param" ) )
            {
                Element value = first( param, "value" );
                params.add( value == null || "true".equals( value.getAttribute( "is-null" ) ) ? "null"
                        : String.valueOf( text( value ) ).strip() );
            }
        }
        long duration;
        try
        {
            duration = Long.parseLong( method.getAttribute( "duration-ms" ) );
        }
        catch ( NumberFormatException e )
        {
            duration = 0;
        }
        return new Entry( className, method.getAttribute( "name" ), "true".equals( method.getAttribute( "is-config" ) ),
                method.getAttribute( "status" ), "true".equals( method.getAttribute( "retried" ) ), exceptionClass,
                message, trace, duration, List.copyOf( params ), split( method.getAttribute( "depends-on-methods" ) ),
                split( method.getAttribute( "depends-on-groups" ) ) );
    }

    /** TestNG joins these lists with {@code ", "}. */
    private static List<String> split( String joined )
    {
        if ( joined == null || joined.isBlank() )
        {
            return List.of();
        }
        return List.of( joined.split( ", " ) );
    }

    private static DocumentBuilder newBuilder() throws ParserConfigurationException
    {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature( XMLConstants.FEATURE_SECURE_PROCESSING, true );
        factory.setFeature( "http://apache.org/xml/features/disallow-doctype-decl", true );
        factory.setFeature( "http://xml.org/sax/features/external-general-entities", false );
        factory.setFeature( "http://xml.org/sax/features/external-parameter-entities", false );
        factory.setXIncludeAware( false );
        factory.setExpandEntityReferences( false );
        factory.setCoalescing( true );
        return factory.newDocumentBuilder();
    }

    private static List<Element> elements( Element root, String tag )
    {
        List<Element> result = new ArrayList<>();
        NodeList list = root.getElementsByTagName( tag );
        for ( int i = 0; i < list.getLength(); i++ )
        {
            result.add( (Element) list.item( i ) );
        }
        return result;
    }

    private static List<Element> children( Element parent, String tag )
    {
        List<Element> result = new ArrayList<>();
        for ( Node n = parent.getFirstChild(); n != null; n = n.getNextSibling() )
        {
            if ( n instanceof Element e && tag.equals( e.getTagName() ) )
            {
                result.add( e );
            }
        }
        return result;
    }

    private static Element first( Element parent, String tag )
    {
        List<Element> found = children( parent, tag );
        return found.isEmpty() ? null : found.get( 0 );
    }

    private static String text( Element element )
    {
        if ( element == null )
        {
            return null;
        }
        String text = element.getTextContent();
        return text == null || text.isBlank() ? null : text.strip();
    }
}
