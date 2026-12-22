package com.github.gradusnikov.eclipse.assistai.mcp;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Objects;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.function.Supplier;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationGate;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ExchangeUserPrompter;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.GateOutcome;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.UserPrompter;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.Operation;
import com.github.gradusnikov.eclipse.assistai.mcp.operations.OperationRegistry;
import com.github.gradusnikov.eclipse.assistai.mcp.results.OperationStatusResponse;
import com.github.gradusnikov.eclipse.assistai.mcp.skills.SkillRepository;
import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.preferences.mcp.McpPreferenceConstants;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.json.schema.jackson2.JacksonJsonSchemaValidatorSupplier;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpServerTransportProvider;
import jakarta.inject.Inject;

@Creatable
public class McpServerFactory
{
    private final ILog              logger;

    private final OperationRegistry operationRegistry;

    private final Supplier<ToolResponseFormat> responseFormat;

    private final ConfirmationGate confirmationGate;

    /**
     * Creates a factory whose servers use the response format set for the HTTP servers.
     *
     * @param logger                       The plug-in logger
     * @param operationRegistry            The registry for long-running operations
     * @param confirmationGate             Decides whether tools declaring a confirmation may run
     */
    @Inject
    public McpServerFactory( ILog logger, OperationRegistry operationRegistry, ConfirmationGate confirmationGate )
    {
        this( logger, operationRegistry, McpServerFactory::responseFormatFromPreferences, confirmationGate );
    }

    private McpServerFactory( ILog logger, OperationRegistry operationRegistry, Supplier<ToolResponseFormat> responseFormat,
            ConfirmationGate confirmationGate )
    {
        this.logger = logger;
        this.operationRegistry = operationRegistry;
        this.responseFormat = responseFormat;
        this.confirmationGate = confirmationGate == null ? new ConfirmationGate() : confirmationGate;
    }

    /**
     * Creates a factory with plain-text responses as its fallback format.
     *
     * @param logger            The plug-in logger
     * @param operationRegistry The registry for long-running operations
     */
    public McpServerFactory( ILog logger, OperationRegistry operationRegistry )
    {
        this( logger, operationRegistry, ToolResponseFormat.PLAIN );
    }

    /**
     * Creates a factory with a fixed response format, primarily for tests.
     *
     * @param logger            The plug-in logger
     * @param operationRegistry The registry for long-running operations
     * @param responseFormat    The response format to use
     */
    McpServerFactory( ILog logger, OperationRegistry operationRegistry, ToolResponseFormat responseFormat )
    {
        this( logger, operationRegistry, responseFormat, new ConfirmationGate() );
    }

    /**
     * Creates a factory with a fixed response format and confirmation gate, primarily
     * for tests.
     *
     * @param logger           The plug-in logger
     * @param operationRegistry The registry for long-running operations
     * @param responseFormat   The response format to use
     * @param confirmationGate Decides whether tools declaring a confirmation may run
     */
    public McpServerFactory( ILog logger, OperationRegistry operationRegistry, ToolResponseFormat responseFormat, ConfirmationGate confirmationGate )
    {
        this( logger, operationRegistry, () -> responseFormat, confirmationGate );
    }

    /**
     * @param format looked up whenever a server is built or a result created
     * @return a factory like this one, whose servers represent results in that format
     */
    public McpServerFactory withResponseFormat( Supplier<ToolResponseFormat> format )
    {
        return new McpServerFactory( logger, operationRegistry, format, confirmationGate );
    }

    private static ToolResponseFormat responseFormatFromPreferences()
    {
        Activator activator = Activator.getDefault();
        return activator == null ? ToolResponseFormat.PLAIN
                : ToolResponseFormat.parse( activator.getPreferenceStore().getString( McpPreferenceConstants.ASSISTAI_MCP_RESPONSE_FORMAT ) );
    }

    private McpSchema.Implementation createImplementationInfo( Object serverImplementation )
    {
        var mcpServerAnnotation = serverImplementation.getClass().getAnnotation( com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer.class );

        var serverName = mcpServerAnnotation.name();
        var version = getVersionNumber();
        McpSchema.Implementation info = McpSchema.Implementation.builder( serverName, version ).build();
        return info;
    }

    /**
     * @param serverImplementation an {@code @McpServer} object
     * @return the server's name
     */
    public String serverName( Object serverImplementation )
    {
        requireMcpServerAnnotation( serverImplementation );
        return serverImplementation.getClass().getAnnotation( com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer.class ).name();
    }

    /**
     * @return a JSON mapper of the kind the servers use, injected explicitly rather than
     *         found through {@code McpJsonDefaults}, whose service lookup does not work
     *         across OSGi bundles
     */
    public McpJsonMapper jsonMapper()
    {
        return new JacksonMcpJsonMapperSupplier().get();
    }

    /**
     * @return a JSON schema validator of the kind the servers use
     */
    public JsonSchemaValidator jsonSchemaValidator()
    {
        return createJsonSchemaValidator();
    }

