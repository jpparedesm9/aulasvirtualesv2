package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: Cancellation
 *
 * Data of a subscription cancellation: when and who requested it, the (optional) reason and, once the cancellation is recorded in PayPal,
 * the confirmation instant. It lives in the root of {@code billing} because {@code membership} also uses it.
 *
 * Parameters:
 *
 *    requestedAt - When the cancellation was requested.
 *    origin      - Who originated it ({@link CancelOrigin}).
 *    reasonCode  - Reason code, if one was chosen.
 *    reasonText  - Free text of the reason.
 *    actor       - User who requested it; null if the system originated it.
 *    note        - Internal note.
 *    confirmedAt - Instant at which the cancellation was recorded in PayPal; null while it is still unconfirmed.
 */
public record Cancellation(Instant requestedAt, CancelOrigin origin, String reasonCode, String reasonText, UUID actor, String note,
                           Instant confirmedAt) {
    /**
     * Function: pending
     *
     * Is the cancellation still to be confirmed in PayPal?
     */
    public boolean pending() { return confirmedAt == null; }

    /**
     * Function: isLateCharge
     *
     * Late charge (spec §4.1.3): PayPal executed it AFTER the cancellation was requested (the charge time is compared, not the arrival time
     * of the webhook). One at the same instant or earlier is legitimate. Without a request date (no cancellation, or marked before it was
     * recorded) it is never one.
     *
     * Parameters:
     *
     *    c      - The cancellation; may be null.
     *    paidAt - Time of the charge according to PayPal.
     *
     * Returns:
     *
     *    True if the charge is later than the cancellation request.
     */
    public static boolean isLateCharge(Cancellation c, Instant paidAt) {
        return c != null && c.requestedAt() != null && paidAt != null && paidAt.isAfter(c.requestedAt());
    }
}
