package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.UserPrompter.Decision;
import com.github.gradusnikov.eclipse.assistai.testsupport.DialogExpectation;
import com.github.gradusnikov.eclipse.assistai.testsupport.TestDialogInterceptor;

import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;

/**
 * The in-Eclipse chat's confirmation dialog: what each button means, and that the
 * handler can neither deadlock on a busy UI thread nor leave a stale question open.
 * Tests run off the UI thread ({@code useUIThread=false}), as the MCP client does.
 */
@Timeout( 30 )
public class DialogElicitationHandlerPDETest
{
    private static McpSchema.ElicitFormRequest confirmation( String message )
    {
        return McpSchema.ElicitFormRequest.builder( message, ConfirmationForm.requestedSchema() ).build();
    }

    private static Display display()
    {
        return PlatformUI.getWorkbench().getDisplay();
    }

    @Test
    public void allowAcceptsWithTheConfirmationTicked()
    {
        TestDialogInterceptor.expect( DialogExpectation.withTitleContaining( DialogElicitationHandler.TITLE )
                .messageContains( "Destroy x?" ).clickButtonContains( DialogElicitationHandler.ALLOW ) );

        ElicitResult result = new DialogElicitationHandler( () -> Duration.ofSeconds( 20 ) ).apply( confirmation( "Destroy x?" ) );

        assertEquals( ElicitResult.Action.ACCEPT, result.action() );
        assertEquals( Map.of( ConfirmationForm.FIELD, Boolean.TRUE ), result.content() );
        assertEquals( Decision.ACCEPTED, ConfirmationForm.decide( "accept", result.content() ) );
    }

    @Test
    public void denyDeclines()
    {
        TestDialogInterceptor.expect( DialogExpectation.withTitleContaining( DialogElicitationHandler.TITLE )
                .clickButtonContains( DialogElicitationHandler.DENY ) );

        ElicitResult result = new DialogElicitationHandler( () -> Duration.ofSeconds( 20 ) ).apply( confirmation( "Destroy y?" ) );

        assertEquals( ElicitResult.Action.DECLINE, result.action() );
        assertNull( result.content() );
    }

    @Test
    public void closingTheDialogCancels()
    {
        TestDialogInterceptor.expect( DialogExpectation.withTitleContaining( DialogElicitationHandler.TITLE ) );

        ElicitResult result = new DialogElicitationHandler( () -> Duration.ofSeconds( 20 ) ).apply( confirmation( "Destroy z?" ) );

        assertEquals( ElicitResult.Action.CANCEL, result.action() );
    }

    @Test
    public void aFormItCannotRenderIsCancelledWithoutAsking()
    {
        AtomicInteger shown = new AtomicInteger();
        var handler = new DialogElicitationHandler( DialogElicitationHandlerPDETest::display, () -> Duration.ofSeconds( 5 ), ( message, onOpen ) -> {
            shown.incrementAndGet();
            return Decision.ACCEPTED;
        } );

        var otherForm = McpSchema.ElicitFormRequest.builder( "Name?",
                Map.of( "type", "object", "properties", Map.of( "name", Map.of( "type", "string" ) ) ) ).build();

        assertEquals( ElicitResult.Action.CANCEL, handler.apply( otherForm ).action() );
        assertEquals( 0, shown.get() );
    }

    @Test
    public void noDisplayCancels()
    {
        var handler = new DialogElicitationHandler( () -> null, () -> Duration.ofSeconds( 5 ), ( message, onOpen ) -> Decision.ACCEPTED );
        assertEquals( ElicitResult.Action.CANCEL, handler.apply( confirmation( "x" ) ).action() );
    }

