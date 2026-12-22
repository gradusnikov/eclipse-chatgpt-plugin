package com.github.gradusnikov.eclipse.assistai.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.ILog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout( 30 )
public class McpServerRestarterPDETest
{
    private final AtomicInteger restarts = new AtomicInteger();

    @Test
    public void changesInQuickSuccessionAreOneRestart() throws Exception
    {
        var restarter = new McpServerRestarter( "test", restarts::incrementAndGet, 300, ILog.of( getClass() ) );

        restarter.restart();
        restarter.restart();
        restarter.restart();
        assertEquals( 0, restarts.get(), "it waits for further changes" );

        Thread.sleep( 1500 );
        assertEquals( 1, restarts.get() );
    }

    @Test
    public void aChangeDuringARestartIsNotLost() throws Exception
    {
        var running = new CountDownLatch( 1 );
        var finish = new CountDownLatch( 1 );
        var second = new CountDownLatch( 2 );
        var restarter = new McpServerRestarter( "test", () -> {
            running.countDown();
            second.countDown();
            try
            {
                finish.await();
            }
            catch ( InterruptedException e )
            {
                Thread.currentThread().interrupt();
            }
        }, 10, ILog.of( getClass() ) );

        restarter.restart();
        running.await();
        restarter.restart();
        finish.countDown();

        assertTrue( second.await( 10, TimeUnit.SECONDS ), "the change made meanwhile needs a restart of its own" );
    }

    @Test
    public void theFirstStartDoesNotWaitForFurtherChanges() throws Exception
    {
        var started = new CountDownLatch( 1 );
        var restarter = new McpServerRestarter( "test", started::countDown, 60_000, ILog.of( getClass() ) );

        restarter.restartNow();

        assertTrue( started.await( 10, TimeUnit.SECONDS ) );
    }

    @Test
    public void nothingIsRestartedAfterTheEnd() throws Exception
    {
        var restarter = new McpServerRestarter( "test", restarts::incrementAndGet, 200, ILog.of( getClass() ) );

        restarter.restart();
        restarter.dispose();
        restarter.restart();
        restarter.restartNow();

        Thread.sleep( 1000 );
        assertEquals( 0, restarts.get() );
    }
}
