package com.github.gradusnikov.eclipse.assistai.mcp.modern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationPolicy;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.models.ToolResponseFormat;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.modern.JsonRpc;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.McpHeaders;
import io.modelcontextprotocol.modern.server.McpTransportResponse;

/**
 * The tasks extension over long-execution tools, driven through the server's request
 * manager as the HTTP transport drives it.
 */
@Timeout( 60 )
public class ModernTasksPDETest
{
    static final Map<String, CountDownLatch> GATES = new ConcurrentHashMap<>();

    /** Long tools that finish only when a test releases them. */
    @McpServer( name = "tasks-test" )
    public static class SlowTools
    {
        @Tool( name = "slow", description = "Waits for its gate.", longExecution = true, inlineWait = 1, inlineWaitParam = "" )
        public String slow( @ToolParam( name = "token", description = "gate" ) String token ) throws InterruptedException
        {
            GATES.get( token ).await( 30, TimeUnit.SECONDS );
            return "done " + token;
        }

        @Tool( name = "slowFailing", description = "Waits for its gate, then fails.", longExecution = true, inlineWait = 1, inlineWaitParam = "" )
        public String slowFailing( @ToolParam( name = "token", description = "gate" ) String token ) throws InterruptedException
        {
            GATES.get( token ).await( 30, TimeUnit.SECONDS );
            throw new IllegalStateException( "broken on purpose" );
        }

        @Tool( name = "quick", description = "Long in name only.", longExecution = true, inlineWait = 5, inlineWaitParam = "" )
        public String quick()
        {
            return "quick";
        }
    }

    private static final Map<String, Object> WITH_TASKS = Map.of( "extensions", Map.of( TasksFeature.EXTENSION_ID, Map.of() ) );

    private final AtomicLong ids = new AtomicLong();

    @AfterEach
    public void releaseEverything()
    {
        GATES.values().forEach( CountDownLatch::countDown );
        GATES.clear();
    }

    private static io.modelcontextprotocol.modern.server.McpServer server()
    {
        var gate = new ConfirmationGate( ConfirmationPolicy.ASK_IF_SUPPORTED, Duration.ofSeconds( 5 ), 2 );
        var legacy = new McpServerFactory( ILog.of( ModernTasksPDETest.class ), new OperationRegistry(), ToolResponseFormat.PLAIN, gate );
        return new ModernMcpServerFactory( legacy ).createServer( new SlowTools(), List.of(), "" );
    }

    private static String gate( String token )
    {
        GATES.put( token, new CountDownLatch( 1 ) );
        return token;
    }

    private JsonRpc.JSONRPCResponse call( io.modelcontextprotocol.modern.server.McpServer server, McpTransportContext transport, String method,
            Map<String, Object> params, Map<String, Object> capabilities )
    {
        Map<String, Object> withMeta = new LinkedHashMap<>( params );
        withMeta.put( "_meta", Map.of( McpSchema.MetaKeys.PROTOCOL_VERSION, McpSchema.LATEST_PROTOCOL_VERSION, McpSchema.MetaKeys.CLIENT_CAPABILITIES,
                capabilities ) );
        var response = server.handle( transport, new JsonRpc.JSONRPCRequest( "2.0", method, ids.incrementAndGet(), withMeta ) )
                .block( Duration.ofSeconds( 30 ) );
        if ( response instanceof McpTransportResponse.Result result )
        {
            return result.response();
        }
        return assertInstanceOf( McpTransportResponse.Error.class, response ).response();
    }

    private JsonRpc.JSONRPCResponse call( io.modelcontextprotocol.modern.server.McpServer server, String method, Map<String, Object> params,
            Map<String, Object> capabilities )
    {
        return call( server, McpTransportContext.EMPTY, method, params, capabilities );
    }

    @SuppressWarnings( "unchecked" )
    private static Map<String, Object> ok( JsonRpc.JSONRPCResponse response )
    {
        assertEquals( null, response.error(), () -> String.valueOf( response.error() ) );
        return (Map<String, Object>) response.result();
    }