    public String getVersionNumber()
    {
        return Optional.ofNullable( FrameworkUtil.getBundle( McpServerFactory.class ) )
        		.map( Bundle::getVersion )
        		.map( Object::toString )
        		.orElse( "1.0.0" );
    }

    private McpSchema.ServerCapabilities createCapabilities()
    {
        McpSchema.ServerCapabilities capabilities = McpSchema.ServerCapabilities.builder()
        		.logging()
        		.prompts( false )
        		.resources( false, false )
        		.tools( true )
                .build();
        return capabilities;
    }

    /**
     * Executes a tool call with the provided arguments.
     * 
     * <p>
     * A tool declaring {@link com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool#confirm()}
     * passes the {@link ConfirmationGate} after its arguments are validated and before
     * anything is dispatched - on both the normal and the long-execution path - so a
     * declined, dismissed or unanswered confirmation never starts the tool body.
     *
     * The tool is dispatched by its own name, {@link ToolBinding#toolName()}, never by
     * the advertised one: with a configured prefix the advertised name is
     * {@code <prefix><name>}, which the tool's executor does not know.
     *
     * @param binding  The tool
     * @param prompter Asks the person behind the calling client
     * @param args     The arguments for the tool call
     *
     * @return The result of the tool call
     */
    private CallToolResult executeCallTool( ToolBinding binding, UserPrompter prompter, Map<String, Object> args )
    {
        ToolCallOutcome outcome = callTool( binding, prompter, args );
        if ( outcome instanceof ToolCallOutcome.Completed completed )
        {
            return completed.result();
        }
        // A blocking prompter answers in place; only a return-and-retry protocol can
        // carry an input request back, and that one calls callTool itself.
        return McpSchema.CallToolResult.builder()
                .addTextContent( "Not run: '" + binding.toolName() + "' needs a confirmation this protocol cannot carry." ).isError( true ).build();
    }

    /**
     * What a protocol-independent tool call produced.
     */
    public sealed interface ToolCallOutcome
    {
        /**
         * The call finished - successfully, with a tool error, or refused.
         *
         * @param result the tool result, in the legacy schema both protocols serialize alike
         */
        record Completed( CallToolResult result ) implements ToolCallOutcome
        {
        }

        /**
         * The tool needs the user's confirmation and the prompter could not ask in place;
         * nothing was dispatched.
         *
         * @param message the rendered question
         */
        record ConfirmationRequired( String message ) implements ToolCallOutcome
        {
        }

        /**
         * A long-execution tool outlived its inline wait and the caller asked to be
         * handed the running work rather than an operation id text.
         *
         * @param operation the registered operation doing the work
         * @param result    completes with the tool result - successful or a tool
         *                  error - once the work ends
         */
        record Running( Operation operation, CompletableFuture<CallToolResult> result ) implements ToolCallOutcome
        {
        }
    }

    /**
     * A tool as both protocol stacks register it.
     *
     * @param tool           the advertised definition, prefixed name included
     * @param toolName       the tool's own (unprefixed) name
     * @param executor       invokes the tool's method
     * @param responseFormat the representation its results use
     */
    public record ToolBinding( McpSchema.Tool tool, String toolName, ToolExecutor executor, ToolResponseFormat responseFormat )
    {
    }

    /**
     * Calls a bound tool: validation, confirmation gate, normal or long-execution
     * dispatch and result conversion, independent of the protocol carrying the call.
     *
     * @param binding  the tool
     * @param prompter asks the person behind the calling client
     * @param args     the call's arguments
     * @return the result, or that a confirmation must first travel back to the client
     */
    public ToolCallOutcome callTool( ToolBinding binding, UserPrompter prompter, Map<String, Object> args )
    {
        return callTool( binding.executor(), binding.toolName(), prompter, args, binding.responseFormat(), false );
    }

    /**
     * Like {@link #callTool(ToolBinding, UserPrompter, Map)}, but a long-execution tool
     * that outlives its inline wait yields {@link ToolCallOutcome.Running} - for a
     * protocol that can hand the caller a task - instead of the operation id text.
     *
     * @param binding     the tool
     * @param prompter    asks the person behind the calling client
     * @param args        the call's arguments
     * @param allowRunning whether a running result may be returned
     * @return the outcome
     */
    public ToolCallOutcome callTool( ToolBinding binding, UserPrompter prompter, Map<String, Object> args, boolean allowRunning )
    {
        return callTool( binding.executor(), binding.toolName(), prompter, args, binding.responseFormat(), allowRunning );
    }

    private ToolCallOutcome callTool( ToolExecutor executor, String toolName, UserPrompter prompter, Map<String, Object> args,
            ToolResponseFormat responseFormat )
    {
        return callTool( executor, toolName, prompter, args, responseFormat, false );
    }

