package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.github.gradusnikov.eclipse.assistai.mcp.annotations.McpServer;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.Tool;
import com.github.gradusnikov.eclipse.assistai.mcp.annotations.ToolParam;

/**
 * A server whose tools only count how often their bodies were entered, so a test can
 * tell "refused before dispatch" from "ran and failed". The latched tools stay inside
 * their bodies until a test opens their gate, which makes overlap and task handoff
 * deterministic; tests open every gate in their tear-down.
 */
@McpServer( name = "confirm-test" )
public class ConfirmTestTools
{
    public final AtomicInteger destroyed     = new AtomicInteger();
    public final AtomicInteger slowDestroyed = new AtomicInteger();
    public final AtomicInteger harmless      = new AtomicInteger();
    public final AtomicInteger blocked       = new AtomicInteger();

    /** Holds {@code slowDestroy} inside its body until counted down. Open by default. */
    public volatile CountDownLatch slowGate  = new CountDownLatch( 0 );

    /** Holds {@code blockingDestroy} inside its body until counted down. */
    public final CountDownLatch blockingGate = new CountDownLatch( 1 );

    /** Counted down each time {@code blockingDestroy} enters its body. */
    public final CountDownLatch blockingEntered = new CountDownLatch( 1 );

    @Tool( name = "destroy", description = "Destroys a target.", confirm = "Destroy {target}?" )
    public String destroy( @ToolParam( name = "target", description = "What to destroy" ) String target )
    {
        destroyed.incrementAndGet();
        return "destroyed " + target;
    }

    @Tool( name = "slowDestroy", description = "Destroys a target, slowly.", confirm = "Slowly destroy {target}?", longExecution = true,
           inlineWait = 1, inlineWaitParam = "" )
    public String slowDestroy( @ToolParam( name = "target", description = "What to destroy" ) String target ) throws InterruptedException
    {
        slowDestroyed.incrementAndGet();
        awaitRelease( slowGate );
        return "slowly destroyed " + target;
    }

    @Tool( name = "blockingDestroy", description = "Destroys a target once released.", confirm = "Destroy {target} when released?" )
    public String blockingDestroy( @ToolParam( name = "target", description = "What to destroy" ) String target ) throws InterruptedException
    {
        blocked.incrementAndGet();
        blockingEntered.countDown();
        awaitRelease( blockingGate );
        return "destroyed " + target + " on release";
    }

    /**
     * Waits for a test to open a gate. A gate nobody opens is a broken test, so it fails
     * loudly instead of quietly letting the tool finish as if released.
     */
    private static void awaitRelease( CountDownLatch gate ) throws InterruptedException
    {
        if ( !gate.await( 60, TimeUnit.SECONDS ) )
        {
            throw new IllegalStateException( "The test never released this tool" );
        }
    }

    @Tool( name = "harmless", description = "Does nothing worth asking about." )
    public String harmless()
    {
        harmless.incrementAndGet();
        return "fine";
    }
}
