package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.SaleCharges;
import cloud.aulasvirtuales.lms.pagoplux.PagoPluxStatus;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Class: MembershipOfferService
 *
 * Oferta de membresía (spec B §4.1). Abrir la venta exige el plan Comunidad vigente ({@code Entitlement.sellingEnabled}); un precio
 * > 0 exige un medio de cobro: PayPal configurado o PagoPlux activo (Ruling 13; sin ninguno, 503 {@code PAYPAL_NOT_CONFIGURED}). El plan
 * de PayPal se crea perezosamente con la primera alta de PayPal (nunca para PagoPlux) y solo para el precio vigente; cambiar el precio lo
 * anula y solo afecta a miembros nuevos (cada suscripción guarda su plan y su precio).
 */
@Service
public class MembershipOfferService {

    public static final int MAX_PRICE_CENTS = 100_000;

    /**
     * Class: OfferView
     *
     * {@code estimatedNetCents}: lo que recibiría la institución por un cobro al precio vigente (precio − tarifa estimada − comisión de su plan); 0 si el precio es 0.
     * {@code pagoPluxEnabled}: PagoPlux activo en la plataforma ({@link PagoPluxStatus#enabled()}).
     */
    public record OfferView(boolean enabled, int priceCents, String title, String benefits, boolean sellingEnabled, boolean paypalConfigured, int estimatedNetCents,
                            boolean pagoPluxEnabled) { }
    public record PayPalPlan(String id, int priceCents) { }

    private final MembershipOfferStore offers;
    private final Entitlements entitlements;
    private final PayPalGateway paypal;
    private final TenantLookup tenants;
    private final SessionAdvisoryLock lock;
    private final BillingTerms terms;
    private final PagoPluxStatus pagoPlux;

    MembershipOfferService(MembershipOfferStore offers, Entitlements entitlements, PayPalGateway paypal, TenantLookup tenants, SessionAdvisoryLock lock,
                           BillingTerms terms, PagoPluxStatus pagoPlux) {
        this.pagoPlux = pagoPlux;
        this.offers = offers;
        this.entitlements = entitlements;
        this.paypal = paypal;
        this.tenants = tenants;
        this.lock = lock;
        this.terms = terms;
    }

    public OfferView view(UUID tenantId) {
        MembershipOfferStore.Offer o = offers.get(tenantId);
        return new OfferView(o.enabled(), o.priceCents(), o.title(), o.benefits(), entitlements.current(tenantId).sellingEnabled(), paypal.configured(),
                estimatedNetCents(tenantId, o.priceCents()), pagoPlux.enabled());
    }

    /**
     * Function: estimatedNetCents
     *
     * Lo mismo que una venta real a ese precio: cálculo de {@link SaleCharges} con la tarifa estimada y la comisión del plan vigente.
     */
    private int estimatedNetCents(UUID tenantId, int priceCents) {
        if (priceCents <= 0) return 0;
        return SaleCharges.of(priceCents, null, terms.estimateProcessorFeeCents(priceCents), terms.commissionPct(tenantId)).netCents(priceCents);
    }

    public OfferView update(UUID tenantId, boolean enabled, int priceCents, String title, String benefits) {
        if (priceCents < 0 || priceCents > MAX_PRICE_CENTS) throw new DomainException(ErrorCode.VALIDATION, "priceCents");
        if (enabled && !entitlements.current(tenantId).sellingEnabled()) throw new DomainException(ErrorCode.MEMBERSHIP_NOT_IN_PLAN);
        if (enabled && priceCents > 0 && !paypal.configured() && !pagoPlux.enabled()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);
        offers.upsert(tenantId, enabled, priceCents, blankToNull(title), blankToNull(benefits));
        return view(tenantId);
    }

    /**
     * Function: open
     *
     * Venta abierta: oferta activada y plan Comunidad vigente. Si la institución pierde Comunidad, se cierra sin tocar a los miembros.
     */
    public boolean open(UUID tenantId) { return offers.get(tenantId).enabled() && entitlements.current(tenantId).sellingEnabled(); }

    /**
     * Function: requireOpen
     *
     * La oferta abierta, o 409 {@code MEMBERSHIP_CLOSED} (mensaje uniforme para el alta pública).
     */
    public MembershipOfferStore.Offer requireOpen(UUID tenantId) {
        MembershipOfferStore.Offer o = offers.get(tenantId);
        if (!o.enabled() || !entitlements.current(tenantId).sellingEnabled()) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);
        return o;
    }

    /**
     * Function: ensurePayPalPlan
     *
     * Plan de PayPal del precio vigente (> 0); lo crea si falta. Camino rápido sin candado cuando el plan ya existe. Si falta, bajo el
     * candado de sesión {@code membership:plan:} más el id de la institución (dos altas simultáneas no crean dos planes; quien espera no retiene
     * conexión) se relee la oferta —otra alta pudo crearlo— y solo entonces se llama a PayPal, sin transacción abierta (R5). Si el
     * precio cambia mientras se crea, el plan recién creado queda sin suscripciones (no cobra) y se reintenta una vez con el nuevo.
     */
    public PayPalPlan ensurePayPalPlan(UUID tenantId) {
        PayPalPlan existing = existingPlan(offers.get(tenantId));
        if (existing != null) return existing;
        return lock.withLock("membership:plan:" + tenantId, () -> {
            for (int attempt = 0; attempt < 2; attempt++) {
                MembershipOfferStore.Offer o = offers.get(tenantId);
                PayPalPlan current = existingPlan(o);
                if (current != null) return current;
                String id = paypal.createMonthlyPlan(planName(tenantId, o.priceCents()), o.priceCents());
                if (offers.setPayPalPlan(tenantId, o.priceCents(), id)) return new PayPalPlan(id, o.priceCents());
            }
            throw new DomainException(ErrorCode.BILLING_STATE);
        });
    }

    /**
     * Function: existingPlan
     *
     * El plan guardado si corresponde al precio vigente; {@code MEMBERSHIP_CLOSED} si la oferta no tiene precio de pago.
     */
    private static PayPalPlan existingPlan(MembershipOfferStore.Offer o) {
        if (o.priceCents() <= 0) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);
        if (o.paypalPlanId() != null && Integer.valueOf(o.priceCents()).equals(o.paypalPlanPrice())) return new PayPalPlan(o.paypalPlanId(), o.priceCents());
        return null;
    }

    private String planName(UUID tenantId, int priceCents) {
        String name = tenants.byId(tenantId).map(TenantInfo::name).orElse(tenantId.toString());
        return "Aulas Virtuales · Membresía · " + name + " · " + String.format(Locale.ROOT, "USD %d.%02d", priceCents / 100, priceCents % 100);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
