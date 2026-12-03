package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Plain JUnit for {@link TcpIpMonitorHandles}: naming monitors that WST gives no id.
 */
public class TcpIpMonitorHandlesTest
{
    @Test
    public void handle_isThePortWhenNoOtherMonitorSharesIt()
    {
        assertEquals( "8081", TcpIpMonitorHandles.handle( 8081, "127.0.0.1", 8080, 1 ) );
    }

    @Test
    public void handle_isTheFullTripleWhenThePortIsShared()
    {
        assertEquals( "18091:127.0.0.1:9090", TcpIpMonitorHandles.handle( 18091, "127.0.0.1", 9090, 2 ) );
    }

    @Test
    public void matches_byPortTripleOrId()
    {
        assertTrue( TcpIpMonitorHandles.matches( "8081", null, 8081, "127.0.0.1", 8080 ) );
        assertTrue( TcpIpMonitorHandles.matches( " 8081:127.0.0.1:8080 ", null, 8081, "127.0.0.1", 8080 ) );
        assertTrue( TcpIpMonitorHandles.matches( "8081:LOCALHOST:8080", null, 8081, "localhost", 8080 ) );
        assertTrue( TcpIpMonitorHandles.matches( "m1", "m1", 8081, "127.0.0.1", 8080 ) );
    }

    @Test
    public void matches_rejectsOtherMonitors()
    {
        assertFalse( TcpIpMonitorHandles.matches( "8082", null, 8081, "127.0.0.1", 8080 ) );
        assertFalse( TcpIpMonitorHandles.matches( "8081:127.0.0.1:9090", null, 8081, "127.0.0.1", 8080 ) );
    }

    @Test
    public void matches_nothingForABlankRef()
    {
        assertFalse( TcpIpMonitorHandles.matches( null, null, 8081, "127.0.0.1", 8080 ) );
        assertFalse( TcpIpMonitorHandles.matches( " ", null, 8081, "127.0.0.1", 8080 ) );
    }

    @Test
    public void matches_ipv6HostsWithColons()
    {
        assertTrue( TcpIpMonitorHandles.matches( "8081:::1:8080", null, 8081, "::1", 8080 ) );
    }
}
