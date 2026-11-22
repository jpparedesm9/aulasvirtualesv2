package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.SaleCharges;
import cloud.aulasvirtuales.lms.membership.Ledger;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: LedgerService
 *
 * The institution's ledger (spec B §4.5, «correct money» §4.1): append-only. A sale enters NET: the gross ({@code SALE}) minus the
 * processor fee ({@code PROCESSOR_FEE}) and the platform commission ({@code SALE_COMMISSION}), the three available after
 * {@code billing.hold_days}; refunds and disputes subtract instantly, never more than the payment, and return the proportional part of the
 * commission ({@code COMMISSION_REFUND}).
 */
@Service
public class LedgerService implements Ledger {

    /**
     * Constants: Entry types
     *
     *    SALE              - Gross of a sale, positive.
     *    PROCESSOR_FEE     - Processor fee, negative.
     *    SALE_COMMISSION   - Platform commission, negative.
     *    COMMISSION_REFUND - Part of the commission returned with a refund, positive.
     *    REFUND            - Refund, negative, available immediately.
     *    REVERSAL          - Reversal or dispute, negative, available immediately.
     *    ADJUSTMENT        - Audited manual correction, signed.
     */
    public static final String SALE = "SALE";
    public static final String PROCESSOR_FEE = "PROCESSOR_FEE";
    public static final String SALE_COMMISSION = "SALE_COMMISSION";
    public static final String COMMISSION_REFUND = "COMMISSION_REFUND";
    public static final String REFUND = "REFUND";
    public static final String REVERSAL = "REVERSAL";
    public static final String ADJUSTMENT = "ADJUSTMENT";
    /**
     * Constant: AVAILABLE_NOW
     *
     * Availability date of every entry that counts immediately (refund, reversal, commission return, adjustment): a constant and not the
     * JVM clock, which could be ahead of the database's and leave it «pending».
     */
    public static final Instant AVAILABLE_NOW = Instant.EPOCH;

    private final LedgerStore store;
    private final BillingTerms terms;

    LedgerService(LedgerStore store, BillingTerms terms) {
        this.store = store;
        this.terms = terms;
    }

    /**
     * Function: recordSale
     *
     * Entries of the sale: gross, fee and commission, with the same availability date; the one with amount 0 is omitted. Idempotent by
     * (payment, type). It goes in the same transaction as the payment insert. {@code true} if any entry was written.
     *
     * Parameters:
     *
     *    tenantId   - Institution that sells.
     *    paymentId  - {@code billing_payment.id} of the sale.
     *    grossCents - Gross charged.
     *    charges    - Fee and commission fixed at sale time.
     *    paidAt     - Charge time; availability is that time plus {@code billing.hold_days}.
     *
     * Returns:
     *
     *    True if any entry was written.
     *
     * Throws:
     *
     *    IllegalArgumentException - If the gross is negative or the net turns out negative.
     */
    @Transactional
    public boolean recordSale(UUID tenantId, UUID paymentId, int grossCents, SaleCharges charges, Instant paidAt) {
        if (grossCents < 0 || charges.netCents(grossCents) < 0) throw new IllegalArgumentException("grossCents");
        Instant available = (paidAt == null ? Instant.now() : paidAt).plus(Duration.ofDays(terms.holdDays()));
        boolean wrote = saleEntry(tenantId, paymentId, SALE, grossCents, available);
        wrote |= saleEntry(tenantId, paymentId, PROCESSOR_FEE, -charges.feeCents(), available);
        wrote |= saleEntry(tenantId, paymentId, SALE_COMMISSION, -charges.commissionCents(), available);
        return wrote;
    }

    private boolean saleEntry(UUID tenantId, UUID paymentId, String kind, long amountCents, Instant available) {
        return amountCents != 0 && store.insertIfAbsent(new LedgerStore.Entry(UUID.randomUUID(), tenantId, kind, amountCents, available, paymentId, null, null, null, null));
    }

    /**
     * Function: recordReversal
     *
     * Refund or reversal of {@code amountCents} (positive), available immediately; the balance can go negative. The debit is limited to
     * what remains to be refunded of the payment (gross minus the {@code REFUND} and {@code REVERSAL} already recorded, with or without a
     * reference). The commission is returned on the ACCUMULATED amount:
     * {@code round(commission × (already refunded + debit) / gross) − commission already returned} (half up, between 0 and what remains of
     * the commission), with the same reference; this way a fully refunded payment returns exactly its commission, with no cents lost by
     * rounding each partial one. It goes inside the webhook's transaction, with the payment row already locked: two simultaneous refunds do
     * not see the same remainder.
     *
     * Parameters:
     *
     *    tenantId    - Institution that owns the payment.
     *    paymentId   - Payment refunded.
     *    kind        - {@code REFUND} or {@code REVERSAL}.
     *    amountCents - Amount requested, positive.
     *    externalRef - Reference at the gateway (refund id); it provides the idempotency.
     *    charges     - Gross and commission of the payment.
     *
     * Returns:
     *
     *    Cents debited; 0 if the reference was already recorded or nothing remains to be refunded.
     *
     * Throws:
     *
     *    IllegalArgumentException - If the type is neither {@code REFUND} nor {@code REVERSAL}, the amount is not positive or the reference
     *    is missing.
     */
    @Transactional
    public long recordReversal(UUID tenantId, UUID paymentId, String kind, long amountCents, String externalRef, MembershipPayments.PaymentCharges charges) {
        return recordReversal(tenantId, paymentId, kind, amountCents, externalRef, charges, null);
    }

