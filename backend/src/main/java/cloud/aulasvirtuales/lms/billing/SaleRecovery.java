package cloud.aulasvirtuales.lms.billing;

/**
 * Interface: SaleRecovery
 *
 * Backfill of lost sales (ADR-0121): PayPal retries {@code PAYMENT.SALE.COMPLETED} for a few days and then gives it up as lost. Without the
 * sale, a renewal charged before the cancellation or an already started successor expire even though they were paid, and a membership does
 * not record its charge in the ledger. The sweep asks PayPal for the recent sales of each open subscription and those not recorded here
 * enter through the same path as the webhook (platform plan or its module's handler): idempotent by sale id, with the same rules for late
 * charges and for legitimate charges prior to the cancellation.
 *
 * HTTP call to PayPal: never inside a database transaction. If PayPal fails it throws {@code DomainException(PAYPAL_ERROR)} (or
 * {@code PAYPAL_NOT_CONFIGURED}).
 */
public interface SaleRecovery {

    /**
     * Function: recover
     *
     * {@code COMPLETED} sales of the PayPal subscription in the last days that are not recorded here, processed as if their webhook had
     * arrived. Returns how many were processed (0 if none was missing).
     *
     * Parameters:
     *
     *    paypalSubscriptionId - Subscription id in PayPal.
     *
     * Returns:
     *
     *    How many sales were processed.
     *
     * Throws:
     *
     *    DomainException - {@code PAYPAL_ERROR} (or {@code PAYPAL_NOT_CONFIGURED}) if PayPal fails.
     */
    int recover(String paypalSubscriptionId);
}
