package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.UserPrompter.Decision;

import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;

/**
 * Answers the built-in servers' confirmation elicitations for the in-Eclipse chat by
 * showing a dialog.
 * <p>
 * <b>One deadline per question.</b> The server fixes the deadline when it asks and sends
 * it in the request's {@code _meta} ({@link ConfirmationForm#DEADLINE_META}); the dialog
 * gets only the time that remains of it, however late the question reaches this
 * handler and whatever the timeout preference says by then. Only a request without a
 * deadline - not one of ours - falls back to the current timeout preference; one whose
 * deadline is present but malformed is refused without a dialog. At the
 * deadline this question's own dialog is closed, never another question's, and a
 * dialog that has not opened yet never opens.
 * <ul>
 * <li>From any other thread, the dialog is scheduled with {@code asyncExec} and the
 * caller waits for it until the deadline. It never blocks the UI thread on the UI
 * thread: if the UI thread is itself stuck - say, waiting for the very tool call being
 * confirmed - the wait ends at the deadline and the call is refused instead of
 * deadlocking.</li>
 * <li>On the UI thread, the dialog opens in place and is closed at the deadline.</li>
 * </ul>
 * Every confirmation dialog is parented to a workbench window, never to whatever shell
 * is active - which may be another confirmation dialog, whose closing would dispose this
 * one with it.
 * <p>
 * Only the {@link ConfirmationForm} is understood. Any other form is answered with
 * {@code cancel}, since this handler cannot render arbitrary fields.
 */
public class DialogElicitationHandler implements Function<McpSchema.ElicitFormRequest, McpSchema.ElicitResult>
{
    /** The title of the confirmation dialog. */
    public static final String TITLE = "Confirm tool call";

    /** The label of the button that lets the tool run. */
    public static final String ALLOW = "Allow";

    /** The label of the button that refuses the tool. */
    public static final String DENY = "Deny";

    /** Marks a confirmation dialog's shell, so it is never chosen as another's parent. */
    static final String SHELL_MARKER = DialogElicitationHandler.class.getName();

    /**
     * Shows one question. Called on the UI thread; returns when the person answered or
     * the dialog was closed.
     */
    @FunctionalInterface
    public interface ConfirmationDialog
    {
        /**
         * @param message the question
         * @param onOpen  receives, once the dialog exists, the action that dismisses
         *                exactly this dialog; it is run on the UI thread
         * @return the answer; {@link Decision#CANCELLED} if dismissed
         */
        Decision ask( String message, Consumer<Runnable> onOpen );
    }

    private final Supplier<Display>                         display;
    private final Supplier<Duration>                        fallbackTimeout;
    private final ConfirmationDialog                        dialog;
    private final Function<Duration, CompletableFuture<?>> timer;

    /**
     * Creates the handler the in-Eclipse chat uses: the workbench display and a JFace
     * message dialog.
     *
     * @param fallbackTimeout how long to wait for a question that carries no deadline
     */
    public DialogElicitationHandler( Supplier<Duration> fallbackTimeout )
    {
        this( DialogElicitationHandler::workbenchDisplay, fallbackTimeout, DialogElicitationHandler::openDialog );
    }

    /**
     * Creates a handler with its display and dialog supplied, for tests.
     *
     * @param display         supplies the display to show the dialog on, or {@code null}
     * @param fallbackTimeout how long to wait for a question that carries no deadline
     * @param dialog          shows the question on the UI thread and returns the answer
     */
    public DialogElicitationHandler( Supplier<Display> display, Supplier<Duration> fallbackTimeout, ConfirmationDialog dialog )
    {
        this( display, fallbackTimeout, dialog, DialogElicitationHandler::after );
    }

    /**
     * Creates a handler whose deadlines a test controls.
     *
     * @param display         supplies the display to show the dialog on, or {@code null}
     * @param fallbackTimeout how long to wait for a question that carries no deadline
     * @param dialog          shows the question on the UI thread and returns the answer
     * @param timer           returns a future that completes when the given time has
     *                        passed - the question's expiry
     */
    public DialogElicitationHandler( Supplier<Display> display, Supplier<Duration> fallbackTimeout, ConfirmationDialog dialog,
            Function<Duration, CompletableFuture<?>> timer )
    {
        this.display = Objects.requireNonNull( display );
        this.fallbackTimeout = Objects.requireNonNull( fallbackTimeout );
        this.dialog = Objects.requireNonNull( dialog );
        this.timer = Objects.requireNonNull( timer );
    }