    /**
     * The deadlock the review warned about: the UI thread is busy (here: blocked) when
     * the question arrives. The handler must give up at its deadline instead of waiting
     * forever, and the question must not pop up once the UI thread frees up.
     */
    @Test
    public void aBlockedUiThreadTimesOutInsteadOfDeadlockingAndNeverShowsAStaleQuestion() throws Exception
    {
        CountDownLatch uiBlocked = new CountDownLatch( 1 );
        CountDownLatch unblockUi = new CountDownLatch( 1 );
        display().asyncExec( () -> {
            uiBlocked.countDown();
            try
            {
                unblockUi.await( 20, TimeUnit.SECONDS );
            }
            catch ( InterruptedException e )
            {
                Thread.currentThread().interrupt();
            }
        } );
        assertTrue( uiBlocked.await( 10, TimeUnit.SECONDS ) );

        AtomicInteger shown = new AtomicInteger();
        var handler = new DialogElicitationHandler( DialogElicitationHandlerPDETest::display, () -> Duration.ofSeconds( 1 ), ( message, onOpen ) -> {
            shown.incrementAndGet();
            return Decision.ACCEPTED;
        } );

        long started = System.nanoTime();
        ElicitResult result = handler.apply( confirmation( "x" ) );
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis( System.nanoTime() - started );

        assertEquals( ElicitResult.Action.CANCEL, result.action() );
        assertTrue( elapsedMillis < 10_000, "took " + elapsedMillis + " ms" );

        unblockUi.countDown();
        // Let the queued dialog runnable run: it must see that nobody is waiting any more.
        CompletableFuture<Void> drained = new CompletableFuture<>();
        display().asyncExec( () -> drained.complete( null ) );
        drained.get( 10, TimeUnit.SECONDS );
        assertEquals( 0, shown.get(), "a question nobody waits for must not be shown" );
    }

    @Test
    public void onTheUiThreadTheDialogOpensInPlace() throws Exception
    {
        var handler = new DialogElicitationHandler( DialogElicitationHandlerPDETest::display, () -> Duration.ofSeconds( 5 ),
                ( message, onOpen ) -> Decision.DECLINED );
        CompletableFuture<ElicitResult> result = new CompletableFuture<>();
        display().syncExec( () -> result.complete( handler.apply( confirmation( "x" ) ) ) );
        assertEquals( ElicitResult.Action.DECLINE, result.get( 5, TimeUnit.SECONDS ).action() );
    }

    /**
     * Stands in for a modal dialog where no real shell is needed: runs a nested event loop
     * on the UI thread until it is closed, as a JFace dialog's {@code open()} does.
     */
    static final class FakeDialog
    {
        final CountDownLatch opened = new CountDownLatch( 1 );
        volatile boolean closed;

        Decision ask( String message, java.util.function.Consumer<Runnable> onOpen )
        {
            onOpen.accept( () -> closed = true );
            opened.countDown();
            Display current = Display.getCurrent();
            while ( !closed )
            {
                if ( !current.readAndDispatch() )
                {
                    current.sleep();
                }
            }
            return Decision.CANCELLED;
        }
    }

    /** A timer whose expiries the test fires, in place of wall-clock time. */
    static final class ManualTimer implements java.util.function.Function<Duration, CompletableFuture<?>>
    {
        final java.util.List<CompletableFuture<Object>> expiries  = new java.util.concurrent.CopyOnWriteArrayList<>();
        final java.util.List<Duration>                  requested = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public CompletableFuture<?> apply( Duration wait )
        {
            requested.add( wait );
            var expiry = new CompletableFuture<Object>();
            expiries.add( expiry );
            return expiry;
        }
    }

    private static final String MARKER = "[confirmation-isolation-test]";

    /** Finds an open confirmation shell whose message contains the key. Runs on the UI thread. */
    private static Shell findShell( String key )
    {
        for ( Shell shell : display().getShells() )
        {
            if ( !shell.isDisposed() && DialogElicitationHandler.TITLE.equals( shell.getText() ) && containsText( shell, key ) )
            {
                return shell;
            }
        }
        return null;
    }

    private static boolean containsText( Composite composite, String key )
    {
        for ( var child : composite.getChildren() )
        {
            if ( child instanceof Label label && label.getText().contains( key ) )
            {
                return true;
            }
            if ( child instanceof Composite nested && containsText( nested, key ) )
            {
                return true;
            }
        }
        return false;
    }