    private ToolCallOutcome callTool( ToolExecutor executor, String toolName, UserPrompter prompter, Map<String, Object> args,
            ToolResponseFormat responseFormat, boolean allowRunning )
    {
        try
        {
            executor.validateArguments( toolName, args );
            var annotation = executor.getToolAnnotation( toolName );
            String confirm = annotation.map( com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool::confirm ).orElse( "" );
            GateOutcome outcome = confirmationGate.check( toolName, confirm, args, prompter );
            if ( outcome instanceof GateOutcome.Denied denied )
            {
                return new ToolCallOutcome.Completed( denied.toCallToolResult() );
            }
            if ( outcome instanceof GateOutcome.InputRequired required )
            {
                return new ToolCallOutcome.ConfirmationRequired( required.message() );
            }
            boolean longExecution = annotation.map( com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool::longExecution ).orElse( Boolean.FALSE );
            if ( longExecution && allowRunning )
            {
                return startLongTool( executor, toolName, args, annotation.get(), responseFormat );
            }
            if ( longExecution )
            {
                return new ToolCallOutcome.Completed( executeLongTool( executor, toolName, args, annotation.get(), responseFormat ) );
            }
            var result = executor.call( toolName, args ).get();
            return new ToolCallOutcome.Completed( createCallToolResult( result, responseFormat ) );
        }
        catch ( Exception e )
        {
            if ( logger != null )
            {
                logger.error( e.getMessage(), e );
            }
            return new ToolCallOutcome.Completed( createErrorResult( e ) );
        }
    }

    /**
     * Runs a tool that may outlive the client's tool call timeout.
     * <p>
     * The work is registered as an {@link Operation} before it starts, so that
     * when the inline wait runs out the caller can be handed its id rather than
     * an error. The tool keeps running and its result is kept for collection -
     * which is the whole difference from the old behaviour, where a slow tool
     * was abandoned by the client while still running invisibly, and its result
     * was thrown away.
     *
     * @param executor       The tool executor
     * @param toolName       The tool's name
     * @param args           The arguments for the tool call
     * @param annotation     The annotation defining the long-running behavior
     * @param responseFormat The representation to include in the result
     *
     * @return The inline result or an operation hand-off
     */
    private CallToolResult executeLongTool( ToolExecutor executor, String toolName, Map<String, Object> args,
            com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool annotation, ToolResponseFormat responseFormat )
    {
        Operation operation = operationRegistry.register( toolName, describeArguments( args ) );
        var future = executor.call( toolName, args, operation );
        operationRegistry.attachFuture( operation, future );

        int inlineWait = resolveInlineWait( args, annotation );
        Object result = operationRegistry.awaitOrHandOff( operation, inlineWait );
        if ( operation.isCancelRequested() )
        {
            // Cancelled during the inline wait, from cancelOperation or the Progress view.
            return createCancelledResult( operation );
        }
        if ( future.isCompletedExceptionally() && !future.isCancelled() )
        {
            // The registry folds the tool's exception into its "Error: ..." text; it is
            // still a failed call, as it would be had the tool run inline.
            return McpSchema.CallToolResult.builder().addContent( createTextContent( String.valueOf( result ) ) ).isError( true ).build();
        }
        return createCallToolResult( result, responseFormat );
    }

    /**
     * Starts a long-execution tool as an {@link Operation}, waits inline as long as the
     * annotation allows, and hands back the running work if it has not finished.
     */
    private ToolCallOutcome startLongTool( ToolExecutor executor, String toolName, Map<String, Object> args,
            com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool annotation, ToolResponseFormat responseFormat ) throws InterruptedException
    {
        Operation operation = operationRegistry.register( toolName, describeArguments( args ) );
        var future = executor.call( toolName, args, operation );
        operationRegistry.attachFuture( operation, future );
        // A cancelled run ends with a CancellationException, which has no message: the
        // caller would read only "Error: CancellationException: ". A tool that returns on
        // its interrupt may also win the race with the cancel and return a value.
        CompletableFuture<CallToolResult> result = future.handle( ( value, error ) -> operation.isCancelRequested()
                ? createCancelledResult( operation )
                : error == null ? createCallToolResult( value, responseFormat )
                : createErrorResult( error instanceof Exception exception ? exception : new RuntimeException( error ) ) );

        int inlineWait = resolveInlineWait( args, annotation );
        if ( inlineWait > 0 )
        {
            try
            {
                return new ToolCallOutcome.Completed( result.get( inlineWait, java.util.concurrent.TimeUnit.SECONDS ) );
            }
            catch ( java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e )
            {
                // still running - handed over below
            }
        }
        return result.isDone() ? new ToolCallOutcome.Completed( result.join() ) : new ToolCallOutcome.Running( operation, result );
    }

    /**
     * How long to wait inline before handing back an operation id. A tool may
     * let the caller override the annotation's default through one of its own
     * arguments, unless that argument means something other than seconds.
     */
    private int resolveInlineWait( Map<String, Object> args, com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool annotation )
    {
        String param = annotation.inlineWaitParam();
        if ( param == null || param.isBlank() || args == null )
        {
            return annotation.inlineWait();
        }
        Object value = args.get( param );
        if ( value == null )
        {
            return annotation.inlineWait();
        }
        try
        {
            return Integer.parseInt( String.valueOf( value ).trim() );
        }
        catch ( NumberFormatException e )
        {
            return annotation.inlineWait();
        }
    }