    /**
     * Completes when the time has passed. The completion runs on the JDK's delay
     * scheduler thread itself, not on the common pool, so a starved pool cannot hold a
     * dialog open past its deadline; what it triggers is cheap (a future completion and
     * an {@code asyncExec}).
     */
    private static CompletableFuture<?> after( Duration wait )
    {
        CompletableFuture<Object> expiry = new CompletableFuture<>();
        CompletableFuture.delayedExecutor( Math.max( 0, wait.toMillis() ), TimeUnit.MILLISECONDS, Runnable::run )
                .execute( () -> expiry.complete( null ) );
        return expiry;
    }

    /**
     * @param request a confirmation request
     * @return what is left of its deadline, the fallback timeout if it carries none, or
     *         {@code null} if the deadline it carries is malformed
     */
    Duration remaining( McpSchema.ElicitFormRequest request )
    {
        return switch ( ConfirmationForm.deadline( request.meta() ) )
        {
            case ConfirmationForm.Deadline.At at -> at.remaining( System.currentTimeMillis() );
            case ConfirmationForm.Deadline.Absent absent -> fallbackTimeout.get();
            case ConfirmationForm.Deadline.Invalid invalid -> null;
        };
    }

    @Override
    public ElicitResult apply( McpSchema.ElicitFormRequest request )
    {
        if ( request == null || !isConfirmationForm( request.requestedSchema() ) )
        {
            return result( Decision.CANCELLED );
        }
        Display uiDisplay = display.get();
        if ( uiDisplay == null || uiDisplay.isDisposed() )
        {
            return result( Decision.CANCELLED );
        }
        Duration wait = remaining( request );
        if ( wait == null || wait.isZero() )
        {
            // A malformed deadline is not "no deadline": refusing is the safe reading.
            // A passed one means the server already stopped waiting.
            return result( Decision.CANCELLED );
        }
        CompletableFuture<?> expiry = timer.apply( wait );
        if ( Display.getCurrent() == uiDisplay )
        {
            return result( askOnUiThread( uiDisplay, request.message(), expiry ) );
        }

        CompletableFuture<Decision> answer = new CompletableFuture<>();
        AtomicReference<Runnable> close = new AtomicReference<>();
        try
        {
            uiDisplay.asyncExec( () -> {
                if ( answer.isDone() )
                {
                    return; // the caller already gave up - do not ask a stale question
                }
                try
                {
                    answer.complete( dialog.ask( request.message(), closer -> {
                        close.set( closer );
                        if ( answer.isDone() )
                        {
                            closer.run(); // expired while the dialog was being built
                        }
                    } ) );
                }
                catch ( RuntimeException e )
                {
                    answer.complete( Decision.CANCELLED );
                }
            } );
        }
        catch ( RuntimeException e )
        {
            return result( Decision.CANCELLED ); // display disposed in the meantime
        }

        try
        {
            CompletableFuture.anyOf( answer, expiry ).get();
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
        }
        catch ( ExecutionException e )
        {
            // an expiry that failed still ends the wait
        }
        if ( answer.complete( Decision.TIMED_OUT ) )
        {
            closeOwnDialog( uiDisplay, close );
            return result( Decision.CANCELLED );
        }
        return result( answer.join() );
    }

    /**
     * Asks in place on the UI thread, closing the dialog when the question expires.
     */
    private Decision askOnUiThread( Display uiDisplay, String message, CompletableFuture<?> expiry )
    {
        AtomicReference<Runnable> close = new AtomicReference<>();
        AtomicBoolean expired = new AtomicBoolean();
        expiry.whenComplete( ( ignored, error ) -> {
            if ( uiDisplay.isDisposed() )
            {
                return;
            }
            uiDisplay.asyncExec( () -> {
                expired.set( true );
                Runnable closer = close.get();
                if ( closer != null )
                {
                    closer.run();
                }
            } );
        } );
        try
        {
            Decision decision = dialog.ask( message, closer -> {
                close.set( closer );
                if ( expiry.isDone() )
                {
                    expired.set( true );
                    closer.run();
                }
            } );
            return expired.get() ? Decision.TIMED_OUT : decision;
        }
        catch ( RuntimeException e )
        {
            return Decision.CANCELLED;
        }
        finally
        {
            close.set( null ); // the dialog is gone; a late expiry closes nothing
        }
    }

