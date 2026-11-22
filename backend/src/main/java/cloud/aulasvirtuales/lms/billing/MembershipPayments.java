package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: MembershipPayments
 *
 * Membership charges in {@code billing_payment} (kind MEMBERSHIP), for the memberships module (spec B §3, §4.5).
 */
public interface MembershipPayments {

    /**
     * Class: MembershipPayment
     *
     * {@code feeCents} and {@code commissionCents}: the charges fixed at sale time (0 on charges that predate the net sale).
     */
    record MembershipPayment(UUID id, UUID memberSubscriptionId, int amountCents, String status, Instant paidAt, Instant refundedAt, int feeCents, int commissionCents) { }

    /**
     * Class: PaymentCharges
     *
     * Gross amount and commission fixed at sale time of a payment (commission 0 on payments that predate the net sale).
     */
    record PaymentCharges(int amountCents, int commissionCents) { }

    /**
     * Class: LastSale
     *
     * Latest charge of a member subscription (spec §4.4, refund of the last payment). {@code commissionCents} is 0 on charges that predate
     * the net sale. {@code status}: COMPLETED or REFUNDED. {@code adminRefundRequestedAt}: when the institution asked to refund it
     * ({@link #markAdminRefundRequested}); null if never.
     */
    record LastSale(UUID paymentId, String paypalSaleId, int amountCents, int commissionCents, String status, Instant paidAt, boolean lateCharge,
                    Instant adminRefundRequestedAt) { }

    /**
     * Function: recordSale
     *
     * Inserts the charge with its fees (fee and commission fixed at sale time) if its PayPal sale is new and returns its id; empty if the
     * sale was already recorded. It joins the caller's transaction: this way the ledger entries go into the same transaction (spec B §4.5).
     */
    Optional<UUID> recordSale(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt, SaleCharges charges);

    /**
     * Function: recordExternalSale
     *
     * Membership charge from a provider without a PayPal sale (PagoPlux, spec 2026-11-18 §4.6): like {@link #recordSale} but with
     * {@code provider} and {@code externalRef} (its transaction id) and a null {@code paypal_sale_id}, so the PayPal sweeps skip it.
     * Inserts and returns its id if {@code (provider, externalRef)} is new; empty if it was already recorded. This is decided by the
     * partial unique index {@code billing_payment_provider_ref}, also between two overlapping calls (the second waits for the first and
     * does not insert). It joins the caller's transaction: the ledger entries go into the same one.
     */
    Optional<UUID> recordExternalSale(String provider, UUID tenantId, UUID memberSubscriptionId, int amountCents, String externalRef, Instant paidAt,
                                      SaleCharges charges);

    /**
     * Function: externalPaymentId
     *
     * Id of that provider's payment with that external reference, if it exists (the one already recorded when {@link #recordExternalSale}
     * does not insert).
     */
    Optional<UUID> externalPaymentId(String provider, String externalRef);

    /**
     * Function: recordLateCharge
     *
     * Late charge (spec §4.1.3: executed after the cancellation was requested): inserts the payment with {@code late_charge}, without fees
     * (it does not enter the ledger), if its PayPal sale is new and returns its id; empty if the sale was already recorded. It joins the
     * caller's transaction.
     */
    Optional<UUID> recordLateCharge(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt);

    /**
     * Function: refundLateCharge
     *
     * Fully refunds in PayPal a late charge not yet refunded (key {@code "late-" + sale}) and, if PayPal accepts, leaves it REFUNDED. HTTP
     * call: never inside a transaction. Never throws: {@code false} if it was not done (it is not a pending late charge or PayPal failed);
     * billing's fast tick retries the pending ones with the same key.
     */
    boolean refundLateCharge(UUID paymentId);

    /**
     * Function: lastSale
     *
     * The most recent charge (by payment date) of the member subscription; empty if it has none. A late charge does not count: it pays no
     * period and is refunded automatically ({@link #refundLateCharge}), so it is never «the last payment» the institution refunds.
     */
    Optional<LastSale> lastSale(UUID memberSubscriptionId);

    /**
     * Function: markAdminRefundRequested
     *
     * Marks that the institution asks to refund this payment, before asking PayPal: in its own short transaction, with the payment row
     * locked by the update itself. Only the first time: {@code true} if it was marked now.
     */
    boolean markAdminRefundRequested(UUID paymentId);

    /**
     * Function: lockPayment
     *
     * Locks the payment row until the end of the caller's transaction (mandatory), like billing's refund webhook: it serializes the ledger
     * entry of a refund with that of the webhook for the same payment.
     */
    void lockPayment(UUID paymentId);

    /**
     * Function: markRefundedIfSettled
     *
     * Within the caller's transaction and with the payment locked: moves it to REFUNDED if the amount refunded in the ledger reaches its
     * gross (the same rule as the refund webhook). {@code true} if it changed now.
     */
    boolean markRefundedIfSettled(UUID paymentId);

    /**
     * Class: PaymentSource
     *
     * Whose and what a payment is: institution, type ({@code kind}), provider ({@code PAYPAL}|{@code PAGOPLUX}) and whether it is a late
     * charge.
     */
    record PaymentSource(UUID tenantId, String kind, String provider, boolean lateCharge) { }

    /**
     * Function: source
     *
     * Institution, type and provider of the payment (of any type); empty if it does not exist.
     */
    Optional<PaymentSource> source(UUID paymentId);

    /**
     * Function: charges
     *
     * Gross amount and commission of the payment; empty if it does not exist.
     */
    Optional<PaymentCharges> charges(UUID paymentId);

    /**
     * Function: page
     *
     * Membership charges of the institution, most recent first.
     */
    List<MembershipPayment> page(UUID tenantId, int page, int size);

    /**
     * Function: count
     *
     * How many membership charges the institution has (the total that {@link #page} paginates).
     */
    long count(UUID tenantId);
}