    /**
     * A short "what is this operation working on" line, built from the call's
     * arguments.
     */
    private String describeArguments( Map<String, Object> args )
    {
        if ( args == null || args.isEmpty() )
        {
            return "";
        }
        String description = args.entrySet().stream()
        		.filter( entry -> entry.getValue() != null && !String.valueOf( entry.getValue() ).isBlank() )
                .map( entry -> entry.getKey() + "=" + String.valueOf( entry.getValue() ) )
                .collect( Collectors.joining( ", " ) );
        return description.length() > 120 ? description.substring( 0, 117 ) + "..." : description;
    }

    /**
     * Adapts a tool's Java return value to an MCP tool result. MCP results and
     * content objects are preserved; ordinary values retain the historical text
     * conversion. Collections allow a tool to return mixed text, image and
     * resource content in a stable order.
     *
     * @param result The result object from tool execution
     *
     * @return A content-aware MCP tool result
     */
    CallToolResult createCallToolResult( Object result )
    {
        return createCallToolResult( result, currentResponseFormat() );
    }

    /**
     * Adapts a Java return value to the requested MCP result representation.
     *
     * @param result         The result object from tool execution
     * @param responseFormat The representation to include in the result
     *
     * @return The content-aware MCP tool result
     */
    private CallToolResult createCallToolResult( Object result, ToolResponseFormat responseFormat )
    {
        if ( result instanceof CallToolResult callToolResult )
        {
            return callToolResult;
        }

        var builder = McpSchema.CallToolResult.builder().isError( false );

        if ( result instanceof StructuredToolResult structured )
        {
            // A tool only wraps its payload when the text has to say something the
            // payload does not - paged console output, say.
            Map<String, Object> content = McpJson.toMap( structured.data() );
            addStructuredResult( builder, content, structured.text(), responseFormat );
            builder.isError( reportsFailure( content ) );
        } 
        else if ( result instanceof Record payload )
        {
            // When text is requested it is rendered rather than escaped: a multi-line
            // string is fenced instead of collapsed into one line of \n. McpPlainText
            // is applied to the same map used for structuredContent, so Both cannot
            // describe two different outcomes.
            Map<String, Object> content = McpJson.toMap( payload );
            addStructuredResult( builder, content, McpPlainText.render( content ), responseFormat );
            builder.isError( reportsFailure( content ) );
        } 
        else {        	
        	addResultContent( builder, result );
        	builder.isError( result instanceof String text && text.startsWith( "Error:" ) );
        }

        return builder.build();
    }

    /**
     * Whether a structured payload says the call did not do what was asked.
     * <p>
     * Tools report failures as {@code diagnostics} beside whatever they did manage to
     * collect, rather than throwing. The payload keeps that detail; {@code isError} is
     * what a client checks first, and it used to be false for every one of them, so a
     * missing plug-in or an unknown project read as success unless the client also
     * parsed the diagnostics. Codes that are only warnings do not count - see
     * {@link com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode#failsCall()}.
     */
    static boolean reportsFailure( Map<?, ?> content )
    {
        if ( content == null )
        {
            return false;
        }
        // getOperationStatus: an operation that failed, or an id nobody knows, is a
        // failed poll, and a finished operation's own result is judged as it would have
        // been had the tool returned it inline. CANCELLED was asked for, so it is not.
        if ( content.containsKey( "operationId" ) && content.get( "state" ) instanceof String state
                && ( "FAILED".equals( state ) || "UNKNOWN".equals( state ) ) )
        {
            return true;
        }
        if ( content.get( "result" ) instanceof Map<?, ?> nested && reportsFailure( nested ) )
        {
            return true;
        }
        if ( !( content.get( "diagnostics" ) instanceof Collection<?> diagnostics ) )
        {
            return false;
        }
        return diagnostics.stream().anyMatch( diagnostic -> {
            Object code = diagnostic instanceof Map<?, ?> map ? map.get( "code" ) : null;
            if ( code == null )
            {
                return true;
            }
            try
            {
                return com.github.gradusnikov.eclipse.assistai.mcp.results.DiagnosticCode.valueOf( code.toString() ).failsCall();
            }
            catch ( IllegalArgumentException e )
            {
                return true;
            }
        } );
    }

    /**
     * Adds plain text, structured JSON, or both representations to a result builder.
     *
     * @param builder           The result builder to update
     * @param structuredContent The structured result payload
     * @param text              The plain-text result payload
     * @param responseFormat    The representation to include
     */
    private void addStructuredResult( McpSchema.CallToolResult.Builder builder,
            Map<String, Object> structuredContent,
            String text,
            ToolResponseFormat responseFormat )
    {
    	// PLAIN & BOTH
        if ( responseFormat != ToolResponseFormat.JSON )
        {
            builder.addContent( createTextContent( text ) );
        }
        // Keep the canonical payload available for in-process consumers such as the
        // resource cache. ToolResultTextFormatter controls what enters the model
        // conversation, so retaining it here does not duplicate conversation tokens.
        builder.structuredContent( structuredContent );
    }

