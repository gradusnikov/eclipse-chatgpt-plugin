package com.github.gradusnikov.eclipse.assistai.mcp.modern;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.e4.core.di.annotations.Creatable;

import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory.ToolBinding;
import com.github.gradusnikov.eclipse.assistai.mcp.McpServerFactory.ToolCallOutcome;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationForm;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationLedger;
import com.github.gradusnikov.eclipse.assistai.mcp.skills.SkillRepository;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.HmacRequestStateCodec;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.modern.server.feature.ToolsFeature;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;
import jakarta.inject.Inject;

/**
 * Builds a 2026-07-28 ("modern", stateless) MCP server from the same annotated server
 * objects, tool schemas, invocation and result conversion as the legacy
 * {@link McpServerFactory} - only the protocol around them differs.
 * <p>
 * A tool declaring a confirmation cannot block on the client here: the protocol has no
 * server-to-client requests. The first call returns an input-required result carrying
 * an {@code elicitation/create} form and a request state; the client asks the user and
 * retries with the answer. The request state is sealed by the SDK and, inside it, names
 * a single-use entry of a {@link ConfirmationLedger} bound to this server, the tool and
 * the call's arguments - so an answer cannot be reused for another call, replayed, or
 * accepted without the state that asked for it.
 */
@Creatable
public class ModernMcpServerFactory
{
    /** The key of the confirmation in {@code inputRequests} / {@code inputResponses}. */
    public static final String CONFIRM_KEY = "confirm";

    /**
     * How long the result of an answered confirmation is replayed to duplicate retries,
     * counted from when the call finished - but never past {@link #STATE_TTL} from when
     * the question was asked, since a duplicate carrying expired state is rejected by the
     * SDK before the ledger sees it. How long a question stays answerable is the
     * confirmation timeout in force when it is asked, a separate matter.
     */
    static final Duration REPLAY_RETENTION = Duration.ofMinutes( 10 );

    /** How many answered confirmations are remembered for duplicate retries. */
    static final int MAX_REMEMBERED = 256;

    /**
     * The lifetime of a sealed request state. It must outlast the longest answer window
     * plus replay, or the SDK would reject a valid late answer - or a duplicate retry -
     * before the ledger, which enforces the real deadlines, ever saw it.
     */
    static final Duration STATE_TTL = ConfirmationGate.maxTimeout().plus( REPLAY_RETENTION );

    private static final TypeRef<Map<String, Object>> MAP = new TypeRef<>()
    {
    };

    private final McpServerFactory   legacyFactory;
    private final ConfirmationGate   gate;
    private final ConfirmationLedger ledger;
    private final Clock              clock;

    /**
     * The task stores of the servers built so far, by server name. A server rebuilt -
     * for example when the HTTP servers restart after a preference change - takes over
     * its predecessor's store, so tasks handed out before the restart stay pollable and
     * their results are not lost while the operations behind them keep running.
     */
    private final Map<String, TaskStore> taskStores = new ConcurrentHashMap<>();

    /**
     * The key request states are sealed with, shared by every server this factory builds
     * so that a confirmation asked before a restart can still be answered after it - the
     * ledger, which outlives the servers too, then decides whether the answer counts.
     */
    private final byte[] stateKey = randomKey();

    /**
     * @param legacyFactory supplies tool bindings, invocation and the confirmation gate
     */
    @Inject
    public ModernMcpServerFactory( McpServerFactory legacyFactory )
    {
        this( legacyFactory, Clock.systemUTC() );
    }

    /**
     * @param legacyFactory supplies tool bindings, invocation and the confirmation gate
     * @param clock         the time source for confirmation deadlines and replay
     */
    public ModernMcpServerFactory( McpServerFactory legacyFactory, Clock clock )
    {
        this.legacyFactory = Objects.requireNonNull( legacyFactory );
        this.gate = legacyFactory.getConfirmationGate();
        this.clock = Objects.requireNonNull( clock );
        // One ledger for every server this factory builds: outstanding questions hold
        // leases from the gate's single limit, whichever server asked them.
        this.ledger = new ConfirmationLedger( gate.maxPending(), MAX_REMEMBERED, REPLAY_RETENTION, STATE_TTL, clock );
    }

    /**
     * @return the ledger of confirmations asked by the servers this factory built
     */
    ConfirmationLedger ledger()
    {
        return ledger;
    }

