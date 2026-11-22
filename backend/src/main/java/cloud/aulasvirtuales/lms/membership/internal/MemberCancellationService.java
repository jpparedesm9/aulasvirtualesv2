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
    /**
     * Constant: REFUND_KEY_PREFIX
     *
     * Prefijo de la clave de idempotencia del reembolso en PayPal (con el id del pago cabe en sus 78 caracteres).
     */
    static final String REFUND_KEY_PREFIX = "admin-";
    /**
     * Constant: PERIOD_START_TOLERANCE
     *
     * Margen entre la hora del cobro y el inicio del periodo que pagó (spec §4.4: solo el pago del periodo en curso se reembolsa).
     */
    static final Duration PERIOD_START_TOLERANCE = Duration.ofDays(1);

    /**
     * Enum: RefundOutcome
     *
     * Resultado del reembolso pedido: no se pidió, hecho, o PayPal lo rechazó (la baja sigue hecha).
     */
    public enum RefundOutcome { NONE, DONE, FAILED }

    /**
     * Enum: RefundBlock
     *
     * Por qué no se puede reembolsar el último pago.
     */
    public enum RefundBlock { NO_PAYMENT, PERIOD_ENDED, ALREADY_REFUNDED, INSUFFICIENT_BALANCE }

    /**
     * Class: Preview
     *
     * Lo que verá el administrador antes de confirmar.
     *
     * Parameters:
     *
     *    cancellable      - ¿Queda una baja por pedir? (falso si ya la pidió alguien o aún espera la aprobación en PayPal).
     *    periodEnd        - Fin del periodo pagado.
     *    refundable       - Si el último pago se puede reembolsar.
     *    refundDebitCents - Lo que saldría del saldo (bruto menos comisión devuelta); nulo si no hay cobro.
     *    refundBlocked    - Motivo por el que no se puede reembolsar; nulo si se puede.
     */
    public record Preview(boolean cancellable, Instant periodEnd, boolean refundable, Integer refundDebitCents, RefundBlock refundBlocked) { }

    public record Result(MemberSub member, RefundOutcome refund) { }

    /**
     * Class: Assessment
     *
     * Evaluación del reembolso: el último cobro (si lo hay), lo que falta debitar y el bloqueo (nulo si se permite). {@code resume}: este
     * endpoint ya pidió el reembolso de ese pago (marca en el pago) y el miembro sigue con acceso: se termina el trabajo (ver
     * {@link #cancel}). Nunca se deduce del libro mayor.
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
     * Vista previa de la baja del miembro. 404 si no tiene suscripción abierta.
     */
    public Preview preview(UUID tenantId, UUID userId) {
        List<MemberSub> open = open(tenantId, userId);
        MemberSub s = paid(open);
        Assessment a = assess(s);
        boolean cancellable = open.stream().anyMatch(o -> o.status() != SubscriptionStatus.PENDING && !MemberSubscriptionService.cancelRequested(o));
        return new Preview(cancellable, s.currentPeriodEnd(), a.block() == null, a.debitCents(), a.block());
    }

    /**
     * Cancela el cobro del miembro (origen ADMIN) y, si se pide y se permite, reembolsa su último pago. Repetirla no vuelve a pedir la
     * baja. 404 sin suscripción abierta; 409 BILLING_STATE si la abierta aún espera la aprobación en PayPal (no se cobra nada todavía);
     * 409 MEMBERSHIP_REFUND_NOT_ALLOWED (propiedad {@code reason}) si el reembolso pedido no se permite, sin cancelar nada; 422 si la
     * nota pasa de {@value #MAX_NOTE} caracteres. Si PayPal rechaza el reembolso, la baja queda hecha y el resultado es FAILED.
     *
     * Reanudar: el pago se marca ({@link MembershipPayments#markAdminRefundRequested}) antes de pedir el reembolso a PayPal con la
     * clave {@code "admin-" + pago}. Si una petición anterior lo marcó y el miembro sigue con acceso, se termina el trabajo: con el
     * reembolso entero ya en el libro mayor (lo asentó el webhook) no se llama a PayPal; si no, se reenvía la misma clave (PayPal
     * devuelve el mismo reembolso o lo rechaza porque la venta ya está reembolsada entera: nunca reembolsa otro resto) y se asienta.
     * Sin la marca, un pago con cualquier REFUND o REVERSAL da 409 ALREADY_REFUNDED y PayPal no se llama nunca.
     *
     * Parameters:
     *
     *    tenantId          - Institución del miembro.
     *    userId            - Miembro cuyo cobro se corta.
     *    refundLastPayment - Si además se reembolsa su último pago.
     *    note              - Nota del administrador, recortada; en blanco cuenta como ausente.
     *    actor             - Administrador que lo pide; queda en la auditoría.
     *
     * Returns:
     *
     *    El miembro tras la baja y el desenlace del reembolso ({@code NONE}, {@code DONE} o {@code FAILED}).
     *
     * Throws:
     *
     *    DomainException - 404 sin suscripción abierta; 409 {@code BILLING_STATE}; 409 {@code MEMBERSHIP_REFUND_NOT_ALLOWED}; 422 si la
     *    nota es demasiado larga.
     */
    public Result cancel(UUID tenantId, UUID userId, boolean refundLastPayment, String note, UUID actor) {
        String n = note(note);
        List<MemberSub> open = open(tenantId, userId);
        if (open.get(0).status() == SubscriptionStatus.PENDING) throw new DomainException(ErrorCode.BILLING_STATE);
        MemberSub s = paid(open);
        Assessment a = refundLastPayment ? assess(s) : null;
        if (a != null && a.block() != null) throw refundNotAllowed(a.block());
        // con «mantener» hay dos cobros que cortar: la cancelada (ya marcada) y su sucesora (se cierra si aún no cobró)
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
            // con la marca, un rechazo puede ser «ya reembolsada entera»: solo vale si el libro mayor ya tiene el reembolso entero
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
     * ¿El libro mayor ya tiene el pago reembolsado entero (REFUND y REVERSAL)?
     */
    private boolean fullyRefunded(LastSale sale) { return ledger.refundedCents(sale.paymentId()) >= sale.amountCents(); }

    /**
     * Function: done
     *
     * Sin reembolso hecho: auditoría (sin transacción que compartir) y aviso.
     */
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
     * Function: finishRefund
     *
     * PayPal ya reembolsó: asiento (si hay respuesta de PayPal; {@code r} nulo: el webhook ya lo asentó), cierre del acceso y auditoría
     * en una transacción ({@link #settleRefund}). Si esa transacción falla,
     * el acceso se cierra igual en otra y la auditoría se intenta aparte (un fallo suyo se registra como error, nunca da 500): el
     * webhook del reembolso asentará el libro mayor. Solo si tampoco se puede cerrar el acceso se relanza (500): repetir el POST lo
     * termina ({@link #cancel}, reanudar).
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
     * Reembolso del último pago en PayPal (fuera de toda transacción); {@code null} si PayPal no lo hizo.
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
     * Asiento del reembolso que PayPal ya hizo, en una transacción con la fila del pago bloqueada (como el webhook de billing): el
     * débito y la comisión devuelta (sin respuesta de PayPal, {@code refund} nulo, no se asienta nada: ya lo asentó el webhook), idempotentes por el id del reembolso ({@link MemberSubscriptionService#recordReversal}: si su
     * webhook llegó antes, no se asienta nada más); el pago pasa a REFUNDED si quedó reembolsado entero, la suscripción vence en el acto y
     * {@code inSameTx} (la auditoría) entra en la misma transacción.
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
     * Lo que PayPal dice haber reembolsado, limitado al cobro; si no lo dice (o no es válido), el cobro entero (como el webhook).
     */
    private static long refundedCents(PayPalGateway.RefundResult r, LastSale sale) {
        return r.amountCents() > 0 && r.amountCents() <= sale.amountCents() ? r.amountCents() : sale.amountCents();
    }

    /**
     * Function: assess
     *
     * ¿Se puede reembolsar el último pago? Hace falta un cobro (no tardío) de esta institución sin ningún reembolso ni reversión,
     * con el periodo que pagó aún en curso y un saldo total que cubra el débito. «El periodo que pagó» se comprueba en la venta, no solo en
     * la fila: si la venta del periodo en curso aún no llegó (webhook retrasado) y un repaso ya movió el periodo, el último pago es el del
     * periodo anterior y se bloquea con PERIOD_ENDED.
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
        // este endpoint ya lo pidió y el miembro sigue con acceso: se ofrece terminar, con lo que aún falta debitar (0 si ya se asentó)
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
     * ¿La venta pagó el periodo en curso? Cobrada a partir de su inicio, con {@link #PERIOD_START_TOLERANCE} de margen (PayPal cobra un
     * poco antes o después del inicio que guardamos). Sin inicio conocido no se puede afirmar: no.
     */
    private static boolean paidCurrentPeriod(MemberSub s, LastSale sale) {
        return s.currentPeriodStart() != null && sale.paidAt() != null && !sale.paidAt().isBefore(s.currentPeriodStart().minus(PERIOD_START_TOLERANCE));
    }

    /**
     * Function: remainingDebit
     *
     * Lo que aún saldría del saldo: el bruto que falta reembolsar menos la comisión que falta devolver (como {@link LedgerService#recordReversal}).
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
     * Las abiertas del miembro, la más antigua primero (con «mantener», la cancelada y su sucesora). 404 si no tiene ninguna.
     */
    private List<MemberSub> open(UUID tenantId, UUID userId) {
        List<MemberSub> open = subs.openAllOf(tenantId, userId);
        if (open.isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
        return open;
    }

    /**
     * Function: paid
     *
     * La que de verdad se pagó, a la que se refiere el reembolso y cuyo periodo se muestra: la más reciente con un cobro (no tardío);
     * sin ninguno, la más antigua. Una sucesora que aún no cobró nunca lo es.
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
     * Corta el cobro de una abierta (origen ADMIN): {@link MemberSubscriptionService#requestCancel}; una sucesora que nunca cobró se
     * cierra al confirmarlo PayPal. Una sucesora que espera la aprobación en PayPal se retira como un checkout abandonado (si PayPal ya
     * la aprobó, se concilia y se le pide la baja).
     */
    private MemberSub stop(MemberSub o, UUID actor, String note) {
        MemberSub cur = o;
        if (cur.succeedsId() != null && cur.status() == SubscriptionStatus.PENDING) {
            try {
                cur = lifecycle.abandonPending(cur);
            } catch (DomainException e) {   // PayPal no deja leerla: nunca 502; la retira el repaso (no cobra sin aprobar)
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
     * Nota del administrador: un texto recortado; en blanco cuenta como ausente; más de {@value #MAX_NOTE} caracteres, 422.
     */
    static String note(String note) {
        if (note == null || note.isBlank()) return null;
        String n = note.strip();
        if (n.length() > MAX_NOTE) throw new DomainException(ErrorCode.VALIDATION, "note");
        return n;
    }
}
