package cloud.aulasvirtuales.lms.pagoplux;

import java.time.Instant;
import java.util.UUID;

/**
 * Interface: PaymentPurposeHandler
 *
 * SPI of the payment purposes (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.6). {@code billing} and {@code membership}
 * implement it; {@code pagoplux} consumes it without importing them, so there are no cycles between modules.
 */
public interface PaymentPurposeHandler {

    /**
     * Function: supports
     *
     * Whether this consumer handles the purpose ({@code PLAN}, {@code PACK} or {@code MEMBERSHIP}).
     *
     * Parameters:
     *
     *    purpose - Purpose of the payment order.
     *
     * Returns:
     *
     *    True if this implementation handles it.
     */
    boolean supports(String purpose);

    /**
     * Function: canonicalRef
     *
     * The canonical form of the reference: the one stored in {@code payment_intent.purpose_ref}, the one that counts in the cap per
     * {@code (purpose, reference)} and the one that {@link #quote} receives. Pure and without a database: two spellings of the same object
     * (e.g. an upper-case UUID or one with short groups) must give the same string, or an anonymous user would dodge the cap with variants.
     * By default, without surrounding spaces.
     *
     * Parameters:
     *
     *    ref - Reference as it arrived.
     *
     * Returns:
     *
     *    The canonical reference ({@code null} if {@code null} arrived in the default implementation).
     *
     * Throws:
     *
     *    DomainException - If the reference cannot be canonicalized: the same one {@link #quote} would give with it (without the value in
     *    the message).
     */
    default String canonicalRef(String ref) { return ref == null ? null : ref.strip(); }

    /**
     * Function: quote
     *
     * Validates and fixes the amount. No side effects.
     *
     * Parameters:
     *
     *    request - Institution, user, purpose and canonical reference.
     *
     * Returns:
     *
     *    The amount in cents and the description.
     *
     * Throws:
     *
     *    DomainException - 409 or 404 when the object cannot be charged.
     */
    Quote quote(QuoteRequest request);

    /**
     * Function: fulfill
     *
     * Records the payment and its effect in a transaction of the implementation's own (the settlement calls it outside any transaction) and
     * returns {@code billing_payment.id}. Contract (spec §4.5, Ruling 9):
     *
     * - *Idempotent by {@code (provider, externalRef)}*, guaranteed by the database's unique index ({@code billing_payment_provider_ref}),
     *   NOT by querying before inserting: two calls can genuinely overlap (the retry resumes an order whose {@code fulfill} takes longer
     *   than {@code app.pagoplux.settling-retry-after}). The repetition returns the same payment without repeating effects.
     * - *Permanent business conflict* (the effect can no longer be applied: e.g. a PayPal subscription approved or another plan paid
     *   between the quote and the settlement, or an unknown plan): throw a {@code DomainException} with HTTP status 4xx, leaving NO partial
     *   effect (its own transaction must roll back). The settlement leaves the order under review with only the error code, closes the
     *   notice and does not retry: the money is received and a person decides from the inbox.
     * - *Transient failure* (database down, a 5xx {@code DomainException}, any other exception): throw something else. The order stays in
     *   settlement, the webhook answers 500 and the scheduled task retries.
     *
     * Parameters:
     *
     *    paid - The charged order and the transaction data.
     *
     * Returns:
     *
     *    The {@code billing_payment} id.
     */
    UUID fulfill(PaidIntent paid);

    /**
     * Class: QuoteRequest
     *
     * What is quoted: institution, user, purpose and canonical reference.
     */
    record QuoteRequest(UUID tenantId, UUID userId, String purpose, String ref) { }

    /**
     * Class: Quote
     *
     * Amount in cents and description returned by {@link #quote}.
     */
    record Quote(int amountCents, String description) { }

    /**
     * Class: PaidIntent
     *
     * Already charged order received by {@link #fulfill}: identifiers, amount, transaction id and PagoPlux receipt, and payment date.
     */
    record PaidIntent(UUID intentId, UUID tenantId, UUID payerUserId, String purpose, String ref,
                      int amountCents, String transactionId, String voucher, Instant paidAt) { }
}