    /**
     * Closes the dialog of this one question, left open after its caller stopped
     * waiting, so a later click cannot be mistaken for an answer to a question nobody is
     * asking. Other questions' dialogs are left alone.
     */
    private static void closeOwnDialog( Display uiDisplay, AtomicReference<Runnable> close )
    {
        if ( uiDisplay.isDisposed() )
        {
            return;
        }
        uiDisplay.asyncExec( () -> {
            Runnable closer = close.get();
            if ( closer != null )
            {
                closer.run();
            }
        } );
    }

    private static ElicitResult result( Decision decision )
    {
        return switch ( decision == null ? Decision.CANCELLED : decision )
        {
            case ACCEPTED -> new ElicitResult( ElicitResult.Action.ACCEPT, Map.of( ConfirmationForm.FIELD, Boolean.TRUE ) );
            case DECLINED -> new ElicitResult( ElicitResult.Action.DECLINE, null );
            default -> new ElicitResult( ElicitResult.Action.CANCEL, null );
        };
    }

    @SuppressWarnings( "unchecked" )
    private static boolean isConfirmationForm( Map<String, Object> schema )
    {
        if ( schema == null || !( schema.get( "properties" ) instanceof Map<?, ?> properties ) )
        {
            return false;
        }
        return properties.size() == 1 && properties.get( ConfirmationForm.FIELD ) instanceof Map<?, ?> field
                && "boolean".equals( ( (Map<String, Object>) field ).get( "type" ) );
    }

    private static Display workbenchDisplay()
    {
        return PlatformUI.isWorkbenchRunning() ? PlatformUI.getWorkbench().getDisplay() : null;
    }

    /**
     * The shell a confirmation dialog is parented to: a workbench window's, which lives as
     * long as the workbench. Never the active shell as such - that may be another
     * confirmation dialog, and closing a shell disposes its children.
     *
     * @return the parent shell, or {@code null} for a top-level dialog
     */
    static Shell parentShell()
    {
        if ( !PlatformUI.isWorkbenchRunning() )
        {
            return null;
        }
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if ( window == null || window.getShell() == null || window.getShell().isDisposed() )
        {
            IWorkbenchWindow[] windows = PlatformUI.getWorkbench().getWorkbenchWindows();
            window = windows.length == 0 ? null : windows[0];
        }
        Shell shell = window == null ? null : window.getShell();
        return shell == null || shell.isDisposed() || shell.getData( SHELL_MARKER ) != null ? null : shell;
    }

    /**
     * Shows the question in a modal dialog parented to {@link #parentShell()}. Must run
     * on the UI thread.
     */
    static Decision openDialog( String message, Consumer<Runnable> onOpen )
    {
        return dialogWithParent( DialogElicitationHandler::parentShell ).ask( message, onOpen );
    }

    /**
     * The JFace confirmation dialog, parented to exactly the shell the supplier gives -
     * including none: JFace would otherwise replace a {@code null} parent of a modal
     * dialog with its default modal parent, the active shell, which can be another
     * confirmation.
     *
     * @param parent supplies the parent shell, or {@code null} for a top-level dialog
     * @return a dialog that asks on the UI thread
     */
    static ConfirmationDialog dialogWithParent( Supplier<Shell> parent )
    {
        return ( message, onOpen ) -> openDialog( parent.get(), message, onOpen );
    }

    private static Decision openDialog( Shell parent, String message, Consumer<Runnable> onOpen )
    {
        AtomicReference<Integer> pressed = new AtomicReference<>();
        MessageDialog dialog = new MessageDialog( parent, TITLE, null,
                message + "\n\nAn AssistAI chat tool call is waiting for your answer.", MessageDialog.QUESTION, 1, ALLOW, DENY )
        {
            @Override
            protected Shell getParentShell()
            {
                return parent; // exactly the chosen parent - never JFace's default modal parent
            }

            @Override
            protected void configureShell( Shell shell )
            {
                super.configureShell( shell );
                shell.setData( SHELL_MARKER, Boolean.TRUE );
                // Dismisses this dialog and no other, even if several are open.
                onOpen.accept( () -> {
                    if ( !shell.isDisposed() )
                    {
                        close();
                    }
                } );
            }

            @Override
            protected void buttonPressed( int buttonId )
            {
                pressed.set( buttonId );
                super.buttonPressed( buttonId );
            }
        };
        dialog.open();
        // Read the button actually pressed, not the return code: a dialog closed by its
        // deadline or disposed underneath it (workbench shutdown) reports the default
        // code, OK.
        Integer answer = pressed.get();
        if ( answer == null )
        {
            return Decision.CANCELLED;
        }
        return answer == 0 ? Decision.ACCEPTED : Decision.DECLINED;
    }
}
