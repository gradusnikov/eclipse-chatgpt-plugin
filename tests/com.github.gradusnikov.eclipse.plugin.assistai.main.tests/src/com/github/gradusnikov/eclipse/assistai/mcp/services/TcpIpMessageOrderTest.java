package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.github.gradusnikov.eclipse.assistai.mcp.results.TcpIpMessageSummary;
import com.github.gradusnikov.eclipse.assistai.mcp.services.TcpIpMonitorService.MessageOrder;

/**
 * Plain JUnit for how {@link TcpIpMonitorService#listMessages} filters and orders messages.
 */
public class TcpIpMessageOrderTest
{
    private static final TcpIpMessageSummary FIRST = message( 0, "m1", 8081, 300 );
    private static final TcpIpMessageSummary SECOND = message( 1, "m2", 8082, 100 );
    private static final TcpIpMessageSummary THIRD = message( 2, "m1", 8081, 200 );
    private static final List<TcpIpMessageSummary> ALL = List.of( FIRST, SECOND, THIRD );

    @Test
    public void timeOrder_isCaptureOrder()
    {
        assertEquals( List.of( FIRST, SECOND, THIRD ), sorted( MessageOrder.TIME, false ) );
        assertEquals( List.of( THIRD, SECOND, FIRST ), sorted( MessageOrder.TIME, true ) );
    }

    @Test
    public void responseTimeOrder_putsTheSlowestLastOrFirst()
    {
        assertEquals( List.of( SECOND, THIRD, FIRST ), sorted( MessageOrder.RESPONSE_TIME, false ) );
        assertEquals( List.of( FIRST, THIRD, SECOND ), sorted( MessageOrder.RESPONSE_TIME, true ) );
    }

    @Test
    public void matchesMonitor_byIdOrLocalPort()
    {
        assertTrue( TcpIpMonitorService.matchesMonitor( FIRST, "m1" ) );
        assertTrue( TcpIpMonitorService.matchesMonitor( FIRST, " 8081 " ) );
        assertFalse( TcpIpMonitorService.matchesMonitor( FIRST, "m2" ) );
        assertFalse( TcpIpMonitorService.matchesMonitor( FIRST, "8082" ) );
    }

    @Test
    public void matchesMonitor_byFullHandle()
    {
        assertTrue( TcpIpMonitorService.matchesMonitor( FIRST, "8081:example.test:80" ) );
        assertFalse( TcpIpMonitorService.matchesMonitor( FIRST, "8081:example.test:81" ) );
    }

    @Test
    public void matchesMonitor_withoutAFilterMatchesEverything()
    {
        assertTrue( TcpIpMonitorService.matchesMonitor( FIRST, null ) );
        assertTrue( TcpIpMonitorService.matchesMonitor( FIRST, "" ) );
    }

    private static List<TcpIpMessageSummary> sorted( MessageOrder order, boolean descending )
    {
        return ALL.stream().sorted( TcpIpMonitorService.comparator( order, descending ) ).toList();
    }

    private static TcpIpMessageSummary message( int index, String monitorId, int localPort, long responseTimeMs )
    {
        return new TcpIpMessageSummary( index, monitorId, "2026-12-02T00:00:00Z", responseTimeMs, "HTTP",
                "GET /", localPort, "example.test", 80, 10, 20 );
    }
}
