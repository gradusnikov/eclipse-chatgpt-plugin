package com.github.gradusnikov.eclipse.assistai.mcp.modern;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationForm;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.ConfirmationLedger;
import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.UserPrompter;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.InputResponses;
import io.modelcontextprotocol.modern.server.McpRequestContext;

/**
 * Asks through the 2026-07-28 return-and-retry pattern.
 * <p>
 * A fresh call - one carrying neither {@code requestState} nor {@code inputResponses} -
 * is answered {@link Decision#INPUT_REQUIRED}: the caller returns an input-required
 * result and the client retries with the user's answer.
 * <p>
 * Any other call is a <em>continuation</em> and is decided by what it carries, before
 * any policy for fresh calls applies (see {@link UserPrompter#continuation()}):
 * <ul>
 * <li>state the SDK opened (so: sealed by this server, for this method and tool, not
 * expired) and that {@link ConfirmationLedger#claim claims} an outstanding question for
 * this very call - the answer it carries decides, and a missing or malformed answer is a
 * cancellation;</li>
 * <li>state for a question whose deadline passed - timed out;</li>
 * <li>state that is unknown, already used up, or issued for another call, and answers
 * without state at all - invalid.</li>
 * </ul>
 * Only an accepted answer lets the tool run; nothing here is ever asked again under a
 * continuation, so a refusal cannot be turned into a run by changing capabilities,
 * arguments or the policy between the question and the retry.
 * <p>
 * A retry repeating a confirmation another retry already claimed is a
 * {@link #duplicateResult() duplicate}: the caller returns the first claimant's result.
 */
final class InputRequiredUserPrompter implements UserPrompter
{
    private enum Kind
    {
        FRESH, ANSWERED, DUPLICATE, EXPIRED, INVALID
    }

    private final McpRequestContext                 ctx;
    private final Kind                              kind;
    private final ConfirmationLedger.Ticket         ticket;
    private final CompletableFuture<Object>         duplicateResult;
    private final Decision                          answer;

    InputRequiredUserPrompter( McpRequestContext ctx, McpSchema.CallToolRequest request, ConfirmationLedger.Binding binding,
            ConfirmationLedger ledger, McpJsonMapper mapper )
    {
        this.ctx = ctx;
        ConfirmationLedger.Ticket claimed = null;
        CompletableFuture<Object> duplicate = null;
        Decision decision = null;
        Kind classified;

        // McpServer replaces a valid sealed requestState with its opened content and
        // rejects an invalid one before the tool runs, so a state that arrives here is
        // one this server issued.
        String state = request.requestState();
        if ( state == null && request.inputResponses() == null )
        {
            classified = Kind.FRESH;
        }
        else if ( state == null )
        {
            classified = Kind.INVALID; // answers that no question of ours asked for
        }
        else
        {
            ConfirmationLedger.Claim claim = ledger.claim( state, binding );
            if ( claim instanceof ConfirmationLedger.Claim.Claimed c )
            {
                classified = Kind.ANSWERED;
                claimed = c.ticket();
                decision = read( request, mapper );
            }
            else if ( claim instanceof ConfirmationLedger.Claim.Duplicate d )
            {
                classified = Kind.DUPLICATE;
                duplicate = d.result();
            }
            else if ( claim instanceof ConfirmationLedger.Claim.Expired )
            {
                classified = Kind.EXPIRED;
            }
            else
            {
                classified = Kind.INVALID;
            }
        }
        this.kind = classified;
        this.ticket = claimed;
        this.duplicateResult = duplicate;
        this.answer = decision;
    }

    private static Decision read( McpSchema.CallToolRequest request, McpJsonMapper mapper )
    {
        McpSchema.ElicitResult result;
        try
        {
            result = InputResponses.get( request.inputResponses(), ModernMcpServerFactory.CONFIRM_KEY, McpSchema.ElicitResult.class, mapper );
        }
        catch ( McpException e )
        {
            return Decision.CANCELLED;
        }
        if ( result == null || result.action() == null )
        {
            return Decision.CANCELLED;
        }
        return ConfirmationForm.decide( result.action().name(), result.content() );
    }

    /**
     * @return the claim this retry holds, to be completed with the call's result, or
     *         {@code null} if it holds none
     */
    ConfirmationLedger.Ticket ticket()
    {
        return ticket;
    }

    /**
     * @return the result of the first retry of the same question, when this one repeats
     *         it; otherwise {@code null}
     */
    CompletableFuture<Object> duplicateResult()
    {
        return duplicateResult;
    }

    @Override
    public Optional<Decision> continuation()
    {
        return switch ( kind )
        {
            case FRESH -> Optional.empty();
            case ANSWERED -> Optional.of( answer );
            case EXPIRED -> Optional.of( Decision.TIMED_OUT );
            default -> Optional.of( Decision.INVALID );
        };
    }

    @Override
    public boolean canPrompt()
    {
        return ctx.clientCapabilities().supportsElicitationForm();
    }

    @Override
    public Decision confirm( String message )
    {
        // Reached only for a fresh call: continuations are decided by continuation().
        return Decision.INPUT_REQUIRED;
    }
}
