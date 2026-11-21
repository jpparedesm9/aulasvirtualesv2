package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore;
import cloud.aulasvirtuales.lms.billing.internal.BillingSettings;
import cloud.aulasvirtuales.lms.billing.internal.AddonPackStore;
import cloud.aulasvirtuales.lms.billing.internal.CheckoutOptionsService;
import cloud.aulasvirtuales.lms.billing.internal.CouponService;
import cloud.aulasvirtuales.lms.billing.internal.CreditStore;
import cloud.aulasvirtuales.lms.billing.internal.PackService;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PackCheckoutResponse;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PackReturnRequest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.billing.internal.PlanCatalogService;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionService;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.BillingOverview;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.ChangePreviewView;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CheckoutMethod;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CheckoutOptions;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CheckoutRequest;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CheckoutResponse;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponRedeemRequest;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PaymentView;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanCancelRequest;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.ReturnRequest;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.SubscriptionView;
import cloud.aulasvirtuales.lms.pagoplux.PagoPluxStatus;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** «Plan y pagos» de la institución (spec §11). */
@RestController
@RequestMapping("/api/tenant/billing")
@PreAuthorize("@perm.has('billing:manage')")
public class TenantBillingController {

    private final SubscriptionService service;
    private final PlanCatalogService catalog;
    private final BillingPlanStore plans;
    private final SubscriptionStore subs;
    private final BillingSettings settings;
    private final CouponService couponService;
    private final AddonPackStore packs;
    private final CreditStore credits;
    private final PackService packService;
    private final PagoPluxStatus pagoPlux;
    private final CheckoutOptionsService checkoutOptions;

    public TenantBillingController(SubscriptionService service, PlanCatalogService catalog, BillingPlanStore plans, SubscriptionStore subs, BillingSettings settings,
                                   CouponService couponService, AddonPackStore packs, CreditStore credits, PackService packService,
                                   PagoPluxStatus pagoPlux, CheckoutOptionsService checkoutOptions) {
        this.checkoutOptions = checkoutOptions;
        this.packService = packService;
        this.pagoPlux = pagoPlux;
        this.couponService = couponService;
        this.packs = packs;
        this.credits = credits;
        this.service = service;
        this.catalog = catalog;
        this.plans = plans;
        this.subs = subs;
        this.settings = settings;
    }

    @GetMapping
    public BillingOverview overview() {
        UUID tenantId = TenantContext.require();
        SubscriptionService.Overview o = service.overview(tenantId);
        Map<UUID, BillingPlanStore.Plan> byId = new HashMap<>();
        plans.all().forEach(p -> byId.put(p.id(), p));
        Map<UUID, String> codeBySub = new HashMap<>();   // una consulta por suscripción distinta, no por pago
        List<PaymentView> pays = o.payments().stream()
                .map(p -> new PaymentView(p.id(), p.amountCents(), p.status(), p.paidAt(), planCodeOf(p.subscriptionId(), byId, codeBySub))).toList();
        return new BillingOverview(o.entitlement(), view(o.current(), byId), view(o.scheduled(), byId), view(o.pending(), byId), catalog.publicPlans(), settings.annualDiscountPct(),
                settings.salesContactUrl().orElse(null), pays, o.paypalConfigured(), settings.annualFreeMonths(),
                packs.active().stream().map(PlatformBillingController::packView).toList(),
                credits.of(tenantId).stream().map(PlatformBillingController::creditView).toList(), o.keepAvailable(), pagoPlux.enabled());
    }

    private String planCodeOf(UUID subscriptionId, Map<UUID, BillingPlanStore.Plan> byId, Map<UUID, String> cache) {
        if (subscriptionId == null) return null;
        return cache.computeIfAbsent(subscriptionId, id -> subs.byId(id).map(Sub::planId).map(byId::get).map(BillingPlanStore.Plan::code).orElse(null));
    }

    @PostMapping("/checkout")
    public CheckoutResponse checkout(@Valid @RequestBody CheckoutRequest body) {
        SubscriptionService.Checkout c = service.checkout(TenantContext.require(), AuthenticatedPrincipal.current().userId(),
                body.planCode().trim().toUpperCase(Locale.ROOT), body.period());
        return new CheckoutResponse(c.subscriptionId(), c.approveUrl());
    }