    /**
     * @return the format to use now, plain text if none is known
     */
    private ToolResponseFormat currentResponseFormat()
    {
        return Objects.requireNonNullElse( responseFormat.get(), ToolResponseFormat.PLAIN );
    }

    private void addResultContent( McpSchema.CallToolResult.Builder builder, Object result )
    {
        switch ( result )
        {
            case null -> builder.addContent( createTextContent( "" ) );
            case McpSchema.Content content -> builder.addContent( content );
            case Collection<?> items -> items.forEach( item -> addResultContent( builder, item ) );
            default -> builder.addContent( createTextContent( result.toString() ) );
        }
    }

    private McpSchema.TextContent createTextContent( String text )
    {
        return McpSchema.TextContent.builder( text )
        		.annotations( McpSchema.Annotations.builder().audience( List.of( McpSchema.Role.ASSISTANT ) ).build() )
                .build();
    }

    /**
     * The error a long tool call returns when its operation was cancelled while the
     * caller was still waiting for it.
     */
    CallToolResult createCancelledResult( Operation operation )
    {
        var content = McpSchema.TextContent.builder( "Error: " + operation.cancelledMessage() ).build();
        return McpSchema.CallToolResult.builder().addContent( content ).isError( true ).build();
    }

    public CallToolResult createErrorResult( Exception e )
    {
        Throwable root = ExceptionUtils.getRootCause( e );
        if ( ( root instanceof java.util.concurrent.CancellationException || root instanceof InterruptedException )
                && ( root.getMessage() == null || root.getMessage().isBlank() ) )
        {
            // Neither carries a message, so the root cause message would be a bare
            // class name followed by a colon.
            var content = McpSchema.TextContent.builder( "Error: the tool call was "
                    + ( root instanceof InterruptedException ? "interrupted" : "cancelled" ) + "." ).build();
            return McpSchema.CallToolResult.builder().addContent( content ).isError( true ).build();
        }
        var cause = ExceptionUtils.getRootCauseMessage( e );
        var content = McpSchema.TextContent.builder( "Error: " + cause ).build();
        return McpSchema.CallToolResult.builder().addContent( content ).isError( true ).build();
    }

    /**
     * Extracts tool definitions from methods annotated with
     * {@link com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool}.
     * <p>
     * This method processes the annotations on methods and their parameters to
     * create MCP tool definitions that can be registered with an MCP server.
     * 
     * @param responseFormat The representation advertised and returned by the tools
     * @param methods        The methods to extract tool definitions from
     *
     * @return List of tool definitions
     */
    List<McpSchema.Tool> extractAnnotatedTools( ToolResponseFormat responseFormat, Method... methods )
    {
        var tools = new ArrayList<McpSchema.Tool>();

        for ( Method method : methods )
        {
            var toolAnnotation = method.getAnnotation( com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool.class );
            if ( toolAnnotation != null )
            {
                var properties = new LinkedHashMap<String, Object>();
                var required = new ArrayList<String>();

                for ( var param : method.getParameters() )
                {
                    ToolParam toolParamAnnotation = param.getAnnotation( ToolParam.class );
                    if ( toolParamAnnotation != null )
                    {
                        String name = ToolExecutor.toParamName( param );
                        properties.put( name, Map.of( "type", toolParamAnnotation.type(), "description", toolParamAnnotation.description() ) );
                        if ( toolParamAnnotation.required() )
                        {
                            required.add( name );
                        }
                    }
                }
                Map<String, Object> schema = new LinkedHashMap<>();
                schema.put( "type", toolAnnotation.type() );
                schema.put( "properties", properties );
                schema.put( "required", required );
                schema.put( "additionalProperties", false );

                var toolBuilder = McpSchema.Tool.builder( toolAnnotation.name(), schema ).title( toolAnnotation.name() )
                        .description( describeTool( toolAnnotation ) );

                // The MCP SDK automatically adds serialized structuredContent as text
                // whenever outputSchema is present and content is empty. Therefore JSON
                // deliberately omits the schema so it remains JSON-only on the wire.
                // Both advertises the schema and already supplies explicit text.
                Map<String, Object> outputSchema = McpOutputSchemas.forType( toolAnnotation.outputType() );
                if ( outputSchema != null && responseFormat == ToolResponseFormat.BOTH )
                {
                    toolBuilder.outputSchema( outputSchema );
                }

                tools.add( toolBuilder.build() );
            }
        }
        return tools;
    }

