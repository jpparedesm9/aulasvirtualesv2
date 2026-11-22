package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: PagoPluxPlanPurpose
 *
 * PagoPlux {@code PLAN} purpose (spec 2026-11-18 §4.6): prepaid platform plan for one month or one year. {@code ref} is the plan code, a
 * colon and the period ({@code MONTHLY} or {@code ANNUAL}), e.g. {@code pro:MONTHLY}. {@code quote} validates the plan (active, paid,
 * annual allowed), the rules against what the institution has open and fixes the catalog price; {@code fulfill} delegates to
 * {@link SubscriptionService#activatePrepaid}, which opens its own transaction and is idempotent by the transaction id.
 */
@Component
class PagoPluxPlanPurpose implements PaymentPurposeHandler {

    static final String PURPOSE = "PLAN";

    /**
     * Class: Ref
     *
     * Already parsed reference: the plan code as is and the period. {@link #canonical()} is the form under which the order is stored.
     */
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

    /**
     * Function: canonicalRef
     *
     * The reference {@code code:period} without surrounding spaces; if malformed, the same 422 as the quote. The code is not normalized:
     * the quote looks it up as is.
     */
    @Override
    public String canonicalRef(String ref) { return parseCanonical(ref).canonical(); }

    /**
     * Function: parseCanonical
     *
     * The reference as {@link #canonicalRef} interprets it: without surrounding spaces; if malformed, 422.
     */
    static Ref parseCanonical(String ref) { return parse(ref == null ? null : ref.strip()); }

    /**
     * Function: quote
     *
     * Validates the plan and the prepaid rules against what the institution has open, and fixes the catalog price for the period.
     *
     * Parameters:
     *
     *    request - Institution and reference {@code code:period}.
     *
     * Returns:
     *
     *    The catalog price in cents and the charge description.
     *
     * Throws:
     *
     *    DomainException - 422 if the reference or the plan are not valid; 409 {@code BILLING_STATE} if there is a current PayPal
     *    subscription or a prepaid one of another plan.
     */
    @Override
    public Quote quote(QuoteRequest request) {
        Ref ref = parse(request.ref());
        Plan plan = subscriptions.purchasable(ref.planCode(), ref.period());
        subscriptions.checkPrepaidAllowed(request.tenantId(), plan);
        String unit = ref.period() == SubscriptionPeriod.ANNUAL ? "año" : "mes";
        return new Quote(catalog.priceCents(plan, ref.period()), "Aulas Virtuales · Plan " + plan.name() + " (" + unit + ")");
    }

    /**
     * Function: fulfill
     *
     * Records the payment and activates the plan with {@link SubscriptionService#activatePrepaid}; idempotent by the transaction id.
     *
     * Parameters:
     *
     *    paid - Charged order.
     *
     * Returns:
     *
     *    The {@code billing_payment} id.
     */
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
