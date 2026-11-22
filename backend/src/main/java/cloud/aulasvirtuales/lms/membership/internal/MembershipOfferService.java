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
 * Membership offer (spec B §4.1). Opening the sale requires the Community plan in force ({@code Entitlement.sellingEnabled}); a price > 0
 * requires a payment method: PayPal configured or PagoPlux active (Ruling 13; with neither, 503 {@code PAYPAL_NOT_CONFIGURED}). The PayPal
 * plan is created lazily on the first PayPal sign-up (never for PagoPlux) and only for the current price; changing the price voids it and
 * only affects new members (each subscription stores its plan and its price).
 */
@Service
public class MembershipOfferService {

    public static final int MAX_PRICE_CENTS = 100_000;

    /**
     * Class: OfferView
     *
     * {@code estimatedNetCents}: what the institution would receive for a charge at the current price (price − estimated fee − its plan's
     * commission); 0 if the price is 0. {@code pagoPluxEnabled}: PagoPlux active on the platform ({@link PagoPluxStatus#enabled()}).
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
     * The same as a real sale at that price: {@link SaleCharges} computation with the estimated fee and the current plan's commission.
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
     * Sale open: offer activated and Community plan in force. If the institution loses Community, it is closed without touching the
     * members.
     */
    public boolean open(UUID tenantId) { return offers.get(tenantId).enabled() && entitlements.current(tenantId).sellingEnabled(); }

    /**
     * Function: requireOpen
     *
     * The open offer, or 409 {@code MEMBERSHIP_CLOSED} (uniform message for the public sign-up).
     */
    public MembershipOfferStore.Offer requireOpen(UUID tenantId) {
        MembershipOfferStore.Offer o = offers.get(tenantId);
        if (!o.enabled() || !entitlements.current(tenantId).sellingEnabled()) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);
        return o;
    }

    /**
     * Function: ensurePayPalPlan
     *
     * PayPal plan for the current price (> 0); creates it if missing. Fast path without a lock when the plan already exists. If missing,
     * under the session lock {@code membership:plan:} plus the institution id (two simultaneous sign-ups do not create two plans; whoever
     * waits does not hold a connection) the offer is re-read —another sign-up may have created it— and only then PayPal is called, with no
     * open transaction (R5). If the price changes while it is being created, the newly created plan is left without subscriptions (it does
     * not charge) and it is retried once with the new one.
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
     * The stored plan if it corresponds to the current price; {@code MEMBERSHIP_CLOSED} if the offer has no paid price.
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