    /**
     * The description a client sees. A long execution tool advertises its own
     * protocol, so the model learns from the schema that a slow call hands back
     * an operation id instead of failing.
     */
    private String describeTool( com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool toolAnnotation )
    {
        if ( !toolAnnotation.longExecution() )
        {
            return toolAnnotation.description();
        }
        return toolAnnotation.description() + " This tool can run longer than a tool call is allowed to take. If it has not finished after "
                + toolAnnotation.inlineWait() + "s you get an operationId instead of the result and the work carries on: poll it with"
                + " getOperationStatus (which can also page the output), or stop it with cancelOperation.";
    }

    /**
     * Adds the shared operation tools to any server that declares a long
     * execution tool. The handler uses the same annotation-driven discovery and
     * schema generation as regular MCP server tools.
     *
     * @param prefix         The optional tool-name prefix
     * @param responseFormat The representation returned by the operation tools
     *
     * @return The shared operation tool bindings
     */
    private List<ToolBinding> bindOperationTools( String prefix, ToolResponseFormat responseFormat )
    {
        return bindTools( new OperationTools( operationRegistry ), Collections.emptySet(), prefix, responseFormat );
    }

    static final class OperationTools
    {
        private final OperationRegistry operationRegistry;

        OperationTools( OperationRegistry operationRegistry )
        {
            this.operationRegistry = operationRegistry;
        }

        @Tool( name = "getOperationStatus",
               description = "Reports on a long running operation: its state, elapsed time, progress, "
                   + "result once finished, and optionally process output and/or typed intermediate results "
                   + "(e.g. JUnit 'summary' or 'results' published per test while the run is still going). "
                   + "When waitSeconds is omitted, an auto-increasing backoff is used per operation: "
                   + "2 s, 3 s, 5 s, 10 s, 15 s (capped). Pass an explicit value to override. "
                   + "While the operation is RUNNING, all published intermediate results are always shown. "
                   + "After it finishes, pass includeResults to retrieve specific types.",
               type = "object",
               outputType = OperationStatusResponse.class )
        public StructuredToolResult getOperationStatus(
                @ToolParam( name = "operationId",
                            description = "The operationId handed back by the tool that started "
                                + "the work (e.g. 'op-3'). Use listOperations if you lost it." )
                String operationId,
                @ToolParam( name = "outputOffset", type = "integer",
                            description = "0-based index of the first output line to return. "
                                + "Negative counts back from the end, so -100 is the last 100 lines. Default: 0.",
                            required = false )
                String outputOffset,
                @ToolParam( name = "outputLimit", type = "integer",
                            description = "Number of output lines to return (default: 0, meaning none). "
                                + "The reply reports the total and the next offset.",
                            required = false )
                String outputLimit,
                @ToolParam( name = "waitSeconds", type = "integer",
                            description = "Seconds to block for the operation to finish before replying. "
                                + "Omit (or pass null) to use the automatic backoff sequence "
                                + "(2 s → 3 s → 5 s → 10 s → 15 s). Pass 0 to reply immediately.",
                            required = false )
                String waitSeconds,
                @ToolParam( name = "includeResults",
                            description = "Comma-separated result-type keys to include in the reply "
                                + "(e.g. 'summary', 'results', 'summary,results'), or 'all' for every type. "
                                + "When omitted, only a hint is shown listing the available types and their "
                                + "qualifier ('intermediate' if still running, 'final' if finished), "
                                + "similar to how console output is hinted when outputLimit is not set.",
                            required = false )
                String includeResults )
        {
            // null/blank waitSeconds → -1 → auto-backoff in the registry
            int wait = ( waitSeconds == null || waitSeconds.isBlank() ) ? -1 : intArg( waitSeconds, 0 );
            String text = operationRegistry.getOperationStatus(
                operationId,
                intArg( outputOffset, 0 ),
                intArg( outputLimit, 0 ),
                wait,
                ( includeResults == null || includeResults.isBlank() ) ? null : includeResults );

            // Described after the wait, so a caller that blocked until the operation
            // finished gets its structured result rather than a snapshot of it running.
            OperationStatusResponse status = operationRegistry.find( operationId )
                    .map( OperationStatusResponse::from )
                    .orElseGet( () -> OperationStatusResponse.unknown( operationId ) );

            return StructuredToolResult.of( status, text );
        }


        @Tool( name = "listOperations", description = "Lists long running operations - those still running and the last few that finished - with their operationId, state and elapsed time.", type = "object" )
        public String listOperations()
        {
            return operationRegistry.listOperations();
        }

        @Tool( name = "cancelOperation", description = "Stops a running operation - terminating the test JVM, build or search behind it. Use when an operation is stuck or no longer needed.", type = "object" )
        public String cancelOperation( @ToolParam( name = "operationId", description = "The operationId to stop (e.g. 'op-3')." )
        String operationId )
        {
            return operationRegistry.cancelOperation( operationId );
        }
    }

    private static int intArg( String value, int fallback )
    {
        if ( value == null || value.isBlank() )
        {
            return fallback;
        }
        try
        {
            return Integer.parseInt( value.trim() );
        }
        catch ( NumberFormatException e )
        {
            return fallback;
        }
    }

