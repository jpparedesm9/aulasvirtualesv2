package cloud.aulasvirtuales.lms.membership;

import java.util.UUID;

/**
 * Interface: MembershipRefunds
 *
 * Manual refund of a PagoPlux membership charge, done by the superadministrator outside the application (spec 2026-11-18 §4.7: Plan 1 does
 * not refund in PagoPlux). It only records: {@code REFUND} with the commission returned through the same ledger path as the PayPal webhook,
 * and the payment moves to {@code REFUNDED} if it ends up fully refunded. It does not touch the member's access.
 */
public interface MembershipRefunds {

    /**
     * Function: refundManually
     *
     * Records the refund of {@code amountCents} (1..what remains to be refunded) of the payment, with the external reference
     * {@code "manual:" + reference}: idempotent (the same reference for the same payment records only once) and unique (another payment
     * cannot reuse it, 409). 404 if the payment does not exist; 422 if it is not a PagoPlux membership payment or the data are not valid;
     * 409 if the amount exceeds what remains to be refunded (no entries). One transaction with the payment row locked and the audit inside.
     *
     * Parameters:
     *
     *    paymentId   - PagoPlux membership payment being refunded.
     *    amountCents - Amount returned, between 1 and what remains to be refunded.
     *    reference   - Reference written by the person (1 to 100 characters); stored as {@code manual:} plus the reference.
     *    note        - Note (1 to 500 characters).
     *    actor       - Superadministrator who records it; goes into the audit.
     *
     * Throws:
     *
     *    DomainException - 404 if the payment does not exist; 422 if it is not a PagoPlux membership payment or the data are not valid; 409
     *    if the amount exceeds the refundable amount or the reference already belongs to another payment or amount.
     */
    void refundManually(UUID paymentId, long amountCents, String reference, String note, UUID actor);
}