    private static Shell awaitShell( String key ) throws Exception
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos( 20 );
        while ( System.nanoTime() < deadline )
        {
            CompletableFuture<Shell> found = new CompletableFuture<>();
            display().syncExec( () -> found.complete( findShell( key ) ) );
            if ( found.get() != null )
            {
                return found.get();
            }
            Thread.sleep( 20 );
        }
        throw new AssertionError( "no confirmation dialog showing " + key );
    }

    private static boolean onUi( java.util.function.BooleanSupplier check )
    {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        display().syncExec( () -> result.complete( check.getAsBoolean() ) );
        return result.join();
    }

    private static void click( Shell shell, String label )
    {
        display().syncExec( () -> {
            for ( Button button : buttons( shell ) )
            {
                if ( button.getText().replace( "&", "" ).equals( label ) )
                {
                    button.notifyListeners( SWT.Selection, new Event() );
                    return;
                }
            }
            throw new AssertionError( "no button " + label );
        } );
    }

    private static java.util.List<Button> buttons( Composite composite )
    {
        java.util.List<Button> found = new java.util.ArrayList<>();
        for ( var child : composite.getChildren() )
        {
            if ( child instanceof Button button )
            {
                found.add( button );
            }
            else if ( child instanceof Composite nested )
            {
                found.addAll( buttons( nested ) );
            }
        }
        return found;
    }

    /**
     * Fires every expiry - including those of timers created after cleanup began - and
     * waits until no dialog showing the key is left, so a failed test cannot leave a
     * dialog waiting forever.
     */
    private static void expireAllAndAwaitClosed( ManualTimer timer, String key ) throws Exception
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos( 20 );
        do
        {
            timer.expiries.forEach( expiry -> expiry.complete( null ) );
            if ( onUi( () -> findShell( key ) == null ) && timer.expiries.stream().allMatch( CompletableFuture::isDone ) )
            {
                return;
            }
            Thread.sleep( 20 );
        }
        while ( System.nanoTime() < deadline );
        throw new AssertionError( "a confirmation dialog showing " + key + " is still open" );
    }

    /**
     * Opens two real confirmation dialogs, both before anything expires, then expires
     * the first by hand and checks the second is untouched and can still be answered.
     */
    /** Checks, on the test thread, the parents the two dialogs' shells were given. */
    @FunctionalInterface
    private interface ParentCheck
    {
        void check( Shell firstShell, Composite firstParent, Composite secondParent );
    }

    private static void assertTwoDialogsAreIndependent( DialogElicitationHandler.ConfirmationDialog dialog, String key,
            ParentCheck checkParents ) throws Exception
    {
        TestDialogInterceptor.ignoreAlways( DialogExpectation.any().messageContains( key ) );
        var timer = new ManualTimer();
        var handler = new DialogElicitationHandler( DialogElicitationHandlerPDETest::display, () -> Duration.ofMinutes( 5 ), dialog, timer );
        try
        {
            var first = CompletableFuture.supplyAsync( () -> handler.apply( confirmation( key + " first" ) ) );
            Shell firstShell = awaitShell( key + " first" );
            var second = CompletableFuture.supplyAsync( () -> handler.apply( confirmation( key + " second" ) ) );
            Shell secondShell = awaitShell( key + " second" );
            assertEquals( 2, timer.expiries.size() );
            // Read on the UI thread, asserted here: an assertion thrown inside syncExec
            // would not reliably fail the test.
            Composite[] parents = new Composite[2];
            display().syncExec( () -> {
                parents[0] = firstShell.getParent();
                parents[1] = secondShell.getParent();
            } );
            checkParents.check( firstShell, parents[0], parents[1] );

            timer.expiries.get( 0 ).complete( null );

            assertEquals( ElicitResult.Action.CANCEL, first.get( 10, TimeUnit.SECONDS ).action() );
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos( 10 );
            while ( !onUi( firstShell::isDisposed ) && System.nanoTime() < deadline )
            {
                Thread.sleep( 20 );
            }
            assertTrue( onUi( firstShell::isDisposed ), "the expired dialog is closed" );
            assertFalse( onUi( secondShell::isDisposed ), "the other dialog survives the first one's expiry" );
            assertFalse( second.isDone() );

            click( secondShell, DialogElicitationHandler.ALLOW );
            assertEquals( ElicitResult.Action.ACCEPT, second.get( 10, TimeUnit.SECONDS ).action() );
        }
        finally
        {
            expireAllAndAwaitClosed( timer, key );
        }
    }

    /**
     * Two real confirmation dialogs open at once; the first expires. Its closing must not
     * take the second with it - which it did when the second was parented to the active
     * shell, i.e. to the first dialog, since closing a shell disposes its children. Expiry
     * is fired by the test after both are open, not by a race against the clock.
     */
    @Test
    public void aTimedOutQuestionClosesOnlyItsOwnRealDialog() throws Exception
    {
        assertTwoDialogsAreIndependent( DialogElicitationHandler::openDialog, MARKER, ( firstShell, firstParent, secondParent ) -> {
            assertFalse( secondParent == firstShell, "a confirmation must not be parented to another" );
        } );
    }

    /**
     * Without a usable workbench window the dialogs are top-level - truly: JFace would
     * otherwise substitute its default modal parent for {@code null}, the active shell,
     * which here is the other confirmation.
     */
    @Test
    public void withoutAWorkbenchWindowConfirmationsAreTopLevelAndIndependent() throws Exception
    {
        assertTwoDialogsAreIndependent( DialogElicitationHandler.dialogWithParent( () -> null ), "[confirmation-no-window-test]",
                ( firstShell, firstParent, secondParent ) -> {
                    assertEquals( null, firstParent, "top-level" );
                    assertEquals( null, secondParent, "top-level, not a child of the other confirmation" );
                } );
    }

    /**
     * A deadline that is present but malformed is refused without a dialog - it does not
     * fall back to the preference as if absent - and extreme values cannot overflow into
     * a long wait.
     */
    @Test
    public void malformedDeadlinesAreRefusedAndExtremeOnesDoNotOverflow()
    {
        var timer = new ManualTimer();
        AtomicInteger shown = new AtomicInteger();
        var handler = new DialogElicitationHandler( DialogElicitationHandlerPDETest::display, () -> Duration.ofHours( 1 ), ( message, onOpen ) -> {
            shown.incrementAndGet();
            return Decision.ACCEPTED;
        }, timer );

        java.util.List<Object> malformed = new java.util.ArrayList<>( java.util.List.of( "1764000000000", 1.5d, 1e30d, Double.NaN,
                new java.math.BigDecimal( "1.5" ), java.math.BigInteger.TWO.pow( 70 ), Map.of(), true ) );
        malformed.add( null );
        for ( Object value : malformed )
        {
            Map<String, Object> meta = new java.util.HashMap<>();
            meta.put( ConfirmationForm.DEADLINE_META, value );
            assertTrue( ConfirmationForm.deadline( meta ) instanceof ConfirmationForm.Deadline.Invalid, String.valueOf( value ) );
            var request = new McpSchema.ElicitFormRequest( "x", ConfirmationForm.requestedSchema(), meta );
            assertEquals( ElicitResult.Action.CANCEL, handler.apply( request ).action(), String.valueOf( value ) );
        }
        assertEquals( 0, shown.get(), "no dialog for a malformed deadline" );
        assertTrue( timer.requested.isEmpty(), "and no fallback timeout either" );

        // Integral values of other number types are fine.
        assertEquals( new ConfirmationForm.Deadline.At( 2_000L ),
                ConfirmationForm.deadline( Map.of( ConfirmationForm.DEADLINE_META, new java.math.BigDecimal( "2E+3" ) ) ) );
        assertEquals( new ConfirmationForm.Deadline.At( 7L ), ConfirmationForm.deadline( Map.of( ConfirmationForm.DEADLINE_META, 7 ) ) );
        assertTrue( ConfirmationForm.deadline( Map.of() ) instanceof ConfirmationForm.Deadline.Absent );
        assertTrue( ConfirmationForm.deadline( null ) instanceof ConfirmationForm.Deadline.Absent );

        // Comparing before subtracting: the far past is "passed", not a huge wait.
        assertEquals( Duration.ZERO, new ConfirmationForm.Deadline.At( Long.MIN_VALUE ).remaining( System.currentTimeMillis() ) );
        assertTrue( new ConfirmationForm.Deadline.At( Long.MAX_VALUE ).remaining( System.currentTimeMillis() ).compareTo( Duration.ZERO ) > 0 );
        var farPast = new McpSchema.ElicitFormRequest( "x", ConfirmationForm.requestedSchema(), Map.of( ConfirmationForm.DEADLINE_META, Long.MIN_VALUE ) );
        assertEquals( ElicitResult.Action.CANCEL, handler.apply( farPast ).action() );
        assertEquals( 0, shown.get() );
    }

    /** Asked on the UI thread, the dialog opens in place - and still closes at expiry. */
    @Test
    public void onTheUiThreadTheDeadlineStillApplies() throws Exception
    {
        var dialog = new FakeDialog();
        var timer = new ManualTimer();
        var handler = new DialogElicitationHandler( DialogElicitationHandlerPDETest::display, () -> Duration.ofMinutes( 5 ), dialog::ask, timer );
        var expirer = CompletableFuture.runAsync( () -> {
            try
            {
                if ( !dialog.opened.await( 10, TimeUnit.SECONDS ) )
                {
                    throw new IllegalStateException( "the dialog never opened" );
                }
            }
            catch ( InterruptedException e )
            {
                Thread.currentThread().interrupt();
            }
            timer.expiries.get( 0 ).complete( null );
        } );
        CompletableFuture<ElicitResult> result = new CompletableFuture<>();
        display().syncExec( () -> result.complete( handler.apply( confirmation( "x" ) ) ) );

        expirer.get( 10, TimeUnit.SECONDS );
        assertEquals( ElicitResult.Action.CANCEL, result.get( 10, TimeUnit.SECONDS ).action() );
        assertTrue( dialog.closed, "the dialog was closed at expiry" );
    }

    /**
     * The dialog gets what is left of the deadline the server sent, not a fresh timeout
     * of its own - and nothing at all once the deadline has passed.
     */
    @Test
    public void theDialogConsumesOnlyWhatIsLeftOfTheServersDeadline() throws Exception
    {
        var timer = new ManualTimer();
        AtomicInteger shown = new AtomicInteger();
        var handler = new DialogElicitationHandler( DialogElicitationHandlerPDETest::display, () -> Duration.ofHours( 1 ), ( message, onOpen ) -> {
            shown.incrementAndGet();
            return Decision.DECLINED;
        }, timer );

        long until = System.currentTimeMillis() + 5_000;
        var withDeadline = new McpSchema.ElicitFormRequest( "x", ConfirmationForm.requestedSchema(), Map.of( ConfirmationForm.DEADLINE_META, until ) );
        assertEquals( ElicitResult.Action.DECLINE, handler.apply( withDeadline ).action() );
        Duration granted = timer.requested.get( 0 );
        assertTrue( granted.compareTo( Duration.ofSeconds( 5 ) ) <= 0 && granted.compareTo( Duration.ZERO ) > 0, granted.toString() );

        var expired = new McpSchema.ElicitFormRequest( "x", ConfirmationForm.requestedSchema(),
                Map.of( ConfirmationForm.DEADLINE_META, System.currentTimeMillis() - 1 ) );
        assertEquals( ElicitResult.Action.CANCEL, handler.apply( expired ).action() );
        assertEquals( 1, shown.get(), "a question whose deadline passed is never shown" );

        // Without a deadline - not one of ours - the fallback timeout applies.
        handler.apply( confirmation( "y" ) );
        assertEquals( Duration.ofHours( 1 ), timer.requested.get( 1 ) );
    }
}