    public McpSyncServer createSyncServer( Object serverImplementation, McpServerTransportProvider transportProvider )
    {
        return createSyncServer( serverImplementation, transportProvider, Collections.emptySet(), "" );
    }

    public McpSyncServer createSyncServer( Object serverImplementation, McpServerTransportProvider transportProvider, Collection<String> excludedTools )
    {
        return createSyncServer( serverImplementation, transportProvider, excludedTools, "" );
    }

    public McpSyncServer createSyncServer( Object serverImplementation, McpServerTransportProvider transportProvider, Collection<String> excludedTools,
            String toolPrefix )
    {
        requireMcpServerAnnotation( serverImplementation );

        var info = createImplementationInfo( serverImplementation );
        var toolSpecifications = createToolSpecifications( serverImplementation, excludedTools, toolPrefix );
        var capabilities = createCapabilities();
        return McpServer.sync( transportProvider ).serverInfo( info ).capabilities( capabilities ).tools( toolSpecifications )
                .resources( createSkillResources( serverImplementation, toolPrefix ) )
                .requestTimeout( serverRequestTimeout() )
                .jsonMapper( new JacksonMcpJsonMapperSupplier().get() ).jsonSchemaValidator( createJsonSchemaValidator() ).build();
    }

    public McpSyncServer createSyncServer( Object serverImplementation, HttpServletStreamableServerTransportProvider transportProvider )
    {
        return createSyncServer( serverImplementation, transportProvider, Collections.emptySet(), "" );
    }

    public McpSyncServer createSyncServer( Object serverImplementation, HttpServletStreamableServerTransportProvider transportProvider,
            Collection<String> excludedTools )
    {
        return createSyncServer( serverImplementation, transportProvider, excludedTools, "" );
    }

    public McpSyncServer createSyncServer( Object serverImplementation, HttpServletStreamableServerTransportProvider transportProvider,
            Collection<String> excludedTools, String toolPrefix )
    {
        requireMcpServerAnnotation( serverImplementation );

        var info = createImplementationInfo( serverImplementation );
        var toolSpecifications = createToolSpecifications( serverImplementation, excludedTools, toolPrefix );
        var capabilities = createCapabilities();
        return McpServer.sync( transportProvider ).serverInfo( info ).capabilities( capabilities ).tools( toolSpecifications )
                .resources( createSkillResources( serverImplementation, toolPrefix ) )
                .requestTimeout( serverRequestTimeout() )
                .jsonMapper( new JacksonMcpJsonMapperSupplier().get() ).jsonSchemaValidator( createJsonSchemaValidator() ).build();
    }

    /**
     * The skills shipped for a server, as plain resources. Legacy clients have no
     * skills extension, but a resource-aware one can still list and read the files at
     * the same {@code skill://} URIs the 2026-07-28 server publishes.
     */
    private List<McpServerFeatures.SyncResourceSpecification> createSkillResources( Object serverImplementation, String toolPrefix )
    {
        SkillRepository skills = SkillRepository.forServer( serverName( serverImplementation ), toolPrefix );
        List<McpServerFeatures.SyncResourceSpecification> resources = new ArrayList<>();
        for ( SkillRepository.SkillFile file : skills.files() )
        {
            var resource = McpSchema.Resource.builder().uri( file.uri() ).name( file.uri().substring( SkillRepository.SCHEME.length() ) )
                    .mimeType( file.mimeType() ).size( file.size() ).build();
            McpSchema.ResourceContents contents = file.mimeType().startsWith( "text/" ) || "application/json".equals( file.mimeType() )
                    ? new McpSchema.TextResourceContents( file.uri(), file.mimeType(), file.text() )
                    : new McpSchema.BlobResourceContents( file.uri(), file.mimeType(), java.util.Base64.getEncoder().encodeToString( file.bytes() ) );
            resources.add( new McpServerFeatures.SyncResourceSpecification( resource,
                    ( exchange, request ) -> new McpSchema.ReadResourceResult( List.of( contents ) ) ) );
        }
        return resources;
    }

    /**
     * The deadline for requests the server sends to its client. The only such request
     * that waits on a person is a confirmation, and each confirmation enforces its own
     * deadline - the timeout in force when it is asked - so this is just a ceiling above
     * every timeout the gate honours. Fixing the confirmation timeout here instead would
     * freeze it at server build time.
     */
    private static java.time.Duration serverRequestTimeout()
    {
        return ConfirmationGate.maxTimeout().plusSeconds( 30 );
    }

    /**
     * @return the gate that decides whether a tool declaring a confirmation may run
     */
    public ConfirmationGate getConfirmationGate()
    {
        return confirmationGate;
    }

    private UserPrompter prompterFor( McpSyncServerExchange exchange )
    {
        return new ExchangeUserPrompter( exchange, confirmationGate.timeout() );
    }

    static JsonSchemaValidator createJsonSchemaValidator()
    {
        return new LenientJsonSchemaValidator( createStrictJsonSchemaValidator() );
    }

