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
 * Reembolso manual de cobros de membresía de PagoPlux (spec 2026-11-18 §4.7, §8): el superadministrador devolvió el dinero fuera de la
 * aplicación y aquí solo se asienta. Una transacción con el contexto de RLS de la institución del pago: bloquea la fila del pago (como
 * el webhook de reembolso, así dos reembolsos simultáneos no ven el mismo resto), revisa la referencia, valida el importe contra lo que
 * queda, asienta {@code REFUND} y la comisión devuelta ({@link LedgerService#recordReversal}), marca el pago {@code REFUNDED} si quedó
 * reembolsado entero y escribe la auditoría: si algo falla, no queda nada. Tras confirmar, avisa a la institución como un reembolso de
 * PayPal. PayPal no cambia: sus pagos se rechazan aquí (422).
 */
@Service
public class ManualRefundService implements MembershipRefunds {

    private static final Logger log = LoggerFactory.getLogger(ManualRefundService.class);

    static final String AUDIT_ACTION = "billing.payment.manual-refund";
    /**
     * Constant: REFERENCE_PREFIX
     *
     * Prefijo de la referencia externa del asiento: separa las referencias manuales de los ids de reembolso de las pasarelas.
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
     * Implementa {@link MembershipRefunds#refundManually}. Valida los datos y que el pago sea de membresía, de PagoPlux y no tardío; asienta
     * con el contexto de RLS de la institución del pago y, tras confirmar, avisa a la institución (un fallo del aviso se registra y no deshace
     * el asiento).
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
     * Dentro de la transacción: devuelve lo debitado ahora (0 si la referencia ya estaba asentada para este pago con el mismo importe). La
     * misma referencia con otro importe, o de otro pago, es 409 {@code REFERENCE_TAKEN}: no es una repetición y no se asienta nada.
     */
    private long settle(UUID tenantId, UUID paymentId, long amountCents, String ref, String note, UUID actor) {
        payments.lockPayment(paymentId);
        Optional<LedgerStore.Referenced> previous = ledger.ofReference(LedgerService.REFUND, ref);
        if (previous.isPresent()) {
            // repetición del mismo reembolso (mismo pago e importe): ya asentado una vez
            if (previous.get().paymentId().equals(paymentId) && -previous.get().amountCents() == amountCents) return 0;
            throw referenceTaken();
        }
        if (!subs.paymentOwner(paymentId).map(o -> o.consistent(tenantId)).orElse(false)) {
            // como el webhook de reembolso: institución del pago distinta de la de su membresía, no se asienta
            throw new DomainException(ErrorCode.CONFLICT).withProperty("reason", "TENANT_MISMATCH");
        }
        MembershipPayments.PaymentCharges charges = payments.charges(paymentId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        long remaining = charges.amountCents() - ledger.refundedCents(paymentId);
        if (amountCents > remaining) {
            throw new DomainException(ErrorCode.CONFLICT).withProperty("reason", "EXCEEDS_REFUNDABLE").withProperty("refundableCents", Math.max(remaining, 0));
        }
        long debited = ledger.recordReversal(tenantId, paymentId, LedgerService.REFUND, amountCents, ref, charges, note);
        // con el pago bloqueado y el importe validado solo puede faltar si otra transacción tomó la referencia a la vez (ON CONFLICT DO NOTHING)
        if (debited != amountCents) throw referenceTaken();
        payments.markRefundedIfSettled(paymentId);
        audit.recordAudit(actor, AUDIT_ACTION, null, "tenant=" + tenantId + " payment=" + paymentId + " amountCents=" + debited);
        log.info("Reembolso manual de {} centavos del pago PagoPlux {} (institución {}) asentado por {}", debited, paymentId, tenantId, actor);
        return debited;
    }

    /**
     * Function: referenceTaken
     *
     * La referencia ya es de otro pago o de otro importe: 409 sin repetirla en la respuesta (la escribe una persona; nunca se devuelve).
     */
    private static DomainException referenceTaken() {
        return new DomainException(ErrorCode.CONFLICT).withProperty("field", "reference").withProperty("reason", "REFERENCE_TAKEN");
    }

    /**
     * Function: clean
     *
     * Texto obligatorio de 1 a {@code max} caracteres, sin caracteres de control ni de dirección (como las notas de retiros).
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
