package com.github.gradusnikov.eclipse.assistai.mcp.modern;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.modern.JsonRpc.JSONRPCResponse.JSONRPCError;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.McpAsyncResponse;
import io.modelcontextprotocol.modern.server.McpFeature;
import io.modelcontextprotocol.modern.server.McpHeader;
import io.modelcontextprotocol.modern.server.McpHeaders;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import reactor.core.publisher.Mono;

/**
 * The {@value #EXTENSION_ID} extension: {@code tasks/get}, {@code tasks/update} and
 * {@code tasks/cancel} over a {@link TaskStore}.
 * <p>
 * Every method requires the request to declare the extension in its client
 * capabilities - the same condition under which a {@code tools/call} may return a task
 * at all - and, over HTTP, an {@code Mcp-Name} header naming the task in
 * {@code params.taskId}: the HTTP transport checks {@code Mcp-Name} only for the core
 * methods, not for extension methods. Transports without headers are exempt.
 */
public final class TasksFeature implements McpFeature
{
    /** The extension's identifier. */
    public static final String EXTENSION_ID = "io.modelcontextprotocol/tasks";

    public static final String METHOD_GET    = "tasks/get";
    public static final String METHOD_UPDATE = "tasks/update";
    public static final String METHOD_CANCEL = "tasks/cancel";

    /** The {@code resultType} of a task handle returned from {@code tools/call}. */
    public static final String RESULT_TYPE_TASK = "task";

    /** The {@code _meta} key naming the operation behind a task. */
    public static final String META_OPERATION_ID = "operationId";

    private static final TypeRef<Map<String, Object>> MAP = new TypeRef<>()
    {
    };

    private final TaskStore     store;
    private final String        server;
    private final McpJsonMapper mapper;

    /**
     * @param store  the server's tasks
     * @param server the server's name
     * @param mapper reads request parameters
     */
    public TasksFeature( TaskStore store, String server, McpJsonMapper mapper )
    {
        this.store = Objects.requireNonNull( store );
        this.server = Objects.requireNonNull( server );
        this.mapper = Objects.requireNonNull( mapper );
    }

    /** What {@code tools/call} returns instead of a result when it created a task. */
    @JsonInclude( JsonInclude.Include.NON_NULL )
    public record CreateTaskResult( @JsonProperty( "taskId" ) String taskId, @JsonProperty( "status" ) String status,
            @JsonProperty( "statusMessage" ) String statusMessage, @JsonProperty( "createdAt" ) String createdAt,
            @JsonProperty( "lastUpdatedAt" ) String lastUpdatedAt, @JsonProperty( "ttlMs" ) Long ttlMs,
            @JsonProperty( "pollIntervalMs" ) Long pollIntervalMs, @JsonProperty( "resultType" ) String resultType,
            @JsonProperty( "_meta" ) Map<String, Object> meta ) implements McpSchema.CallToolOutcome
    {
        static CreateTaskResult of( TaskStore.TaskView task )
        {
            return new CreateTaskResult( task.taskId(), task.status(), task.statusMessage(), task.createdAt().toString(),
                    task.lastUpdatedAt().toString(), TaskStore.RETENTION.toMillis(), TaskStore.POLL_INTERVAL_MS, RESULT_TYPE_TASK,
                    TasksFeature.meta( task ) );
        }
    }

    /** The result of {@code tasks/get}: the task, with its result or error once ended. */
    @JsonInclude( JsonInclude.Include.NON_NULL )
    public record GetTaskResult( @JsonProperty( "taskId" ) String taskId, @JsonProperty( "status" ) String status,
            @JsonProperty( "statusMessage" ) String statusMessage, @JsonProperty( "createdAt" ) String createdAt,
            @JsonProperty( "lastUpdatedAt" ) String lastUpdatedAt, @JsonProperty( "ttlMs" ) Long ttlMs,
            @JsonProperty( "pollIntervalMs" ) Long pollIntervalMs, @JsonProperty( "result" ) Map<String, Object> result,
            @JsonProperty( "error" ) JSONRPCError error, @JsonProperty( "resultType" ) String resultType,
            @JsonProperty( "_meta" ) Map<String, Object> meta ) implements McpSchema.Result
    {
    }

    /** The empty acknowledgement of {@code tasks/update} and {@code tasks/cancel}. */
    @JsonInclude( JsonInclude.Include.NON_NULL )
    public record AckResult( @JsonProperty( "resultType" ) String resultType, @JsonProperty( "_meta" ) Map<String, Object> meta )
            implements McpSchema.Result
    {
    }