    /**
     * Builds a modern server for an annotated server object.
     *
     * @param serverImplementation the {@code @McpServer} object
     * @param excludedTools        tools not to register
     * @param toolPrefix           optional prefix for every tool name
     * @return the server, ready to be mounted on a transport
     */
    public McpServer createServer( Object serverImplementation, Collection<String> excludedTools, String toolPrefix )
    {
        McpJsonMapper mapper = legacyFactory.jsonMapper();
        JsonSchemaValidator validator = legacyFactory.jsonSchemaValidator();
        String serverName = legacyFactory.serverName( serverImplementation );
        var tasks = taskStores.computeIfAbsent( serverName, name -> new TaskStore( mapper, clock ) );

        Map<String, McpSyncTool> tools = new LinkedHashMap<>();
        for ( ToolBinding binding : legacyFactory.bindTools( serverImplementation, excludedTools, toolPrefix ) )
        {
            McpSchema.Tool definition = mapper.convertValue( mapper.convertValue( binding.tool(), MAP ), McpSchema.Tool.class );
            tools.put( definition.name(), McpSyncTool.of( definition,
                    ( ctx, request ) -> McpSyncResponse.result( call( ctx, request, binding, serverName, tasks, mapper ) ) ) );
        }
        List<McpSchema.Tool> definitions = tools.values().stream().map( McpSyncTool::definition ).toList();

        McpSyncToolRepository repository = new McpSyncToolRepository()
        {
            @Override
            public ToolsPage list( McpRequestContext ctx, String cursor )
            {
                return ToolsPage.of( definitions );
            }

            @Override
            public McpSyncTool find( McpRequestContext ctx, String name )
            {
                return tools.get( name );
            }
        };

        var builder = McpServer.builder()
                .serverInfo( new McpSchema.Implementation( serverName, null, legacyFactory.getVersionNumber(), null, null, null ) )
                .jsonMapper( mapper )
                .requestStateCodec( HmacRequestStateCodec.builder().key( stateKey ).ttl( STATE_TTL ).clock( clock ).jsonMapper( mapper ).build() )
                .feature( ToolsFeature.ofSync( repository, mapper, validator, 0L, McpSchema.CacheScope.PRIVATE ) )
                .feature( new TasksFeature( tasks, serverName, mapper ) );

        // Skills shipped for this server, if any: the extension's methods plus the
        // resources they are read through.
        SkillRepository skills = SkillRepository.forServer( serverName, toolPrefix );
        if ( !skills.isEmpty() )
        {
            var skillsFeature = new SkillsFeature( skills, mapper );
            builder.feature( skillsFeature ).feature( skillsFeature.resources() );
        }
        return builder.build();
    }

    private static byte[] randomKey()
    {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes( key );
        return key;
    }

    private McpSchema.CallToolOutcome call( McpRequestContext ctx, McpSchema.CallToolRequest request, ToolBinding binding, String serverName,
            TaskStore tasks, McpJsonMapper mapper )
    {
        Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();
        var callBinding = new ConfirmationLedger.Binding( serverName, binding.toolName(), ConfirmationLedger.digest( args ) );
        var prompter = new InputRequiredUserPrompter( ctx, request, callBinding, ledger, mapper );

        // A retry of a confirmation that was already acted on gets the first result back
        // rather than running the tool again.
        if ( prompter.duplicateResult() != null )
        {
            McpSchema.CallToolOutcome first = awaitDuplicate( prompter.duplicateResult() );
            // Capabilities are per request: a task handle goes only to a request that
            // declared the extension, even when an earlier request for the same
            // confirmation did. The recorded execution stands; nothing is run again.
            if ( first instanceof TasksFeature.CreateTaskResult && !TasksFeature.declared( ctx.clientCapabilities() ) )
            {
                throw McpException.missingClientCapability( TasksFeature.requiredCapabilities() );
            }
            return first;
        }

        McpSchema.CallToolOutcome result = null;
        try
        {
            // A long tool may become a task only for a request that declared the
            // extension; any other caller keeps the operation id hand-off.
            ToolCallOutcome outcome = legacyFactory.callTool( binding, prompter, args, TasksFeature.declared( ctx.clientCapabilities() ) );
            if ( outcome instanceof ToolCallOutcome.ConfirmationRequired required )
            {
                Optional<String> nonce = ledger.issue( callBinding, gate.timeout() );
                if ( nonce.isEmpty() )
                {
                    return error( "Not run: '" + binding.toolName() + "' needs the user's confirmation, but too many confirmations are "
                            + "already waiting for an answer. Try again once the user has answered them." );
                }
                return McpSchema.InputRequiredResult.builder()
                        .elicit( CONFIRM_KEY, McpSchema.ElicitFormRequest.builder( required.message(), ConfirmationForm.requestedSchema() ).build() )
                        .requestState( nonce.get() )
                        .build();
            }
            if ( outcome instanceof ToolCallOutcome.Running running )
            {
                String taskId = tasks.create( serverName, running.operation(), running.result() );
                result = TasksFeature.CreateTaskResult.of( tasks.get( serverName, taskId ).orElseThrow() );
            }
            else
            {
                result = toModern( ( (ToolCallOutcome.Completed) outcome ).result(), mapper );
            }
            return result;
        }
        finally
        {
            if ( prompter.ticket() != null )
            {
                // Duplicates of this retry get the same answer - even a failure - rather
                // than waiting for one that never comes.
                ledger.complete( prompter.ticket(), result != null ? result : error( "The confirmed call failed." ) );
            }
        }
    }

    private static McpSchema.CallToolOutcome awaitDuplicate( java.util.concurrent.CompletableFuture<Object> first )
    {
        try
        {
            return (McpSchema.CallToolOutcome) first.get( REPLAY_RETENTION.toMillis(), TimeUnit.MILLISECONDS );
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
            return error( "Interrupted while waiting for the confirmed call this retry repeats." );
        }
        catch ( ExecutionException | TimeoutException e )
        {
            return error( "The confirmed call this retry repeats did not finish." );
        }
    }

    private static McpSchema.CallToolResult error( String text )
    {
        return McpSchema.CallToolResult.builder().addContent( McpSchema.TextContent.builder( text ).build() ).isError( true ).build();
    }

    /**
     * Converts a legacy-schema tool result to the modern schema. Both serialize to the
     * same JSON apart from {@code resultType}, so the conversion goes through it.
     */
    static McpSchema.CallToolResult toModern( io.modelcontextprotocol.spec.McpSchema.CallToolResult legacy, McpJsonMapper mapper )
    {
        Map<String, Object> json = new LinkedHashMap<>( mapper.convertValue( legacy, MAP ) );
        json.put( "resultType", McpSchema.ResultType.COMPLETE );
        return mapper.convertValue( json, McpSchema.CallToolResult.class );
    }
}
