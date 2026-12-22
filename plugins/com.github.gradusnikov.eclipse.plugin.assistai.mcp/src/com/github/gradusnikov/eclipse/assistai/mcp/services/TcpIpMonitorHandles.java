package com.github.gradusnikov.eclipse.assistai.mcp.services;

/**
 * The handle a caller names a TCP/IP monitor by.
 * <p>
 * WST never assigns monitor ids, so a monitor made in the Eclipse UI has none, and
 * nothing stops two monitors from sharing a local port. The handle is the local port when
 * that is unique, and {@code localPort:remoteHost:remotePort} when it is not.
 * <p>
 * Names no WST type, so it can be tested without the TCP/IP Monitor plug-ins.
 */
final class TcpIpMonitorHandles
{
    private TcpIpMonitorHandles()
    {
    }

    /**
     * @param monitorsOnPort how many monitors, this one included, listen on {@code localPort}
     */
    static String handle( int localPort, String remoteHost, int remotePort, long monitorsOnPort )
    {
        return monitorsOnPort > 1 ? full( localPort, remoteHost, remotePort ) : String.valueOf( localPort );
    }

    /**
     * Whether {@code ref} names this monitor: as its id, its local port, or its
     * {@code localPort:remoteHost:remotePort}. The host compares case-insensitively.
     * A null or blank ref names nothing.
     */
    static boolean matches( String ref, String id, int localPort, String remoteHost, int remotePort )
    {
        if ( ref == null || ref.isBlank() )
        {
            return false;
        }
        String trimmed = ref.trim();
        return trimmed.equals( id )
                || trimmed.equals( String.valueOf( localPort ) )
                || trimmed.equalsIgnoreCase( full( localPort, remoteHost, remotePort ) );
    }

    private static String full( int localPort, String remoteHost, int remotePort )
    {
        return localPort + ":" + remoteHost + ":" + remotePort;
    }
}