    /**
     * Function: recordReversal
     *
     * Like {@link #recordReversal(UUID, UUID, String, long, String, MembershipPayments.PaymentCharges)}, with a note on the debit entry
     * (the portal's manual refund).
     */
    @Transactional
    public long recordReversal(UUID tenantId, UUID paymentId, String kind, long amountCents, String externalRef, MembershipPayments.PaymentCharges charges,
                               String note) {
        if (!REFUND.equals(kind) && !REVERSAL.equals(kind)) throw new IllegalArgumentException("kind");
        if (amountCents <= 0) throw new IllegalArgumentException("amountCents");
        if (externalRef == null || externalRef.isBlank()) throw new IllegalArgumentException("externalRef");
        long refunded = -store.sumOfPayment(paymentId, REFUND, REVERSAL);
        long debit = Math.min(amountCents, charges.amountCents() - refunded);
        if (debit <= 0) return 0;
        if (!store.insertIfAbsent(new LedgerStore.Entry(UUID.randomUUID(), tenantId, kind, -debit, AVAILABLE_NOW, paymentId, null, note, externalRef, null))) return 0;
        long alreadyReturned = store.sumOfPayment(paymentId, COMMISSION_REFUND);
        long returned = Math.min(Math.max(commissionShare(charges, refunded + debit) - alreadyReturned, 0), charges.commissionCents() - alreadyReturned);
        if (returned > 0) {
            store.insertIfAbsent(new LedgerStore.Entry(UUID.randomUUID(), tenantId, COMMISSION_REFUND, returned, AVAILABLE_NOW, paymentId, null, null, externalRef, null));
        }
        return debit;
    }

    /**
     * Function: commissionShare
     *
     * {@code commission × refunded / gross}, rounded half up (all non-negative; fits in a long: int × int).
     */
    static long commissionShare(MembershipPayments.PaymentCharges charges, long refundedCents) {
        long gross = charges.amountCents();
        if (gross <= 0 || charges.commissionCents() <= 0) return 0;
        return (2 * charges.commissionCents() * refundedCents + gross) / (2 * gross);
    }

    /**
     * Function: refundedCents
     *
     * Cents already refunded of the payment (positive): its {@code REFUND} and {@code REVERSAL} entries, with or without a reference.
     */
    public long refundedCents(UUID paymentId) { return -store.sumOfPayment(paymentId, REFUND, REVERSAL); }

    /**
     * Function: hasReference
     *
     * Is there already an entry of that type with that external reference (a resend of the same refund)?
     */
    public boolean hasReference(String kind, String externalRef) { return store.hasReference(kind, externalRef); }

    /**
     * Function: ofReference
     *
     * The payment and the amount of the entry of that type with that external reference, if there is one (the reference is unique per
     * type).
     */
    public java.util.Optional<LedgerStore.Referenced> ofReference(String kind, String externalRef) { return store.ofReference(kind, externalRef); }

    /**
     * Function: recordAdjustment
     *
     * Audited correction (note required): the only way to amend the ledger. Available immediately.
     *
     * Parameters:
     *
     *    tenantId    - Institution whose balance is corrected.
     *    amountCents - Signed amount in cents.
     *    note        - Reason; required.
     *
     * Returns:
     *
     *    The entry id.
     *
     * Throws:
     *
     *    IllegalArgumentException - If the note is missing or blank.
     */
    @Transactional
    public UUID recordAdjustment(UUID tenantId, long amountCents, String note) {
        if (note == null || note.isBlank()) throw new IllegalArgumentException("note");
        LedgerStore.Entry e = new LedgerStore.Entry(UUID.randomUUID(), tenantId, ADJUSTMENT, amountCents, AVAILABLE_NOW, null, null, note.trim(), null, null);
        store.insertIfAbsent(e);
        return e.id();
    }

    @Override
    public UUID adjust(UUID tenantId, long amountCents, String note) { return recordAdjustment(tenantId, amountCents, note); }

    @Override
    public LedgerBalance balance(UUID tenantId) { return store.balance(tenantId); }

    /**
     * Function: lastMonths
     *
     * The last {@code months} UTC months (the current one last), with zeros where there were no entries.
     */
    public List<LedgerStore.MonthTotal> lastMonths(UUID tenantId, int months) {
        YearMonth first = YearMonth.now(ZoneOffset.UTC).minusMonths(months - 1L);
        Map<String, LedgerStore.MonthTotal> found = new HashMap<>();
        store.monthly(tenantId, first.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant()).forEach(m -> found.put(m.month(), m));
        List<LedgerStore.MonthTotal> out = new ArrayList<>(months);
        for (int i = 0; i < months; i++) {
            String key = first.plusMonths(i).toString();
            out.add(found.getOrDefault(key, LedgerStore.MonthTotal.empty(key)));
        }
        return out;
    }
}
