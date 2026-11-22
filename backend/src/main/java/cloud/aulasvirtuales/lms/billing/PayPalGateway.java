package cloud.aulasvirtuales.lms.billing;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;

/**
 * Interface: PayPalGateway
 *
 * PayPal (Subscriptions v1) for other modules (memberships, B charges): delegates to billing's client and configuration. Every call is HTTP
 * and must never be made inside a database transaction. Without credentials it throws {@code DomainException(PAYPAL_NOT_CONFIGURED)}; if
 * PayPal fails, {@code DomainException(PAYPAL_ERROR)} with the {@code status} property (PayPal's HTTP status; 404 = PayPal does not know
 * the subscription).
 */
public interface PayPalGateway {

    /**
     * Class: RemoteSubscription
     *
     * The subscription as PayPal sees it: id, status, approval link, start, next charge and plan.
     */
    record RemoteSubscription(String id, String status, String approveUrl, Instant startTime, Instant nextBillingTime, String planId) { }

    /**
     * Function: configured
     *
     * Whether PayPal credentials are configured.
     */
    boolean configured();

    /**
     * Function: createMonthlyPlan
     *
     * Monthly plan on the platform's common product (created if missing). Price in USD cents (> 0); name ≤ 127 characters.
     *
     * Parameters:
     *
     *    name       - Plan name in PayPal.
     *    priceCents - Monthly price in dollar cents.
     *
     * Returns:
     *
     *    The plan id in PayPal.
     */
    String createMonthlyPlan(String name, int priceCents);

    /**
     * Class: RefundResult
     *
     * Refund of a sale: refund id in PayPal and amount returned in USD cents.
     */
    record RefundResult(String refundId, int amountCents) { }

    /**
     * Function: createSubscription
     *
     * Creates a subscription pending the subscriber's approval.
     *
     * Parameters:
     *
     *    planId    - PayPal plan.
     *    customId  - Own reference that PayPal returns in its events.
     *    returnUrl - Where the subscriber returns after approving.
     *    cancelUrl - Where the subscriber returns if they cancel.
     *
     * Returns:
     *
     *    The created subscription, with its approval link.
     */
    RemoteSubscription createSubscription(String planId, String customId, String returnUrl, String cancelUrl);

    /**
     * Function: createSubscription
     *
     * Like {@link #createSubscription(String, String, String, String)} but the first charge is at {@code startTime} (future; {@code null} =
     * now).
     */
    RemoteSubscription createSubscription(String planId, String customId, Instant startTime, String returnUrl, String cancelUrl);

    /**
     * Function: refundSale
     *
     * Full refund of a subscription sale (v1 id from {@code PAYMENT.SALE.COMPLETED}). The same {@code idempotencyKey} returns the same
     * refund. A failure throws {@code DomainException(PAYPAL_ERROR)} with the {@code status} property; also if PayPal returns the refund in
     * a state that is neither {@code completed} nor {@code pending} (without {@code status}: the HTTP call succeeded). See
     * https://developer.paypal.com/api/deprecated/payments/v1/sale-refund (Refund sale).
     *
     * Parameters:
     *
     *    saleId         - v1 id of the sale ({@code PAYMENT.SALE.COMPLETED}).
     *    idempotencyKey - Same key, same refund.
     *
     * Returns:
     *
     *    The refund id and the amount returned.
     *
     * Throws:
     *
     *    DomainException - {@code PAYPAL_ERROR} with the {@code status} property, or {@code PAYPAL_NOT_CONFIGURED} without credentials.
     */
    RefundResult refundSale(String saleId, String idempotencyKey);

    /**
     * Function: getSubscription
     *
     * Fetches the subscription from PayPal. A 404 from PayPal ({@code PAYPAL_ERROR} with {@code status} 404) means it does not know it.
     */
    RemoteSubscription getSubscription(String id);

    /**
     * Function: outage
     *
     * Does the failure look like a PayPal outage (it counts toward the cap of consecutive failures of the retries) or a rejection specific
     * to that row? Row rejection: {@code PAYPAL_ERROR} with a 4xx {@code status} (except 408 and 429), or a refund that PayPal returned as
     * failed or cancelled ({@code refundState} property). Everything else (timeout, no response, no {@code status}, 5xx, 408, request rate
     * limit 429, not configured) is an outage: with PayPal rate-limiting, the pass must stop, not walk through all the rows.
     *
     * Parameters:
     *
     *    e - The failure of a PayPal call.
     *
     * Returns:
     *
     *    True if it is an outage (counts toward the cap of consecutive failures); false if it is a rejection specific to that row.
     */
    static boolean outage(RuntimeException e) {
        if (!(e instanceof DomainException d) || d.code() != ErrorCode.PAYPAL_ERROR) return true;
        if (d.properties().containsKey("refundState")) return false;
        if (!(d.properties().get("status") instanceof Integer status)) return true;
        return status == 408 || status == 429 || status < 400 || status >= 500;
    }

    /**
     * Function: cancelSubscription
     *
     * PayPal only allows cancelling ACTIVE or SUSPENDED: with any other state it answers 422 and PAYPAL_ERROR is thrown here.
     *
     * Parameters:
     *
     *    id     - Subscription id in PayPal.
     *    reason - Reason sent to PayPal.
     */
    void cancelSubscription(String id, String reason);
}