    /**
     * @param capabilities a request's client capabilities
     * @return whether they declare this extension
     */
    public static boolean declared( McpSchema.ClientCapabilities capabilities )
    {
        return capabilities != null && capabilities.extensions() != null && capabilities.extensions().containsKey( EXTENSION_ID );
    }

    /**
     * @return the client capabilities a task needs, for a missing-capability error
     */
    public static McpSchema.ClientCapabilities requiredCapabilities()
    {
        return McpSchema.ClientCapabilities.builder().extensions( Map.of( EXTENSION_ID, Map.of() ) ).build();
    }

    @Override
    public Set<String> methods()
    {
        return Set.of( METHOD_GET, METHOD_UPDATE, METHOD_CANCEL );
    }

    @Override
    public void capabilities( McpSchema.ServerCapabilities.Builder builder )
    {
        builder.extension( EXTENSION_ID, Map.of() );
    }

    @Override
    public Mono<? extends McpAsyncResponse<? extends McpSchema.Result>> handle( McpRequestContext ctx, Object params )
    {
        return Mono.fromCallable( () -> {
            if ( !declared( ctx.clientCapabilities() ) )
            {
                throw McpException.missingClientCapability( requiredCapabilities() );
            }
            Map<String, Object> request = params == null ? Map.of() : mapper.convertValue( params, MAP );
            if ( !( request.get( "taskId" ) instanceof String taskId ) || taskId.isBlank() )
            {
                throw McpException.invalidParams( ctx.method() + " needs a taskId" );
            }
            checkNameHeader( ctx, taskId );
            if ( !store.exists( server, taskId ) )
            {
                throw McpException.invalidParams( "Unknown task: " + taskId, Map.of( "taskId", taskId ) );
            }
            McpSchema.Result result = switch ( ctx.method() )
            {
                case METHOD_GET -> get( taskId );
                case METHOD_CANCEL -> {
                    store.cancel( server, taskId );
                    yield new AckResult( McpSchema.ResultType.COMPLETE, null );
                }
                default -> {
                    // These tasks never wait for input, so there is never an outstanding
                    // request to satisfy; responses are acknowledged and ignored, as the
                    // extension prescribes for unknown keys - once their shape is valid.
                    if ( !( request.get( "inputResponses" ) instanceof Map<?, ?> ) )
                    {
                        throw McpException.invalidParams( "tasks/update needs an inputResponses object" );
                    }
                    yield new AckResult( McpSchema.ResultType.COMPLETE, null );
                }
            };
            return McpAsyncResponse.result( result );
        } );
    }

    private GetTaskResult get( String taskId )
    {
        TaskStore.TaskView task = store.get( server, taskId )
                .orElseThrow( () -> McpException.invalidParams( "Unknown task: " + taskId, Map.of( "taskId", taskId ) ) );
        return new GetTaskResult( task.taskId(), task.status(), task.statusMessage(), task.createdAt().toString(), task.lastUpdatedAt().toString(),
                TaskStore.RETENTION.toMillis(), TaskStore.POLL_INTERVAL_MS, task.result(), task.error(), McpSchema.ResultType.COMPLETE, meta( task ) );
    }

    /**
     * @return the {@code _meta} of a task reply: the {@value #META_OPERATION_ID} of the
     *         operation doing the work, for {@code getOperationStatus} and
     *         {@code cancelOperation}
     */
    static Map<String, Object> meta( TaskStore.TaskView task )
    {
        return Map.of( META_OPERATION_ID, task.operationId() );
    }

    private static void checkNameHeader( McpRequestContext ctx, String taskId )
    {
        Object headers = ctx.transportContext().get( McpHeaders.TRANSPORT_CONTEXT_KEY );
        if ( !( headers instanceof McpHeaders mcpHeaders ) || headers == McpHeaders.NOT_MIRRORED )
        {
            return; // not an HTTP request - there are no routing headers to check
        }
        McpHeader name = mcpHeaders.get( "Mcp-Name" );
        if ( name == null )
        {
            // Over HTTP the tasks binding makes Mcp-Name required for these methods.
            throw new McpException( McpSchema.ErrorCodes.HEADER_MISMATCH, "Missing required header: Mcp-Name" );
        }
        if ( name.isMalformed() || !taskId.equals( name.value() ) )
        {
            throw new McpException( McpSchema.ErrorCodes.HEADER_MISMATCH, "Mcp-Name header does not match params.taskId" );
        }
    }
}
