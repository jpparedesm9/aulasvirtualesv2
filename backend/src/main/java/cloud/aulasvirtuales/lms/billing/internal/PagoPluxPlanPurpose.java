package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Propósito {@code PLAN} de PagoPlux (spec 2026-11-18 §4.6): plan de plataforma prepago de un mes o un año. {@code ref} es
 * {@code <código>:<MONTHLY|ANNUAL>}. {@code quote} valida el plan (activo, de pago, anual permitido), las reglas frente a lo abierto de
 * la institución y fija el precio del catálogo; {@code fulfill} delega en {@link SubscriptionService#activatePrepaid}, que abre su propia
 * transacción y es idempotente por el id de transacción.
 */
@Component
class PagoPluxPlanPurpose implements PaymentPurposeHandler {

    static final String PURPOSE = "PLAN";

    /** Referencia ya interpretada: el código del plan tal cual y el periodo. {@link #canonical()} es la forma con que se guarda el pedido. */
    record Ref(String planCode, SubscriptionPeriod period) {
        String canonical() { return planCode + ":" + period.name(); }
    }

    private final SubscriptionService subscriptions;
    private final PlanCatalogService catalog;

    PagoPluxPlanPurpose(SubscriptionService subscriptions, PlanCatalogService catalog) {
        this.subscriptions = subscriptions;
        this.catalog = catalog;
    }

    @Override
    public boolean supports(String purpose) { return PURPOSE.equals(purpose); }

    /** {@code <código>:<periodo>} sin espacios alrededor; mal formada, el mismo 422 que la cotización. El código no se normaliza: la cotización lo busca tal cual. */
    @Override
    public String canonicalRef(String ref) { return parseCanonical(ref).canonical(); }

    /** La referencia como la interpreta {@link #canonicalRef}: sin espacios alrededor; mal formada, 422. */
    static Ref parseCanonical(String ref) { return parse(ref == null ? null : ref.strip()); }

    @Override
    public Quote quote(QuoteRequest request) {
        Ref ref = parse(request.ref());
        Plan plan = subscriptions.purchasable(ref.planCode(), ref.period());
        subscriptions.checkPrepaidAllowed(request.tenantId(), plan);
        String unit = ref.period() == SubscriptionPeriod.ANNUAL ? "año" : "mes";
        return new Quote(catalog.priceCents(plan, ref.period()), "Aulas Virtuales · Plan " + plan.name() + " (" + unit + ")");
    }

    @Override
    public UUID fulfill(PaidIntent paid) {
        Ref ref = parse(paid.ref());
        return subscriptions.activatePrepaid(paid.tenantId(), paid.payerUserId(), ref.planCode(), ref.period(), paid.transactionId(), paid.amountCents(),
                paid.paidAt());
    }

    private static Ref parse(String ref) {
        if (ref == null) throw new DomainException(ErrorCode.VALIDATION, "ref");
        int sep = ref.indexOf(':');
        if (sep <= 0 || sep != ref.lastIndexOf(':')) throw new DomainException(ErrorCode.VALIDATION, "ref");
        String code = ref.substring(0, sep);
        SubscriptionPeriod period = switch (ref.substring(sep + 1)) {
            case "MONTHLY" -> SubscriptionPeriod.MONTHLY;
            case "ANNUAL" -> SubscriptionPeriod.ANNUAL;
            default -> throw new DomainException(ErrorCode.VALIDATION, "ref");
        };
        return new Ref(code, period);
    }
}