    /** Qué supondrá el checkout del plan (mismo cálculo que fija el inicio del cobro en PayPal); mismo permiso que {@code POST /checkout}. */
    @GetMapping("/checkout/preview")
    public ChangePreviewView checkoutPreview(@RequestParam String planCode, @RequestParam SubscriptionPeriod period) {
        if (planCode.isBlank() || planCode.length() > 32) throw new DomainException(ErrorCode.VALIDATION, "planCode");
        SubscriptionService.ChangePreview p = service.previewChange(TenantContext.require(), planCode.trim().toUpperCase(Locale.ROOT), period);
        return new ChangePreviewView(p.upgrade(), p.creditCents(), p.firstChargeAt());
    }

    /**
     * Qué se compra y con qué medios en el checkout único (spec 2026-11-21 §5.2), con las mismas reglas que rechazan al pagar. Solo lectura:
     * ni pedidos ni topes ni PayPal. 422 con {@code purpose} o {@code ref} mal formados; 404 {@code PACK_NOT_FOUND}; el error del checkout si el plan no se vende.
     */
    @GetMapping("/checkout/options")
    public CheckoutOptions checkoutOptions(@RequestParam(required = false) String purpose, @RequestParam(required = false) String ref) {
        CheckoutOptionsService.Options o = checkoutOptions.options(TenantContext.require(), purpose, ref);
        List<CheckoutMethod> methods = o.methods().stream().map(m -> new CheckoutMethod(m.provider(), m.available(), m.reason(), m.periodEnd())).toList();
        return new CheckoutOptions(o.purpose(), o.ref(), o.title(), o.amountCents(), "USD", o.taxIncluded(),
                o.pack() == null ? null : PlatformBillingController.packView(o.pack()), o.plan(), o.period(), methods);
    }

    @PostMapping("/return")
    public BillingOverview afterReturn(@Valid @RequestBody ReturnRequest body) {
        service.afterReturn(TenantContext.require(), body.subscriptionId());
        return overview();
    }

    /** «Cancelar plan» con motivo opcional (spec §4.6). Sin cuerpo vale igual que antes; un código fuera de la lista o un texto largo: 422. */
    @PostMapping("/cancel")
    public BillingOverview cancel(@RequestBody(required = false) PlanCancelRequest body) {
        CancelReason reason = body == null ? CancelReason.NONE : CancelReason.plan(body.reasonCode(), body.reasonText());
        service.cancel(TenantContext.require(), AuthenticatedPrincipal.current().userId(), reason);
        return overview();
    }

    /** «Mantener mi plan» (spec §4.3): checkout del mismo plan y periodicidad con el primer cobro al fin del periodo pagado. */
    @PostMapping("/keep")
    public CheckoutResponse keep() {
        SubscriptionService.Checkout c = service.keep(TenantContext.require(), AuthenticatedPrincipal.current().userId());
        return new CheckoutResponse(c.subscriptionId(), c.approveUrl());
    }

    /** Compra de un paquete (ADR-0101): crea el pedido en PayPal y devuelve la URL de aprobación. */
    @PostMapping("/packs/{code}/checkout")
    public PackCheckoutResponse packCheckout(@PathVariable String code) {
        PackService.Checkout c = packService.checkout(TenantContext.require(), AuthenticatedPrincipal.current().userId(), code);
        return new PackCheckoutResponse(c.orderId(), c.approveUrl());
    }

    /** Retorno de PayPal tras aprobar el pedido: captura y acredita. 409 {@code BILLING_STATE} si PayPal aún no lo da por pagado. */
    @PostMapping("/packs/return")
    public BillingOverview packReturn(@Valid @RequestBody PackReturnRequest body) {
        if (!packService.afterReturn(TenantContext.require(), body.orderId())) throw new DomainException(ErrorCode.BILLING_STATE);
        return overview();
    }

    @PostMapping("/coupon")
    public BillingOverview redeem(@Valid @RequestBody CouponRedeemRequest body) {
        couponService.redeem(TenantContext.require(), AuthenticatedPrincipal.current().userId(), body.code());
        return overview();
    }

    static SubscriptionView view(Sub s, Map<UUID, BillingPlanStore.Plan> plans) {
        if (s == null) return null;
        BillingPlanStore.Plan p = plans.get(s.planId());
        Cancellation c = s.cancellation();
        return new SubscriptionView(s.id(), p == null ? null : p.code(), p == null ? null : p.name(), s.period(), s.source(), s.status(), s.effectiveFrom(),
                s.currentPeriodStart(), s.currentPeriodEnd(), s.cancelAtPeriodEnd(), c == null ? null : c.requestedAt(), c == null ? null : c.origin(),
                c == null ? null : c.reasonCode(), c == null ? null : c.reasonText());
    }
}
