package com.github.gradusnikov.eclipse.assistai.mcp.elicitation;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import com.github.gradusnikov.eclipse.assistai.mcp.elicitation.UserPrompter.Decision;

/**
 * The form a confirmation is asked with, and how its answer is read - kept in one place
 * so the legacy and the 2026-07-28 protocol ask exactly the same question.
 * <p>
 * The form has no fields: the question is the message, and the answer is the action. A
 * client renders it as the message with its accept and decline buttons and nothing to
 * fill in, so {@code action == accept} is the person's consent. An earlier version asked
 * for a pre-ticked boolean, {@value #FIELD}, which put a checkbox next to buttons that
 * already said the same thing. A client that still sends that field is honoured: if it is
 * present it must be the boolean {@code true}, so an unticked box stays a refusal.
 */
public final class ConfirmationForm
{
    /**
     * The boolean field older versions of the form asked for. It is no longer requested,
     * but an answer that carries it is still read - see {@link #decide(String, Map)}.
     */
    public static final String FIELD = "confirm";

    /**
     * The {@code _meta} key under which a confirmation carries its deadline, in epoch
     * milliseconds. The server stops waiting at that instant; a client in the same
     * process - the in-Eclipse chat - closes its dialog at the same instant instead of
     * starting a timeout of its own, so no dialog outlives the call it belongs to.
     */
    public static final String DEADLINE_META = "com.github.gradusnikov.assistai/confirmationDeadline";

    private ConfirmationForm()
    {
    }

    /** What a request says about its deadline. */
    public sealed interface Deadline
    {
        /** The request carries no deadline - it is not one of ours. */
        record Absent() implements Deadline
        {
        }

        /**
         * The request carries a usable deadline.
         *
         * @param epochMillis the deadline
         */
        record At( long epochMillis ) implements Deadline
        {
            /**
             * @param nowMillis the current time, in epoch milliseconds
             * @return how long remains until the deadline; zero once it has passed
             */
            public Duration remaining( long nowMillis )
            {
                // Compared before subtracting, so no extreme value can overflow into a
                // huge wait: a deadline after now leaves a positive, representable gap.
                return epochMillis <= nowMillis ? Duration.ZERO : Duration.ofMillis( epochMillis - nowMillis );
            }
        }

        /**
         * The key is there but its value is not an integral epoch-milliseconds timestamp
         * a {@code long} can hold - a string, {@code null}, a fraction, an out-of-range
         * number. Such a request is refused rather than treated as having no deadline.
         *
         * @param value the value found
         */
        record Invalid( Object value ) implements Deadline
        {
        }
    }

    /**
     * Reads the deadline a request carries, telling an absent deadline from a malformed
     * one.
     *
     * @param meta a request's {@code _meta}, or {@code null}
     * @return the deadline, its absence, or that it is invalid
     */
    public static Deadline deadline( Map<String, Object> meta )
    {
        if ( meta == null || !meta.containsKey( DEADLINE_META ) )
        {
            return new Deadline.Absent();
        }
        Object value = meta.get( DEADLINE_META );
        Long millis = integralMillis( value );
        return millis == null ? new Deadline.Invalid( value ) : new Deadline.At( millis );
    }

    private static Long integralMillis( Object value )
    {
        if ( value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte )
        {
            return ( (Number) value ).longValue();
        }
        try
        {
            if ( value instanceof BigInteger big )
            {
                return big.longValueExact();
            }
            if ( value instanceof BigDecimal decimal )
            {
                return decimal.longValueExact();
            }
            if ( value instanceof Double || value instanceof Float )
            {
                double number = ( (Number) value ).doubleValue();
                return Double.isFinite( number ) ? new BigDecimal( number ).longValueExact() : null;
            }
        }
        catch ( ArithmeticException e )
        {
            return null; // fractional, or beyond what a long holds
        }
        return null;
    }

    /**
     * @return a fresh copy of the form-mode schema the confirmation asks with: an object
     *         with no properties
     */
    public static Map<String, Object> requestedSchema()
    {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put( "type", "object" );
        schema.put( "properties", new LinkedHashMap<String, Object>() );
        return schema;
    }

    /**
     * @param schema a requested schema, or {@code null}
     * @return whether it is a confirmation: the form with no fields, or the earlier one
     *         whose only field is the boolean {@value #FIELD}
     */
    public static boolean isConfirmation( Map<String, Object> schema )
    {
        if ( schema == null || !( schema.get( "properties" ) instanceof Map<?, ?> properties ) )
        {
            return false;
        }
        if ( properties.isEmpty() )
        {
            return true;
        }
        return properties.size() == 1 && properties.get( FIELD ) instanceof Map<?, ?> field && "boolean".equals( field.get( "type" ) );
    }

    /**
     * Reads an elicitation answer.
     *
     * @param action  the answer's action: {@code accept}, {@code decline} or
     *                {@code cancel}, in any case; {@code null} counts as cancel
     * @param content the submitted form, or {@code null}
     * @return {@link Decision#ACCEPTED} for an accepted form - unless it carries a
     *         {@value #FIELD} that is anything but the boolean {@code true}
     */
    public static Decision decide( String action, Map<String, Object> content )
    {
        if ( action == null )
        {
            return Decision.CANCELLED;
        }
        switch ( action.trim().toLowerCase() )
        {
            case "accept":
                if ( content == null || !content.containsKey( FIELD ) )
                {
                    return Decision.ACCEPTED;
                }
                return Boolean.TRUE.equals( content.get( FIELD ) ) ? Decision.ACCEPTED : Decision.DECLINED;
            case "decline":
                return Decision.DECLINED;
            default:
                return Decision.CANCELLED;
        }
    }
}