    private Map<String, Object> pollUntilEnded( io.modelcontextprotocol.modern.server.McpServer server, String taskId ) throws InterruptedException
    {
        Instant deadline = Instant.now().plusSeconds( 20 );
        while ( Instant.now().isBefore( deadline ) )
        {
            var task = ok( call( server, TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), WITH_TASKS ) );
            if ( !TaskStore.WORKING.equals( task.get( "status" ) ) )
            {
                return task;
            }
            Thread.sleep( 100 );
        }
        throw new AssertionError( "task " + taskId + " never ended" );
    }

    @SuppressWarnings( "unchecked" )
    private static String text( Map<String, Object> toolResult )
    {
        return (String) ( (List<Map<String, Object>>) toolResult.get( "content" ) ).get( 0 ).get( "text" );
    }

    @Test
    public void discoverDeclaresTheExtension()
    {
        var discover = ok( call( server(), "server/discover", Map.of(), Map.of() ) );
        @SuppressWarnings( "unchecked" )
        var extensions = (Map<String, Object>) ( (Map<String, Object>) discover.get( "capabilities" ) ).get( "extensions" );
        assertTrue( extensions.containsKey( TasksFeature.EXTENSION_ID ) );
    }

    @Test
    public void withoutTheExtensionALongToolKeepsTheOperationHandOff()
    {
        var server = server();
        var result = ok( call( server, "tools/call", Map.of( "name", "slow", "arguments", Map.of( "token", gate( "a" ) ) ), Map.of() ) );
        assertEquals( "complete", result.get( "resultType" ) );
        assertTrue( text( result ).contains( "op-" ), text( result ) );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    public void withTheExtensionALongToolBecomesATaskThatCompletes() throws Exception
    {
        var server = server();
        var created = ok( call( server, "tools/call", Map.of( "name", "slow", "arguments", Map.of( "token", gate( "b" ) ) ), WITH_TASKS ) );
        assertEquals( "task", created.get( "resultType" ) );
        assertEquals( TaskStore.WORKING, created.get( "status" ) );
        String taskId = (String) created.get( "taskId" );
        assertNotNull( taskId );
        assertNotNull( created.get( "createdAt" ) );
        assertNotNull( created.get( "ttlMs" ) );
        assertNotNull( created.get( "pollIntervalMs" ) );
        // The operation behind the task, for getOperationStatus and cancelOperation:
        // in _meta, at the head of the task id, and in the status line.
        String operationId = (String) ( (Map<String, Object>) created.get( "_meta" ) ).get( TasksFeature.META_OPERATION_ID );
        assertTrue( operationId.matches( "op-\\d+" ), operationId );
        assertTrue( taskId.startsWith( operationId + "-" ), taskId );
        assertTrue( ( (String) created.get( "statusMessage" ) ).contains( operationId ), (String) created.get( "statusMessage" ) );

        var working = ok( call( server, TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), WITH_TASKS ) );
        assertEquals( TaskStore.WORKING, working.get( "status" ) );
        assertEquals( operationId, ( (Map<String, Object>) working.get( "_meta" ) ).get( TasksFeature.META_OPERATION_ID ) );

        GATES.get( "b" ).countDown();
        var ended = pollUntilEnded( server, taskId );
        assertEquals( TaskStore.COMPLETED, ended.get( "status" ) );
        assertEquals( "complete", ended.get( "resultType" ) );
        assertEquals( "done b", text( (Map<String, Object>) ended.get( "result" ) ) );
        assertEquals( operationId, ( (Map<String, Object>) ended.get( "_meta" ) ).get( TasksFeature.META_OPERATION_ID ) );
        assertTrue( ( (String) ended.get( "statusMessage" ) ).contains( operationId ), (String) ended.get( "statusMessage" ) );
    }

    @Test
    @SuppressWarnings( "unchecked" )
    public void aToolErrorIsACompletedTaskNotAFailedOne() throws Exception
    {
        var server = server();
        var created = ok( call( server, "tools/call", Map.of( "name", "slowFailing", "arguments", Map.of( "token", gate( "c" ) ) ), WITH_TASKS ) );
        GATES.get( "c" ).countDown();
        var ended = pollUntilEnded( server, (String) created.get( "taskId" ) );
        assertEquals( TaskStore.COMPLETED, ended.get( "status" ) );
        assertEquals( Boolean.TRUE, ( (Map<String, Object>) ended.get( "result" ) ).get( "isError" ) );
    }

    @Test
    public void aToolThatFinishesInlineIsNotATask()
    {
        var result = ok( call( server(), "tools/call", Map.of( "name", "quick", "arguments", Map.of() ), WITH_TASKS ) );
        assertEquals( "complete", result.get( "resultType" ) );
        assertEquals( "quick", text( result ) );
    }

    @Test
    public void cancellingAWorkingTaskCancelsItAndAnEndedOneStays() throws Exception
    {
        var server = server();
        String taskId = (String) ok( call( server, "tools/call", Map.of( "name", "slow", "arguments", Map.of( "token", gate( "d" ) ) ), WITH_TASKS ) )
                .get( "taskId" );

        assertEquals( "complete", ok( call( server, TasksFeature.METHOD_CANCEL, Map.of( "taskId", taskId ), WITH_TASKS ) ).get( "resultType" ) );
        assertEquals( TaskStore.CANCELLED, pollUntilEnded( server, taskId ).get( "status" ) );

        // Cancelling something that already ended changes nothing.
        String doneId = (String) ok( call( server, "tools/call", Map.of( "name", "slow", "arguments", Map.of( "token", gate( "e" ) ) ), WITH_TASKS ) )
                .get( "taskId" );
        GATES.get( "e" ).countDown();
        assertEquals( TaskStore.COMPLETED, pollUntilEnded( server, doneId ).get( "status" ) );
        ok( call( server, TasksFeature.METHOD_CANCEL, Map.of( "taskId", doneId ), WITH_TASKS ) );
        assertEquals( TaskStore.COMPLETED, pollUntilEnded( server, doneId ).get( "status" ) );
    }

    @Test
    public void taskMethodsCheckCapabilityIdNameHeaderAndOwnership()
    {
        var server = server();
        String taskId = (String) ok( call( server, "tools/call", Map.of( "name", "slow", "arguments", Map.of( "token", gate( "f" ) ) ), WITH_TASKS ) )
                .get( "taskId" );

        assertEquals( McpSchema.ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY,
                call( server, TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), Map.of() ).error().code() );
        assertEquals( -32602, call( server, TasksFeature.METHOD_GET, Map.of( "taskId", "no-such-task" ), WITH_TASKS ).error().code() );
        assertEquals( -32602, call( server, TasksFeature.METHOD_GET, Map.of(), WITH_TASKS ).error().code() );
        assertEquals( -32602, call( server(), TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), WITH_TASKS ).error().code(),
                "another server must not see this server's task" );

        var wrongName = McpTransportContext.create( Map.of( McpHeaders.TRANSPORT_CONTEXT_KEY, McpHeaders.builder().header( "Mcp-Name", "other" ).build() ) );
        assertEquals( McpSchema.ErrorCodes.HEADER_MISMATCH,
                call( server, wrongName, TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), WITH_TASKS ).error().code() );
        var rightName = McpTransportContext.create( Map.of( McpHeaders.TRANSPORT_CONTEXT_KEY, McpHeaders.builder().header( "Mcp-Name", taskId ).build() ) );
        ok( call( server, rightName, TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), WITH_TASKS ) );
        // HTTP headers were mirrored but Mcp-Name is missing: required for task methods.
        var noName = McpTransportContext.create( Map.of( McpHeaders.TRANSPORT_CONTEXT_KEY, McpHeaders.builder().header( "Mcp-Method", "tasks/get" ).build() ) );
        assertEquals( McpSchema.ErrorCodes.HEADER_MISMATCH,
                call( server, noName, TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), WITH_TASKS ).error().code() );
        // A transport without headers is exempt.
        var notMirrored = McpTransportContext.create( Map.of( McpHeaders.TRANSPORT_CONTEXT_KEY, McpHeaders.NOT_MIRRORED ) );
        ok( call( server, notMirrored, TasksFeature.METHOD_GET, Map.of( "taskId", taskId ), WITH_TASKS ) );

        ok( call( server, TasksFeature.METHOD_UPDATE, Map.of( "taskId", taskId, "inputResponses", Map.of( "x", Map.of() ) ), WITH_TASKS ) );
        assertEquals( -32602, call( server, TasksFeature.METHOD_UPDATE, Map.of( "taskId", taskId ), WITH_TASKS ).error().code() );
    }
}
