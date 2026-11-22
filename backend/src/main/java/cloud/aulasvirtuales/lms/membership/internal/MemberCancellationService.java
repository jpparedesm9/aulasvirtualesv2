package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.MembershipPayments.LastSale;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: MemberCancellationService
 *
 * The institution cancels a member's charge and can refund their last payment (cancellation spec §4.4). The cancellation follows the common
 * rule ({@link MemberSubscriptionService#requestCancel}, origin ADMIN, with the note and who requested it). The refund is of the entire
 * last charge and comes out of the institution's balance: the gross is debited and the commission is returned to it; the processor fee is
 * not recovered. It is only allowed if that charge is still unrefunded, the period it paid is still running and the total balance
 * (available and held) covers the debit; otherwise, 409 before cancelling anything. PayPal is called outside any transaction; with its
 * response, the entry goes into a transaction with the payment row locked, like billing's refund webhook, and idempotent by the refund id:
 * whether the response or the webhook arrives first, a single entry results. Once the refund is done, access ends immediately.
 */
@Service
public class MemberCancellationService {

    private static final Logger log = LoggerFactory.getLogger(MemberCancellationService.class);
    static final int MAX_NOTE = 500;
    static final String AUDIT_ACTION = "membership.subscription.cancel";
    /**
     * Constant: REFUND_KEY_PREFIX
     *
     * Prefix of the refund's idempotency key in PayPal (with the payment id it fits within its 78 characters).
     */
    static final String REFUND_KEY_PREFIX = "admin-";
    /**
     * Constant: PERIOD_START_TOLERANCE
     *
     * Margin between the charge time and the start of the period it paid (spec §4.4: only the payment of the current period is refunded).
     */
    static final Duration PERIOD_START_TOLERANCE = Duration.ofDays(1);

    /**
     * Enum: RefundOutcome
     *
     * Result of the requested refund: not requested, done, or rejected by PayPal (the cancellation stays done).
     */
    public enum RefundOutcome { NONE, DONE, FAILED }

    /**
     * Enum: RefundBlock
     *
     * Why the last payment cannot be refunded.
     */
    public enum RefundBlock { NO_PAYMENT, PERIOD_ENDED, ALREADY_REFUNDED, INSUFFICIENT_BALANCE }

    /**
     * Class: Preview
     *
     * What the administrator will see before confirming.
     *
     * Parameters:
     *
     *    cancellable      - Is there a cancellation left to request? (false if someone already requested it or it is still awaiting
     *    approval in PayPal).
     *    periodEnd        - End of the paid period.
     *    refundable       - Whether the last payment can be refunded.
     *    refundDebitCents - What would come out of the balance (gross minus returned commission); null if there is no charge.
     *    refundBlocked    - Reason why it cannot be refunded; null if it can.
     */
    public record Preview(boolean cancellable, Instant periodEnd, boolean refundable, Integer refundDebitCents, RefundBlock refundBlocked) { }

    public record Result(MemberSub member, RefundOutcome refund) { }

    /**
     * Class: Assessment
     *
     * Assessment of the refund: the last charge (if any), what remains to be debited and the block (null if allowed). {@code resume}: this
     * endpoint already requested the refund of that payment (mark on the payment) and the member still has access: the work is finished
     * (see {@link #cancel}). It is never deduced from the ledger.
     */
    private record Assessment(LastSale sale, Integer debitCents, RefundBlock block, boolean resume) {
        Assessment(LastSale sale, Integer debitCents, RefundBlock block) { this(sale, debitCents, block, false); }
    }

    private final MemberSubscriptionStore subs;
    private final MemberSubscriptionService lifecycle;
    private final MembershipPayments payments;
    private final LedgerService ledger;
    private final PayPalGateway paypal;
    private final MembershipNotifier notifier;
    private final PlatformSettings audit;
    private final TransactionTemplate tx;

    MemberCancellationService(MemberSubscriptionStore subs, MemberSubscriptionService lifecycle, MembershipPayments payments, LedgerService ledger,
                              PayPalGateway paypal, MembershipNotifier notifier, PlatformSettings audit, PlatformTransactionManager txManager) {
        this.subs = subs; this.lifecycle = lifecycle; this.payments = payments; this.ledger = ledger; this.paypal = paypal;
        this.notifier = notifier; this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Function: preview
     *
     * Preview of the member's cancellation. 404 if they have no open subscription.
     */
    public Preview preview(UUID tenantId, UUID userId) {
        List<MemberSub> open = open(tenantId, userId);
        MemberSub s = paid(open);
        Assessment a = assess(s);
        boolean cancellable = open.stream().anyMatch(o -> o.status() != SubscriptionStatus.PENDING && !MemberSubscriptionService.cancelRequested(o));
        return new Preview(cancellable, s.currentPeriodEnd(), a.block() == null, a.debitCents(), a.block());
    }

    /**
     * Cancels the member's charge (origin ADMIN) and, if requested and allowed, refunds their last payment. Repeating it does not request
     * the cancellation again. 404 without an open subscription; 409 BILLING_STATE if the open one is still awaiting approval in PayPal
     * (nothing is charged yet); 409 MEMBERSHIP_REFUND_NOT_ALLOWED ({@code reason} property) if the requested refund is not allowed, without
     * cancelling anything; 422 if the note exceeds {@value #MAX_NOTE} characters. If PayPal rejects the refund, the cancellation stays done
     * and the result is FAILED.
     *
     * Resume: the payment is marked ({@link MembershipPayments#markAdminRefundRequested}) before requesting the refund from PayPal with the
     * key {@code "admin-" + payment}. If an earlier request marked it and the member still has access, the work is finished: with the
     * entire refund already in the ledger (recorded by the webhook) PayPal is not called; otherwise, the same key is resent (PayPal returns
     * the same refund or rejects it because the sale is already fully refunded: it never refunds another remainder) and it is recorded.
     * Without the mark, a payment with any REFUND or REVERSAL gives 409 ALREADY_REFUNDED and PayPal is never called.
     *
     * Parameters:
     *
     *    tenantId          - Member's institution.
     *    userId            - Member whose charge is cut off.
     *    refundLastPayment - Whether their last payment is also refunded.
     *    note              - Administrator's note, trimmed; blank counts as absent.
     *    actor             - Administrator who requests it; goes into the audit.
     *
     * Returns:
     *
     *    The member after the cancellation and the outcome of the refund ({@code NONE}, {@code DONE} or {@code FAILED}).
     *
     * Throws:
     *
     *    DomainException - 404 without an open subscription; 409 {@code BILLING_STATE}; 409 {@code MEMBERSHIP_REFUND_NOT_ALLOWED}; 422 if
     *    the note is too long.
     */
    public Result cancel(UUID tenantId, UUID userId, boolean refundLastPayment, String note, UUID actor) {
        String n = note(note);
        List<MemberSub> open = open(tenantId, userId);
        if (open.get(0).status() == SubscriptionStatus.PENDING) throw new DomainException(ErrorCode.BILLING_STATE);
        MemberSub s = paid(open);
        Assessment a = refundLastPayment ? assess(s) : null;
        if (a != null && a.block() != null) throw refundNotAllowed(a.block());
        // with «keep» there are two charges to cut: the cancelled one (already marked) and its successor (closed if it has not charged yet)
        boolean wrote = false;
        MemberSub cur = s;
        for (MemberSub o : open) {
            MemberSub r = stop(o, actor, n);
            wrote |= !MemberSubscriptionService.cancelRequested(o) && r.cancellation() != null && r.cancellation().origin() == CancelOrigin.ADMIN;
            if (o.id().equals(s.id())) cur = r;
        }
        String detail = "tenant=" + tenantId + " member=" + userId + " subscription=" + s.id();

        if (a == null) return done(cur, wrote, RefundOutcome.NONE, 0, actor, detail + " refund=NONE note=" + n);
        LastSale sale = a.sale();
        String saleDetail = " payment=" + sale.paymentId() + " debitCents=" + a.debitCents() + (a.resume() ? " resumed=true" : "");
        PayPalGateway.RefundResult r = null;
        if (!a.resume() || !fullyRefunded(sale)) {
            if (!a.resume()) payments.markAdminRefundRequested(sale.paymentId());
            r = refundAtPayPal(sale);
            // with the mark, a rejection can be «already fully refunded»: it only counts if the ledger already has the entire refund
            if (r == null && !(a.resume() && fullyRefunded(sale))) {
                return done(cur, wrote, RefundOutcome.FAILED, 0, actor, detail + " refund=FAILED" + saleDetail + " note=" + n);
            }
        }
        String auditDetail = detail + " refund=DONE" + saleDetail + (r == null ? "" : " paypalRefund=" + r.refundId()) + " note=" + n;
        cur = finishRefund(cur, sale, r, actor, auditDetail);
        notifier.cancelledByAdmin(cur, r == null ? sale.amountCents() : refundedCents(r, sale));
        return new Result(cur, RefundOutcome.DONE);
    }

    /**
     * Function: fullyRefunded
     *
     * Does the ledger already have the payment fully refunded (REFUND and REVERSAL)?
     */
    private boolean fullyRefunded(LastSale sale) { return ledger.refundedCents(sale.paymentId()) >= sale.amountCents(); }

    /**
     * Function: done
     *
     * Without a refund done: audit (no transaction to share) and notice.
     */
    private Result done(MemberSub cur, boolean wrote, RefundOutcome outcome, long refunded, UUID actor, String detail) {
        audit.recordAudit(actor, AUDIT_ACTION, null, detail);
        // expired on the spot (PayPal was not charging it): the member already received the expiry notice
        if (wrote && cur.status().open()) notifier.cancelledByAdmin(cur, refunded);
        return new Result(cur, outcome);
    }

    private static DomainException refundNotAllowed(RefundBlock block) {
        return new DomainException(ErrorCode.MEMBERSHIP_REFUND_NOT_ALLOWED).withProperty("reason", block.name());
    }

    /**
     * Function: finishRefund
     *
     * PayPal already refunded: entry (if there is a PayPal response; {@code r} null: the webhook already recorded it), closing the access
     * and the audit in one transaction ({@link #settleRefund}). If that transaction fails, access is closed anyway in another one and the
     * audit is attempted separately (its failure is logged as an error, never gives 500): the refund webhook will record the ledger. Only
     * if access cannot be closed either is it rethrown (500): repeating the POST finishes it ({@link #cancel}, resume).
     */
    private MemberSub finishRefund(MemberSub cur, LastSale sale, PayPalGateway.RefundResult r, UUID actor, String auditDetail) {
        try {
            return settleRefund(cur, sale, r, () -> audit.recordAudit(actor, AUDIT_ACTION, null, auditDetail));
        } catch (RuntimeException e) {
            log.error("Reembolso {} del pago {} hecho en PayPal pero sin asentar ({}); se cierra el acceso, el webhook lo asentará",
                    r == null ? "-" : r.refundId(), sale.paymentId(), e.getClass().getSimpleName(), e);
        }
        MemberSub ended = TenantContext.runAs(cur.tenantId(), () -> tx.execute(st -> lifecycle.endNowAfterRefund(cur)));
        try {
            audit.recordAudit(actor, AUDIT_ACTION, null, auditDetail + " ledger=pending");
        } catch (RuntimeException e) {
            log.error("Auditoría no escrita: {} {} ledger=pending ({})", AUDIT_ACTION, auditDetail, e.getClass().getSimpleName());
        }
        return ended;
    }

    /**
     * Function: refundAtPayPal
     *
     * Refund of the last payment in PayPal (outside any transaction); {@code null} if PayPal did not do it.
     */
    private PayPalGateway.RefundResult refundAtPayPal(LastSale sale) {
        try {
            return paypal.refundSale(sale.paypalSaleId(), REFUND_KEY_PREFIX + sale.paymentId());
        } catch (RuntimeException e) {
            log.warn("Reembolso del pago {} no hecho en PayPal ({}); la baja sigue hecha", sale.paymentId(), e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * Function: settleRefund
     *
     * Entry of the refund that PayPal already made, in a transaction with the payment row locked (like billing's webhook): the debit and
     * the returned commission (without a PayPal response, {@code refund} null, nothing is recorded: the webhook already recorded it),
     * idempotent by the refund id ({@link MemberSubscriptionService#recordReversal}: if its webhook arrived first, nothing more is
     * recorded); the payment moves to REFUNDED if it ended up fully refunded, the subscription expires on the spot and {@code inSameTx}
     * (the audit) goes into the same transaction.
     */
    MemberSub settleRefund(MemberSub s, LastSale sale, PayPalGateway.RefundResult refund, Runnable inSameTx) {
        return TenantContext.runAs(s.tenantId(), () -> tx.execute(st -> {
            payments.lockPayment(sale.paymentId());
            if (refund != null) {
                String ref = refund.refundId() == null || refund.refundId().isBlank() ? REFUND_KEY_PREFIX + sale.paymentId() : refund.refundId();
                String note = lifecycle.recordReversal(new PayPalSubscriptionHandler.Reversal(sale.paymentId(), s.tenantId(), LedgerService.REFUND,
                        refundedCents(refund, sale), ref));
                if (note != null) log.warn("Reembolso {} del pago {}: {}", ref, sale.paymentId(), note);
            }
            payments.markRefundedIfSettled(sale.paymentId());
            MemberSub ended = lifecycle.endNowAfterRefund(s);
            inSameTx.run();
            return ended;
        }));
    }

    /**
     * Function: refundedCents
     *
     * What PayPal says it refunded, limited to the charge; if it does not say (or it is not valid), the entire charge (like the webhook).
     */
    private static long refundedCents(PayPalGateway.RefundResult r, LastSale sale) {
        return r.amountCents() > 0 && r.amountCents() <= sale.amountCents() ? r.amountCents() : sale.amountCents();
    }

    /**
     * Function: assess
     *
     * Can the last payment be refunded? It requires a (non-late) charge of this institution without any refund or reversal, with the period
     * it paid still running and a total balance that covers the debit. «The period it paid» is checked on the sale, not only on the row: if
     * the sale of the current period has not arrived yet (delayed webhook) and a sweep already moved the period, the last payment is that
     * of the previous period and it is blocked with PERIOD_ENDED.
     */
    private Assessment assess(MemberSub s) {
        Optional<LastSale> last = payments.lastSale(s.id())
                .filter(p -> !p.lateCharge() && p.paypalSaleId() != null)
                .filter(p -> subs.paymentOwner(p.paymentId()).map(o -> o.consistent(s.tenantId())).orElse(false));
        if (last.isEmpty()) return new Assessment(null, null, RefundBlock.NO_PAYMENT);
        LastSale sale = last.get();
        int debit = sale.amountCents() - sale.commissionCents();
        boolean inForce = (s.status() == SubscriptionStatus.ACTIVE || s.status() == SubscriptionStatus.PAST_DUE)
                && s.currentPeriodEnd() != null && s.currentPeriodEnd().isAfter(Instant.now());
        long refunded = ledger.refundedCents(sale.paymentId());
        // this endpoint already requested it and the member still has access: finishing is offered, with what remains to be debited (0 if
        // already recorded)
        if (sale.adminRefundRequestedAt() != null && inForce) return new Assessment(sale, remainingDebit(sale, refunded), null, true);
        if (!"COMPLETED".equals(sale.status()) || refunded != 0) return new Assessment(sale, debit, RefundBlock.ALREADY_REFUNDED);
        if (!inForce || !paidCurrentPeriod(s, sale)) return new Assessment(sale, debit, RefundBlock.PERIOD_ENDED);
        LedgerBalance b = ledger.balance(s.tenantId());
        if (b.availableCents() + b.pendingCents() < debit) return new Assessment(sale, debit, RefundBlock.INSUFFICIENT_BALANCE);
        return new Assessment(sale, debit, null);
    }

    /**
     * Function: paidCurrentPeriod
     *
     * Did the sale pay the current period? Charged from its start, with {@link #PERIOD_START_TOLERANCE} of margin (PayPal charges a little
     * before or after the start we store). Without a known start it cannot be asserted: no.
     */
    private static boolean paidCurrentPeriod(MemberSub s, LastSale sale) {
        return s.currentPeriodStart() != null && sale.paidAt() != null && !sale.paidAt().isBefore(s.currentPeriodStart().minus(PERIOD_START_TOLERANCE));
    }

    /**
     * Function: remainingDebit
     *
     * What would still come out of the balance: the gross that remains to be refunded minus the commission that remains to be returned
     * (like {@link LedgerService#recordReversal}).
     */
    private static int remainingDebit(LastSale sale, long refunded) {
        long left = Math.max(0, sale.amountCents() - refunded);
        MembershipPayments.PaymentCharges charges = new MembershipPayments.PaymentCharges(sale.amountCents(), sale.commissionCents());
        long commissionLeft = sale.commissionCents() - LedgerService.commissionShare(charges, Math.min(refunded, sale.amountCents()));
        return (int) Math.max(0, left - commissionLeft);
    }

    /**
     * Function: open
     *
     * The member's open ones, oldest first (with «keep», the cancelled one and its successor). 404 if they have none.
     */
    private List<MemberSub> open(UUID tenantId, UUID userId) {
        List<MemberSub> open = subs.openAllOf(tenantId, userId);
        if (open.isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
        return open;
    }

    /**
     * Function: paid
     *
     * The one that was really paid, to which the refund refers and whose period is shown: the most recent with a (non-late) charge; with
     * none, the oldest. A successor that has not charged yet is never it.
     */
    private MemberSub paid(List<MemberSub> open) {
        for (int i = open.size() - 1; i >= 0; i--) {
            MemberSub o = open.get(i);
            if (o.status() != SubscriptionStatus.PENDING && payments.lastSale(o.id()).filter(p -> !p.lateCharge()).isPresent()) return o;
        }
        return open.get(0);
    }

    /**
     * Function: stop
     *
     * Cuts off the charge of an open one (origin ADMIN): {@link MemberSubscriptionService#requestCancel}; a successor that never charged is
     * closed when PayPal confirms it. A successor awaiting approval in PayPal is retired like an abandoned checkout (if PayPal already
     * approved it, it is reconciled and its cancellation is requested).
     */
    private MemberSub stop(MemberSub o, UUID actor, String note) {
        MemberSub cur = o;
        if (cur.succeedsId() != null && cur.status() == SubscriptionStatus.PENDING) {
            try {
                cur = lifecycle.abandonPending(cur);
            } catch (DomainException e) {   // PayPal does not let it be read: never 502; the sweep retires it (it does not charge unapproved)
                if (!MemberSubscriptionService.paypalUnavailable(e)) throw e;
                log.warn("Baja por la institución: no se pudo retirar la sucesora {} ({})", cur.id(), e.getClass().getSimpleName());
                return cur;
            }
            if (!cur.status().open() || cur.status() == SubscriptionStatus.PENDING) return cur;
        }
        return lifecycle.requestCancel(cur, CancelOrigin.ADMIN, CancelReason.NONE, actor, note);
    }

    /**
     * Function: note
     *
     * Administrator's note: trimmed text; blank counts as absent; more than {@value #MAX_NOTE} characters, 422.
     */
    static String note(String note) {
        if (note == null || note.isBlank()) return null;
        String n = note.strip();
        if (n.length() > MAX_NOTE) throw new DomainException(ErrorCode.VALIDATION, "note");
        return n;
    }
}
