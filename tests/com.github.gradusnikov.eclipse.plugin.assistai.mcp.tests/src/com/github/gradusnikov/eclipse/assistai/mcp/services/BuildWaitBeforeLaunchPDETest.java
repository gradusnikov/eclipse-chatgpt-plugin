package com.github.gradusnikov.eclipse.assistai.mcp.services;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The wait before a test launch follows the IDE's "Wait for ongoing build to complete
 * before launching" preference the way "Run As" does: it waits for the build with no
 * limit of its own, honours the caller's limit, does not wait on {@code never}, and stops
 * when the operation is cancelled. A job in the manual-build family stands in for the build.
 */
public class BuildWaitBeforeLaunchPDETest
{
    private static final IEclipsePreferences DEBUG_UI = InstanceScope.INSTANCE.getNode( "org.eclipse.debug.ui" );

    private String savedPreference;

    private CountDownLatch finishBuild;

    private Job build;

    @BeforeEach
    public void rememberPreference()
    {
        savedPreference = DEBUG_UI.get( UnitTestService.PREF_WAIT_FOR_BUILD, null );
        DEBUG_UI.remove( UnitTestService.PREF_WAIT_FOR_BUILD );
    }

    @AfterEach
    public void restore() throws Exception
    {
        if ( finishBuild != null )
        {
            finishBuild.countDown();
            build.join();
        }
        if ( savedPreference == null )
        {
            DEBUG_UI.remove( UnitTestService.PREF_WAIT_FOR_BUILD );
        }
        else
        {
            DEBUG_UI.put( UnitTestService.PREF_WAIT_FOR_BUILD, savedPreference );
        }
    }

    @Test
    public void thePreferenceDecidesWhetherALaunchWaits()
    {
        assertTrue( UnitTestService.waitForBuildBeforeLaunch(), "the IDE's default is to wait" );
        DEBUG_UI.put( UnitTestService.PREF_WAIT_FOR_BUILD, "never" );
        assertFalse( UnitTestService.waitForBuildBeforeLaunch() );
        DEBUG_UI.put( UnitTestService.PREF_WAIT_FOR_BUILD, "prompt" );
        assertTrue( UnitTestService.waitForBuildBeforeLaunch(), "no one can answer the prompt, so it waits as by default" );
        DEBUG_UI.put( UnitTestService.PREF_WAIT_FOR_BUILD, "always" );
        assertTrue( UnitTestService.waitForBuildBeforeLaunch() );
    }

    @Test
    public void aLaunchWaitsForTheBuildToFinish() throws Exception
    {
        startBuild();
        new Thread( () -> {
            sleep( 500 );
            finishBuild.countDown();
        } ).start();
        long started = System.currentTimeMillis();

        assertTrue( UnitTestService.awaitBuildsBeforeLaunch( 0 ) );

        assertTrue( System.currentTimeMillis() - started >= 400, "it returned before the build finished" );
        assertTrue( build.getState() == Job.NONE, "the build is over" );
    }

    @Test
    public void theCallersLimitEndsTheWaitWithoutLaunching() throws Exception
    {
        startBuild();
        long started = System.currentTimeMillis();

        assertFalse( UnitTestService.awaitBuildsBeforeLaunch( 300 ), "the build is still running" );

        long waited = System.currentTimeMillis() - started;
        assertTrue( waited >= 250 && waited < 5000, "waited " + waited + " ms for a 300 ms limit" );
    }

    @Test
    public void neverMeansNoWait() throws Exception
    {
        DEBUG_UI.put( UnitTestService.PREF_WAIT_FOR_BUILD, "never" );
        startBuild();
        long started = System.currentTimeMillis();

        assertTrue( UnitTestService.awaitBuildsBeforeLaunch( 0 ) );

        assertTrue( System.currentTimeMillis() - started < 1000, "it waited although the preference says never" );
    }

    @Test
    public void cancellingTheOperationStopsTheWait() throws Exception
    {
        startBuild();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread waiter = new Thread( () -> {
            try
            {
                UnitTestService.awaitBuildsBeforeLaunch( 0 );
            }
            catch ( Throwable t )
            {
                thrown.set( t );
            }
        } );
        waiter.start();
        sleep( 300 );

        waiter.interrupt();
        waiter.join( 5000 );

        assertFalse( waiter.isAlive(), "the wait went on after the interrupt" );
        assertThrows( InterruptedException.class, () -> {
            throw thrown.get();
        } );
    }

    private void startBuild() throws InterruptedException
    {
        finishBuild = new CountDownLatch( 1 );
        CountDownLatch running = new CountDownLatch( 1 );
        build = new Job( "stand-in workspace build" )
        {
            @Override
            protected IStatus run( IProgressMonitor monitor )
            {
                running.countDown();
                try
                {
                    finishBuild.await();
                }
                catch ( InterruptedException e )
                {
                    Thread.currentThread().interrupt();
                }
                return Status.OK_STATUS;
            }

            @Override
            public boolean belongsTo( Object family )
            {
                return family == ResourcesPlugin.FAMILY_MANUAL_BUILD;
            }
        };
        build.setSystem( true );
        build.schedule();
        assertTrue( running.await( 10, TimeUnit.SECONDS ), "the stand-in build did not start" );
    }

    private static void sleep( long millis )
    {
        try
        {
            Thread.sleep( millis );
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
        }
    }
}
