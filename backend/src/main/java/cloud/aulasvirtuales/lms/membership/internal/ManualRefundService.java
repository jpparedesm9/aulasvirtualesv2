package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.MembershipPayments.PaymentSource;
import cloud.aulasvirtuales.lms.membership.MembershipRefunds;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: ManualRefundService
 *
 * Manual refund of PagoPlux membership charges (spec 2026-11-18 §4.7, §8): the superadministrator returned the money outside the
 * application and here it is only recorded. One transaction with the RLS context of the payment's institution: it locks the payment row
 * (like the refund webhook, so two simultaneous refunds do not see the same remainder), checks the reference, validates the amount against
 * what remains, records {@code REFUND} and the returned commission ({@link LedgerService#recordReversal}), marks the payment
 * {@code REFUNDED} if it ended up fully refunded and writes the audit: if anything fails, nothing is left. After the commit, it notifies
 * the institution like a PayPal refund. PayPal does not change: its payments are rejected here (422).
 */
@Service
public class ManualRefundService implements MembershipRefunds {

    private static final Logger log = LoggerFactory.getLogger(ManualRefundService.class);

    static final String AUDIT_ACTION = "billing.payment.manual-refund";
    /**
     * Constant: REFERENCE_PREFIX
     *
     * Prefix of the entry's external reference: it separates manual references from the gateways' refund ids.
     */
    static final String REFERENCE_PREFIX = "manual:";
    static final int REFERENCE_MAX = 100;
    static final int NOTE_MAX = 500;
    private static final String PAGOPLUX = "PAGOPLUX";
    private static final String MEMBERSHIP = "MEMBERSHIP";

    private final MembershipPayments payments;
    private final LedgerService ledger;
    private final MemberSubscriptionStore subs;
    private final PlatformSettings audit;
    private final MembershipNotifier notifier;
    private final TransactionTemplate tx;

    ManualRefundService(MembershipPayments payments, LedgerService ledger, MemberSubscriptionStore subs, PlatformSettings audit, MembershipNotifier notifier,
                        PlatformTransactionManager txManager) {
        this.payments = payments;
        this.ledger = ledger;
        this.subs = subs;
        this.audit = audit;
        this.notifier = notifier;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Function: refundManually
     *
     * Implements {@link MembershipRefunds#refundManually}. Validates the data and that the payment is a membership, PagoPlux and non-late
     * one; records with the RLS context of the payment's institution and, after the commit, notifies the institution (a notice failure is
     * logged and does not undo the entry).
     */
    @Override
    public void refundManually(UUID paymentId, long amountCents, String reference, String note, UUID actor) {
        if (amountCents < 1) throw invalid("amountCents");
        String ref = REFERENCE_PREFIX + clean(reference, "reference", REFERENCE_MAX);
        String n = clean(note, "note", NOTE_MAX);
        PaymentSource src = payments.source(paymentId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!MEMBERSHIP.equals(src.kind()) || !PAGOPLUX.equals(src.provider()) || src.lateCharge()) {
            throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "paymentId").withProperty("reason", "NOT_PAGOPLUX_MEMBERSHIP");
        }
        UUID tenantId = src.tenantId();
        long debited = TenantContext.runAs(tenantId, () -> tx.execute(st -> settle(tenantId, paymentId, amountCents, ref, n, actor)));
        if (debited > 0) {
            try {
                TenantContext.runAs(tenantId, () -> tx.executeWithoutResult(st -> notifier.refund(tenantId, debited)));
            } catch (RuntimeException e) {
                log.warn("Aviso del reembolso manual no enviado a la institución {} ({})", tenantId, e.getClass().getSimpleName());
            }
        }
    }

    /**
     * Function: settle
     *
     * Inside the transaction: returns what was debited now (0 if the reference was already recorded for this payment with the same amount).
     * The same reference with another amount, or for another payment, is 409 {@code REFERENCE_TAKEN}: it is not a repeat and nothing is
     * recorded.
     */
    private long settle(UUID tenantId, UUID paymentId, long amountCents, String ref, String note, UUID actor) {
        payments.lockPayment(paymentId);
        Optional<LedgerStore.Referenced> previous = ledger.ofReference(LedgerService.REFUND, ref);
        if (previous.isPresent()) {
            // repeat of the same refund (same payment and amount): already recorded once
            if (previous.get().paymentId().equals(paymentId) && -previous.get().amountCents() == amountCents) return 0;
            throw referenceTaken();
        }
        if (!subs.paymentOwner(paymentId).map(o -> o.consistent(tenantId)).orElse(false)) {
            // like the refund webhook: the payment's institution differs from that of its membership, nothing is recorded
            throw new DomainException(ErrorCode.CONFLICT).withProperty("reason", "TENANT_MISMATCH");
        }
        MembershipPayments.PaymentCharges charges = payments.charges(paymentId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        long remaining = charges.amountCents() - ledger.refundedCents(paymentId);
        if (amountCents > remaining) {
            throw new DomainException(ErrorCode.CONFLICT).withProperty("reason", "EXCEEDS_REFUNDABLE").withProperty("refundableCents", Math.max(remaining, 0));
        }
        long debited = ledger.recordReversal(tenantId, paymentId, LedgerService.REFUND, amountCents, ref, charges, note);
        // with the payment locked and the amount validated, it can only be missing if another transaction took the reference at the same
        // time (ON CONFLICT DO NOTHING)
        if (debited != amountCents) throw referenceTaken();
        payments.markRefundedIfSettled(paymentId);
        audit.recordAudit(actor, AUDIT_ACTION, null, "tenant=" + tenantId + " payment=" + paymentId + " amountCents=" + debited);
        log.info("Reembolso manual de {} centavos del pago PagoPlux {} (institución {}) asentado por {}", debited, paymentId, tenantId, actor);
        return debited;
    }

    /**
     * Function: referenceTaken
     *
     * The reference already belongs to another payment or amount: 409 without repeating it in the response (a person writes it; it is never
     * returned).
     */
    private static DomainException referenceTaken() {
        return new DomainException(ErrorCode.CONFLICT).withProperty("field", "reference").withProperty("reason", "REFERENCE_TAKEN");
    }

    /**
     * Function: clean
     *
     * Required text of 1 to {@code max} characters, without control or direction characters (like the withdrawal notes).
     */
    static String clean(String value, String field, int max) {
        String v = value == null ? "" : value.strip();
        if (v.isEmpty() || v.length() > max) throw invalid(field);
        for (int i = 0; i < v.length(); ) {
            int cp = v.codePointAt(i);
            int type = Character.getType(cp);
            if (type == Character.CONTROL || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR
                    || (cp >= 0x202A && cp <= 0x202E) || (cp >= 0x2066 && cp <= 0x2069)) {
                throw invalid(field);
            }
            i += Character.charCount(cp);
        }
        return v;
    }

    private static DomainException invalid(String field) { return new DomainException(ErrorCode.VALIDATION).withProperty("field", field); }
}
