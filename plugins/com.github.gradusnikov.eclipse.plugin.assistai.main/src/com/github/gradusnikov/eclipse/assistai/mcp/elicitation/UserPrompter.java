package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import java.util.Optional;

/**
 * Asks the person behind an MCP client a yes/no question.
 * <p>
 * An implementation is bound to one tool call - on the legacy protocol it wraps that
 * call's server exchange - and blocks until the person answers, the client gives up, or
 * the transport's deadline passes. Every outcome other than {@link Decision#ACCEPTED}
 * means the tool must not run.
 */
public interface UserPrompter
{
    /** How a confirmation request ended. */
    enum Decision
    {
        /** The person explicitly approved. */
        ACCEPTED,
        /** The person explicitly refused, or accepted without ticking the confirmation. */
        DECLINED,
        /** The person dismissed the prompt, or the client failed to show it. */
        CANCELLED,
        /** No answer arrived before the deadline. */
        TIMED_OUT,
        /** The client cannot show a form elicitation at all. */
        UNSUPPORTED,
        /**
         * Nothing has been answered yet and the question has to travel back to the client
         * in the call's result - the return-and-retry pattern of the 2026-07-28 protocol,
         * where a server cannot block on the client.
         */
        INPUT_REQUIRED,
        /**
         * A retry carried confirmation state that does not belong to this call - unknown,
         * forgotten, issued for other arguments or another tool, or missing altogether
         * while answers were sent.
         */
        INVALID
    }

    /**
     * Whether this client can be asked at all, without asking anything.
     *
     * @return {@code true} if {@link #confirm(String)} may return something other than
     *         {@link Decision#UNSUPPORTED}
     */
    boolean canPrompt();

    /**
     * The answer this call already carries, when it is the retry of an earlier question
     * (2026-07-28 return-and-retry). A continuation is decided before any policy that
     * would let a fresh call through unasked: an answer the user gave - or the lack of
     * a valid one - is final for the call it was given for, whatever the client now
     * declares or the policy now says.
     *
     * @return the decision carried by this retry, or empty for a fresh call
     */
    default Optional<Decision> continuation()
    {
        return Optional.empty();
    }

    /**
     * Asks the person to confirm.
     *
     * @param message the rendered question
     * @return the outcome; never {@code null}
     */
    Decision confirm( String message );

    /** A prompter for a client that has no way to ask. */
    UserPrompter UNSUPPORTED = new UserPrompter()
    {
        @Override
        public boolean canPrompt()
        {
            return false;
        }

        @Override
        public Decision confirm( String message )
        {
            return Decision.UNSUPPORTED;
        }
    };
}
