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
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * La institución cancela el cobro de un miembro y puede reembolsar su último pago (spec cancelación §4.4). La baja sigue la regla
 * común ({@link MemberSubscriptionService#requestCancel}, origen ADMIN, con la nota y quién la pidió). El reembolso es del último cobro
 * entero y sale del saldo de la institución: se debita el bruto y se le devuelve la comisión; la tarifa del procesador no se recupera.
 * Solo se permite si ese cobro sigue sin reembolsar, el periodo que pagó sigue en curso y el saldo total (disponible y retenido) cubre
 * el débito; si no, 409 antes de cancelar nada. PayPal se llama fuera de toda transacción; con su respuesta, el asiento entra en una
 * transacción con la fila del pago bloqueada, como el webhook de reembolso de billing, e idempotente por el id del reembolso: llegue
 * antes la respuesta o el webhook, queda un solo asiento. Con el reembolso hecho el acceso termina en el acto.
 */
@Service
public class MemberCancellationService {

    private static final Logger log = LoggerFactory.getLogger(MemberCancellationService.class);
    static final int MAX_NOTE = 500;
    static final String AUDIT_ACTION = "membership.subscription.cancel";
    /** Prefijo de la clave de idempotencia del reembolso en PayPal (con el id del pago cabe en sus 78 caracteres). */
    static final String REFUND_KEY_PREFIX = "admin-";

    /** Resultado del reembolso pedido: no se pidió, hecho, o PayPal lo rechazó (la baja sigue hecha). */
    public enum RefundOutcome { NONE, DONE, FAILED }

    /** Por qué no se puede reembolsar el último pago. */
    public enum RefundBlock { NO_PAYMENT, PERIOD_ENDED, ALREADY_REFUNDED, INSUFFICIENT_BALANCE }

    /**
     * Lo que verá el administrador antes de confirmar.
     *
     * @param cancellable      ¿queda una baja por pedir? (falso si ya la pidió alguien o aún espera la aprobación en PayPal)
     * @param refundDebitCents lo que saldría del saldo (bruto menos comisión devuelta); nulo si no hay cobro
     * @param refundBlocked    motivo por el que no se puede reembolsar; nulo si se puede
     */
    public record Preview(boolean cancellable, Instant periodEnd, boolean refundable, Integer refundDebitCents, RefundBlock refundBlocked) { }

    public record Result(MemberSub member, RefundOutcome refund) { }

    /**
     * Evaluación del reembolso: el último cobro (si lo hay), su débito y el bloqueo (nulo si se permite). {@code resumable}: el cobro ya
     * está reembolsado entero y la suscripción sigue vigente; puede ser el reembolso de una petición anterior de este endpoint que no
     * llegó a cerrar el acceso (lo decide PayPal con la clave de este endpoint, ver {@link #cancel}).
     */
    private record Assessment(LastSale sale, Integer debitCents, RefundBlock block, boolean resumable) {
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

    /** Vista previa de la baja del miembro. 404 si no tiene suscripción abierta. */
    public Preview preview(UUID tenantId, UUID userId) {
        MemberSub s = open(tenantId, userId);
        Assessment a = assess(s);
        boolean cancellable = s.status() != SubscriptionStatus.PENDING && !MemberSubscriptionService.cancelRequested(s);
        return new Preview(cancellable, s.currentPeriodEnd(), a.block() == null, a.debitCents(), a.block());
    }

    /**
     * Cancela el cobro del miembro (origen ADMIN) y, si se pide y se permite, reembolsa su último pago. Repetirla no vuelve a pedir la
     * baja. 404 sin suscripción abierta; 409 BILLING_STATE si la abierta aún espera la aprobación en PayPal (no se cobra nada todavía);
     * 409 MEMBERSHIP_REFUND_NOT_ALLOWED (propiedad {@code reason}) si el reembolso pedido no se permite, sin cancelar nada; 422 si la
     * nota pasa de {@value #MAX_NOTE} caracteres. Si PayPal rechaza el reembolso, la baja queda hecha y el resultado es FAILED.
     *
     * <p>Reanudar: si el último cobro ya está reembolsado entero y la suscripción sigue vigente, una petición anterior pudo reembolsarlo
     * sin llegar a cerrar el acceso. Se pide otra vez a PayPal con la clave de este endpoint ANTES de cancelar nada: si el reembolso es
     * el nuestro, PayPal devuelve el mismo (no se mueve dinero) y se termina el trabajo; si lo hizo otro, PayPal rechaza el segundo
     * (la venta ya está reembolsada entera) y la respuesta es 409 ALREADY_REFUNDED. Un cobro reembolsado en parte nunca se consulta:
     * PayPal reembolsaría el resto.
     */
    public Result cancel(UUID tenantId, UUID userId, boolean refundLastPayment, String note, UUID actor) {
        String n = note(note);
        MemberSub s = open(tenantId, userId);
        if (s.status() == SubscriptionStatus.PENDING) throw new DomainException(ErrorCode.BILLING_STATE);
        Assessment a = refundLastPayment ? assess(s) : null;
        PayPalGateway.RefundResult resumed = null;
        if (a != null && a.block() != null) {
            if (a.resumable()) resumed = resumeOwnRefund(a.sale());
            if (resumed == null) throw refundNotAllowed(a.block());
        }
        boolean requestedBefore = MemberSubscriptionService.cancelRequested(s);
        MemberSub cur = lifecycle.requestCancel(s, CancelOrigin.ADMIN, CancelReason.NONE, actor, n);
        boolean wrote = !requestedBefore && cur.cancellation() != null && cur.cancellation().origin() == CancelOrigin.ADMIN;
        String detail = "tenant=" + tenantId + " member=" + userId + " subscription=" + s.id();

        if (a == null) return done(cur, wrote, RefundOutcome.NONE, 0, actor, detail + " refund=NONE note=" + n);
        PayPalGateway.RefundResult r = resumed != null ? resumed : refundAtPayPal(a.sale());
        String sale = " payment=" + a.sale().paymentId() + " debitCents=" + a.debitCents();
        if (r == null) return done(cur, wrote, RefundOutcome.FAILED, 0, actor, detail + " refund=FAILED" + sale + " note=" + n);
        String auditDetail = detail + " refund=DONE" + sale + " paypalRefund=" + r.refundId() + (resumed != null ? " resumed=true" : "") + " note=" + n;
        cur = finishRefund(cur, a.sale(), r, actor, auditDetail);
        notifier.cancelledByAdmin(cur, refundedCents(r, a.sale()));
        return new Result(cur, RefundOutcome.DONE);
    }

    /** Sin reembolso hecho: auditoría (sin transacción que compartir) y aviso. */
    private Result done(MemberSub cur, boolean wrote, RefundOutcome outcome, long refunded, UUID actor, String detail) {
        audit.recordAudit(actor, AUDIT_ACTION, null, detail);
        // vencida en el acto (no la cobraba PayPal): el miembro ya recibió el aviso de vencimiento
        if (wrote && cur.status().open()) notifier.cancelledByAdmin(cur, refunded);
        return new Result(cur, outcome);
    }

    private static DomainException refundNotAllowed(RefundBlock block) {
        return new DomainException(ErrorCode.MEMBERSHIP_REFUND_NOT_ALLOWED).withProperty("reason", block.name());
    }

    /**
     * Reembolso entero ya en el libro mayor: se pregunta a PayPal con la clave de este endpoint (fuera de toda transacción). Solo
     * devuelve el reembolso si es el que hizo este endpoint; un rechazo (lo hizo otro) da {@code null}. Una caída de PayPal se relanza
     * (502, sin cancelar nada): no se puede saber de quién es.
     */
    private PayPalGateway.RefundResult resumeOwnRefund(LastSale sale) {
        try {
            return paypal.refundSale(sale.paypalSaleId(), REFUND_KEY_PREFIX + sale.paymentId());
        } catch (RuntimeException e) {
            if (PayPalGateway.outage(e)) throw e;
            return null;
        }
    }

    /**
     * PayPal ya reembolsó: asiento, cierre del acceso y auditoría en una transacción ({@link #settleRefund}). Si esa transacción falla,
     * el acceso se cierra igual en otra y la auditoría se intenta aparte (un fallo suyo se registra como error, nunca da 500): el
     * webhook del reembolso asentará el libro mayor. Solo si tampoco se puede cerrar el acceso se relanza (500): repetir el POST lo
     * termina ({@link #cancel}, reanudar).
     */
    private MemberSub finishRefund(MemberSub cur, LastSale sale, PayPalGateway.RefundResult r, UUID actor, String auditDetail) {
        try {
            return settleRefund(cur, sale, r, () -> audit.recordAudit(actor, AUDIT_ACTION, null, auditDetail));
        } catch (RuntimeException e) {
            log.error("Reembolso {} del pago {} hecho en PayPal pero sin asentar ({}); se cierra el acceso, el webhook lo asentará",
                    r.refundId(), sale.paymentId(), e.getClass().getSimpleName(), e);
        }
        MemberSub ended = TenantContext.runAs(cur.tenantId(), () -> tx.execute(st -> lifecycle.endNowAfterRefund(cur)));
        try {
            audit.recordAudit(actor, AUDIT_ACTION, null, auditDetail + " ledger=pending");
        } catch (RuntimeException e) {
            log.error("Auditoría no escrita: {} {} ledger=pending ({})", AUDIT_ACTION, auditDetail, e.getClass().getSimpleName());
        }
        return ended;
    }

    /** Reembolso del último pago en PayPal (fuera de toda transacción); {@code null} si PayPal no lo hizo. */
    private PayPalGateway.RefundResult refundAtPayPal(LastSale sale) {
        try {
            return paypal.refundSale(sale.paypalSaleId(), REFUND_KEY_PREFIX + sale.paymentId());
        } catch (RuntimeException e) {
            log.warn("Reembolso del pago {} no hecho en PayPal ({}); la baja sigue hecha", sale.paymentId(), e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * Asiento del reembolso que PayPal ya hizo, en una transacción con la fila del pago bloqueada (como el webhook de billing): el
     * débito y la comisión devuelta, idempotentes por el id del reembolso ({@link MemberSubscriptionService#recordReversal}: si su
     * webhook llegó antes, no se asienta nada más); el pago pasa a REFUNDED si quedó reembolsado entero, la suscripción vence en el acto y
     * {@code inSameTx} (la auditoría) entra en la misma transacción.
     */
    MemberSub settleRefund(MemberSub s, LastSale sale, PayPalGateway.RefundResult refund, Runnable inSameTx) {
        String ref = refund.refundId() == null || refund.refundId().isBlank() ? REFUND_KEY_PREFIX + sale.paymentId() : refund.refundId();
        long amount = refundedCents(refund, sale);
        return TenantContext.runAs(s.tenantId(), () -> tx.execute(st -> {
            payments.lockPayment(sale.paymentId());
            String note = lifecycle.recordReversal(new PayPalSubscriptionHandler.Reversal(sale.paymentId(), s.tenantId(), LedgerService.REFUND, amount, ref));
            if (note != null) log.warn("Reembolso {} del pago {}: {}", ref, sale.paymentId(), note);
            payments.markRefundedIfSettled(sale.paymentId());
            MemberSub ended = lifecycle.endNowAfterRefund(s);
            inSameTx.run();
            return ended;
        }));
    }

    /** Lo que PayPal dice haber reembolsado, limitado al cobro; si no lo dice (o no es válido), el cobro entero (como el webhook). */
    private static long refundedCents(PayPalGateway.RefundResult r, LastSale sale) {
        return r.amountCents() > 0 && r.amountCents() <= sale.amountCents() ? r.amountCents() : sale.amountCents();
    }

    /**
     * ¿Se puede reembolsar el último pago? Hace falta un cobro (no tardío) de esta institución sin ningún reembolso ni reversión,
     * con el periodo que pagó aún en curso y un saldo total que cubra el débito.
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
        if (!"COMPLETED".equals(sale.status()) || refunded != 0) {
            return new Assessment(sale, debit, RefundBlock.ALREADY_REFUNDED, inForce && refunded >= sale.amountCents());
        }
        if (!inForce) return new Assessment(sale, debit, RefundBlock.PERIOD_ENDED);
        LedgerBalance b = ledger.balance(s.tenantId());
        if (b.availableCents() + b.pendingCents() < debit) return new Assessment(sale, debit, RefundBlock.INSUFFICIENT_BALANCE);
        return new Assessment(sale, debit, null);
    }

    private MemberSub open(UUID tenantId, UUID userId) {
        return subs.openOf(tenantId, userId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /** Nota del administrador: un texto recortado; en blanco cuenta como ausente; más de {@value #MAX_NOTE} caracteres, 422. */
    static String note(String note) {
        if (note == null || note.isBlank()) return null;
        String n = note.strip();
        if (n.length() > MAX_NOTE) throw new DomainException(ErrorCode.VALIDATION, "note");
        return n;
    }
}