    /** The SDK loads draft schemas from the context class loader, which can belong to another bundle. */
    public static JsonSchemaValidator createStrictJsonSchemaValidator()
    {
        var thread = Thread.currentThread();
        var originalClassLoader = thread.getContextClassLoader();
        thread.setContextClassLoader( com.networknt.schema.SchemaRegistry.class.getClassLoader() );
        try
        {
            return new JacksonJsonSchemaValidatorSupplier().get();
        }
        finally
        {
            thread.setContextClassLoader( originalClassLoader );
        }
    }

    private List<SyncToolSpecification> createToolSpecifications( Object serverImplementation, Collection<String> excludedTools, String toolPrefix )
    {
        return toSpecifications( bindTools( serverImplementation, excludedTools, toolPrefix ) );
    }

    /**
     * Creates legacy tool specifications using a fixed response representation.
     *
     * @param serverImplementation The object containing annotated tool methods
     * @param excludedTools        Tool names that must not be registered
     * @param toolPrefix           The optional prefix added to registered tool names
     * @param responseFormat       The representation returned by the registered handlers
     *
     * @return The tool specifications to register with the server
     */
    List<SyncToolSpecification> createToolSpecifications( Object serverImplementation, Collection<String> excludedTools, String toolPrefix,
            ToolResponseFormat responseFormat )
    {
        return toSpecifications( bindTools( serverImplementation, excludedTools, toolPrefix, responseFormat ) );
    }

    private List<SyncToolSpecification> toSpecifications( List<ToolBinding> bindings )
    {
        return bindings.stream()
                .map( binding -> McpServerFeatures.SyncToolSpecification.builder().tool( binding.tool() )
                        .callHandler( ( exchange, request ) -> executeCallTool( binding, prompterFor( exchange ), request.arguments() ) )
                        .build() )
                .collect( Collectors.toList() );
    }

    /**
     * Binds the tools of an annotated server object - and, if any of them runs long,
     * the shared operation tools - for registration with either protocol stack.
     *
     * @param serverImplementation The object containing annotated tool methods
     * @param excludedTools        Tool names that must not be registered
     * @param toolPrefix           The optional prefix added to registered tool names
     * @return The bindings, in registration order
     */
    public List<ToolBinding> bindTools( Object serverImplementation, Collection<String> excludedTools, String toolPrefix )
    {
        requireMcpServerAnnotation( serverImplementation );
        return bindTools( serverImplementation, excludedTools, toolPrefix, currentResponseFormat() );
    }

    /**
     * Binds tools using a fixed response representation.
     *
     * @param serverImplementation The object containing annotated tool methods
     * @param excludedTools        Tool names that must not be registered
     * @param toolPrefix           The optional prefix added to registered tool names
     * @param responseFormat       The representation returned by the registered handlers
     *
     * @return The bindings, in registration order
     */
    private List<ToolBinding> bindTools( Object serverImplementation, Collection<String> excludedTools, String toolPrefix,
            ToolResponseFormat responseFormat )
    {
        var excluded = Set.copyOf( excludedTools );
        var prefix = ( toolPrefix != null && !toolPrefix.isBlank() ) ? toolPrefix : "";
        var executor = new ToolExecutor( serverImplementation );
        var tools = extractAnnotatedTools( responseFormat, executor.getFunctions() );
        if ( tools.isEmpty() )
        {
            logger.warn( "No tools found in " + serverImplementation.getClass() );
        }
        var bindings = tools.stream().filter( tool -> !excluded.contains( tool.name() ) ).map( tool -> {
            var prefixedTool = prefix.isEmpty() ? tool
                    : McpSchema.Tool.builder( prefix + tool.name(), tool.inputSchema() ).title( prefix + tool.name() ).description( tool.description() )
                            .outputSchema( tool.outputSchema() ).annotations( tool.annotations() ).meta( tool.meta() ).build();
            return new ToolBinding( prefixedTool, tool.name(), executor, responseFormat );
        } ).collect( Collectors.toList() );

        boolean hasLongExecutionTool = Arrays.stream( executor.getFunctions() )
                .map( method -> method.getAnnotation( com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool.class ) ).filter( Objects::nonNull )
                .anyMatch( com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool::longExecution );
        if ( hasLongExecutionTool )
        {
            var withOperationTools = new ArrayList<>( bindings );
            bindOperationTools( prefix, responseFormat ).stream().filter( binding -> !excluded.contains( binding.toolName() ) )
                    .forEach( withOperationTools::add );
            return withOperationTools;
        }
        return bindings;
    }

    public List<String> listToolNames( Object serverImplementation )
    {
        var executor = new ToolExecutor( serverImplementation );
        return extractAnnotatedTools( currentResponseFormat(), executor.getFunctions() ).stream().map( McpSchema.Tool::name ).collect( Collectors.toList() );
    }

    private void requireMcpServerAnnotation( Object serverImplementation )
    {
        Optional.ofNullable( serverImplementation.getClass().getAnnotation( com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer.class ) )
                .orElseThrow( () -> new IllegalArgumentException( "Not an MCP server" ) );
    }

}
