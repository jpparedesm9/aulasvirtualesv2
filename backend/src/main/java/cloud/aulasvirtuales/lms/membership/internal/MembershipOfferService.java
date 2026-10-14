package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Oferta de membresía (spec B §4.1). Abrir la venta exige el plan Comunidad vigente ({@code Entitlement.sellingEnabled}); un precio
 * > 0 exige PayPal configurado. El plan de PayPal se crea perezosamente con la primera alta y solo para el precio vigente; cambiar
 * el precio lo anula y solo afecta a miembros nuevos (cada suscripción guarda su plan y su precio).
 */
@Service
public class MembershipOfferService {

    public static final int MAX_PRICE_CENTS = 100_000;

    public record OfferView(boolean enabled, int priceCents, String title, String benefits, boolean sellingEnabled, boolean paypalConfigured) { }
    public record PayPalPlan(String id, int priceCents) { }

    private final MembershipOfferStore offers;
    private final Entitlements entitlements;
    private final PayPalGateway paypal;
    private final TenantLookup tenants;
    private final SessionAdvisoryLock lock;

    MembershipOfferService(MembershipOfferStore offers, Entitlements entitlements, PayPalGateway paypal, TenantLookup tenants, SessionAdvisoryLock lock) {
        this.offers = offers;
        this.entitlements = entitlements;
        this.paypal = paypal;
        this.tenants = tenants;
        this.lock = lock;
    }

    public OfferView view(UUID tenantId) {
        MembershipOfferStore.Offer o = offers.get(tenantId);
        return new OfferView(o.enabled(), o.priceCents(), o.title(), o.benefits(), entitlements.current(tenantId).sellingEnabled(), paypal.configured());
    }

    public OfferView update(UUID tenantId, boolean enabled, int priceCents, String title, String benefits) {
        if (priceCents < 0 || priceCents > MAX_PRICE_CENTS) throw new DomainException(ErrorCode.VALIDATION, "priceCents");
        if (enabled && !entitlements.current(tenantId).sellingEnabled()) throw new DomainException(ErrorCode.MEMBERSHIP_NOT_IN_PLAN);
        if (enabled && priceCents > 0 && !paypal.configured()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);
        offers.upsert(tenantId, enabled, priceCents, blankToNull(title), blankToNull(benefits));
        return view(tenantId);
    }

    /** Venta abierta: oferta activada y plan Comunidad vigente. Si la institución pierde Comunidad, se cierra sin tocar a los miembros. */
    public boolean open(UUID tenantId) { return offers.get(tenantId).enabled() && entitlements.current(tenantId).sellingEnabled(); }

    /** La oferta abierta, o 409 {@code MEMBERSHIP_CLOSED} (mensaje uniforme para el alta pública). */
    public MembershipOfferStore.Offer requireOpen(UUID tenantId) {
        MembershipOfferStore.Offer o = offers.get(tenantId);
        if (!o.enabled() || !entitlements.current(tenantId).sellingEnabled()) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);
        return o;
    }

    /**
     * Plan de PayPal del precio vigente (> 0); lo crea si falta. Bajo el candado de sesión {@code membership:plan:<institución>}
     * (dos altas simultáneas no crean dos planes) y sin transacción abierta mientras se llama a PayPal (R5). Si el precio cambia
     * mientras se crea, el plan recién creado queda sin suscripciones (no cobra) y se reintenta una vez con el precio nuevo.
     */
    public PayPalPlan ensurePayPalPlan(UUID tenantId) {
        return lock.withLock("membership:plan:" + tenantId, () -> {
            for (int attempt = 0; attempt < 2; attempt++) {
                MembershipOfferStore.Offer o = offers.get(tenantId);
                if (o.priceCents() <= 0) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);
                if (o.paypalPlanId() != null && Integer.valueOf(o.priceCents()).equals(o.paypalPlanPrice())) return new PayPalPlan(o.paypalPlanId(), o.priceCents());
                String id = paypal.createMonthlyPlan(planName(tenantId, o.priceCents()), o.priceCents());
                if (offers.setPayPalPlan(tenantId, o.priceCents(), id)) return new PayPalPlan(id, o.priceCents());
            }
            throw new DomainException(ErrorCode.BILLING_STATE);
        });
    }

    private String planName(UUID tenantId, int priceCents) {
        String name = tenants.byId(tenantId).map(TenantInfo::name).orElse(tenantId.toString());
        return "Aulas Virtuales · Membresía · " + name + " · " + String.format(Locale.ROOT, "USD %d.%02d", priceCents / 100, priceCents % 100);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
