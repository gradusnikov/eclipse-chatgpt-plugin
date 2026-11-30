package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A clock tests move by hand, so deadlines and retention are exercised without waiting.
 */
public final class TestClock extends Clock
{
    private final AtomicReference<Instant> now = new AtomicReference<>( Instant.parse( "2026-11-27T12:00:00Z" ) );

    /**
     * @param amount how far to move the clock forward
     */
    public void advance( Duration amount )
    {
        now.updateAndGet( instant -> instant.plus( amount ) );
    }

    @Override
    public ZoneId getZone()
    {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone( ZoneId zone )
    {
        return this;
    }

    @Override
    public Instant instant()
    {
        return now.get();
    }
}
