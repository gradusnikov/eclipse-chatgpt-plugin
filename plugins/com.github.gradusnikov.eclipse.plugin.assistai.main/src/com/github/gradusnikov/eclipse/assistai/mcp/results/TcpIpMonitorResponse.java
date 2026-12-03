package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * What a create, update, delete, start or stop did to one TCP/IP monitor.
 *
 * @param outcome what happened
 * @param monitor the monitor as it is now; for {@link Outcome#DELETED}, as it was before
 *            the delete. Null when no monitor was identified
 */
public record TcpIpMonitorResponse(
    Outcome outcome,
    TcpIpMonitorInfo monitor,
    List<Diagnostic> diagnostics
)
{
    public enum Outcome
    {
        CREATED,
        UPDATED,
        DELETED,
        STARTED,
        STOPPED,

        /** Start was asked for and the monitor was already listening. */
        ALREADY_RUNNING,

        /** Stop was asked for and the monitor was not listening. */
        ALREADY_STOPPED,

        /** The operation did not do what was asked; {@code diagnostics} says why. */
        FAILED
    }

    public static TcpIpMonitorResponse of( Outcome outcome, TcpIpMonitorInfo monitor )
    {
        return new TcpIpMonitorResponse( outcome, monitor, List.of() );
    }

    /**
     * A failure. {@code monitor} keeps what is known - a monitor that was created but
     * would not start still exists, and the caller needs its id.
     */
    public static TcpIpMonitorResponse failed( TcpIpMonitorInfo monitor, Diagnostic diagnostic )
    {
        return new TcpIpMonitorResponse( Outcome.FAILED, monitor, List.of( diagnostic ) );
    }
}
