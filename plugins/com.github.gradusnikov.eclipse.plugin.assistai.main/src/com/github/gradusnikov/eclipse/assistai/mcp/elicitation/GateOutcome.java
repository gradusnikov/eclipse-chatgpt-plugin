package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.UserPrompter.Decision;

import io.modelcontextprotocol.spec.McpSchema;

/**
 * What the {@link ConfirmationGate} decided about one tool call. Callers dispatch the
 * tool body on {@link Proceed} and on nothing else.
 */
public sealed interface GateOutcome
{
    /** The tool may run. */
    record Proceed() implements GateOutcome
    {
    }

    /**
     * The tool must not run.
     *
     * @param reason  why - the prompter's decision, or {@link Decision#UNSUPPORTED} when the
     *                policy refuses clients that cannot ask
     * @param message the text to report back as the tool's (error) result
     */
    record Denied( Decision reason, String message ) implements GateOutcome
    {
        /**
         * @return the legacy-protocol tool result reporting the refusal
         */
        public McpSchema.CallToolResult toCallToolResult()
        {
            return McpSchema.CallToolResult.builder().addTextContent( message ).isError( true ).build();
        }
    }

    /**
     * Nothing has been answered yet; the protocol has to send the question back to the
     * client and run the gate again when the call is retried with the answer.
     *
     * @param message the rendered question
     */
    record InputRequired( String message ) implements GateOutcome
    {
    }

    /** The shared instance of {@link Proceed}. */
    GateOutcome PROCEED = new Proceed();
}
