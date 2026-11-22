package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;
import java.util.UUID;

/**
 * Interface: PayPalSubscriptionHandler
 *
 * SPI for PayPal subscriptions that are not platform plans (memberships, B charges, R1). It is implemented by another module; billing
 * queries it without depending on it. Everything runs on the webhook or sweep thread, with no open transaction except
 * {@link #onPaymentReversed}; an exception makes the webhook answer 500 and PayPal retry.
 */
public interface PayPalSubscriptionHandler {

    /**
     * Class: Sale
     *
     * Already validated sale: id, amount in cents (fits in an int) and charge instant. {@code feeCents} is PayPal's fee
     * ({@code transaction_fee.value}); null if the event does not carry a valid one. {@code paidAtKnown = false}: the event did not carry a
     * readable date and {@code paidAt} is the arrival time; that sale is never classified as a late charge (spec §4.1: the charge time is
     * compared, never the arrival time).
     */
    record Sale(String saleId, int amountCents, Instant paidAt, Integer feeCents, boolean paidAtKnown) {
        /**
         * Function: Sale
         *
         * Sale with PayPal's charge date.
         */
        public Sale(String saleId, int amountCents, Instant paidAt, Integer feeCents) { this(saleId, amountCents, paidAt, feeCents, true); }
    }

    /**
     * Class: Event
     *
     * Event of a subscription that billing does not know. {@code subscriptionId} is the verified PayPal id ({@code resource.id} or
     * {@code billing_agreement_id}), never {@code custom_id}. {@code sale} only on PAYMENT.SALE.COMPLETED and null if the sale did not
     * carry an id or a valid amount.
     */
    record Event(String type, String subscriptionId, Sale sale) { }

    /**
     * Class: Reversal
     *
     * Refund ({@code REFUND}) or reversal ({@code REVERSAL}) of a membership payment; positive amount in cents. {@code externalRef}
     * identifies the refund in PayPal (refund id, or event id in a reversal): a resend with the same reference is not recorded twice.
     */
    record Reversal(UUID paymentId, UUID tenantId, String kind, long amountCents, String externalRef) { }

    /**
     * Class: Result
     *
     * {@code handled=false}: the subscription does not belong to this handler. {@code note} is stored alongside the event (null = no note).
     */
    record Result(boolean handled, String note) {
        public static final Result NOT_MINE = new Result(false, null);
        public static Result handled(String note) { return new Result(true, note); }
    }

    /**
     * Function: onEvent
     *
     * Handles a PayPal event for a subscription that billing does not know.
     *
     * Parameters:
     *
     *    event - The verified event.
     *
     * Returns:
     *
     *    {@link Result#NOT_MINE} if the subscription does not belong to this handler, or the outcome with its note.
     */
    Result onEvent(Event event);

    /**
     * Function: onPaymentReversed
     *
     * Called inside billing's transaction, with the payment row locked; afterwards billing marks the payment REFUNDED if the amount
     * refunded reaches the gross. It must be idempotent by {@code externalRef} (PayPal resends). Returns the note that is stored alongside
     * the event if the handler does not record it ({@code null} = no note). Never called for a late charge ({@code late_charge}, spec
     * §4.1.3): it did not enter the ledger, so billing marks it REFUNDED without recording anything (the platform absorbs it).
     *
     * Parameters:
     *
     *    reversal - The refund or reversal to record.
     *
     * Returns:
     *
     *    The note stored alongside the event if it is not recorded, or {@code null}.
     */
    String onPaymentReversed(Reversal reversal);

    /**
     * Function: sweep
     *
     * Billing's scheduled sweep, under its session lock and without an outer transaction.
     */
    void sweep();

    /**
     * Function: retryPendingCancels
     *
     * Billing's fast tick (every 10 minutes by default), under the same session lock as the sweep and without an outer transaction: retries
     * in PayPal the requested cancellations that are not yet confirmed. The failure of one subscription must not abort the rest, but after
     * 5 consecutive PayPal outages ({@link PayPalGateway#outage}) the pass must stop (the rest waits for the next tick): the lock is
     * shared. A rejection specific to one row (4xx) is skipped without counting, so it does not block the newer ones. Refunds of late
     * charges do not go through here: billing retries them in the same tick (they are its own payments).
     */
    void retryPendingCancels();
}
