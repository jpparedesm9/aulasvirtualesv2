package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore;
import cloud.aulasvirtuales.lms.billing.internal.BillingSettings;
import cloud.aulasvirtuales.lms.billing.internal.CouponService;
import cloud.aulasvirtuales.lms.billing.internal.CouponStore;
import cloud.aulasvirtuales.lms.billing.internal.PaymentStore;
import cloud.aulasvirtuales.lms.billing.internal.PlanCatalogService;
import cloud.aulasvirtuales.lms.billing.internal.PlatformBillingQueries;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionService;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.ManualSubscription;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlatformSubscriptionView;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.TenantBillingDetail;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.TenantSubscriptionRow;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.BillingSettingsUpdate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.BillingSettingsView;
import cloud.aulasvirtuales.lms.billing.CreditKind;
import cloud.aulasvirtuales.lms.billing.internal.AddonPackStore;
import cloud.aulasvirtuales.lms.billing.internal.CreditStore;
import cloud.aulasvirtuales.lms.billing.internal.ExemptionStore;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CreditGrant;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CreditView;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.ExemptionUpdate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PackUpsert;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PackView;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponBatchResult;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponBatchSend;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponCreate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponResend;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponUpdate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponView;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanCreate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanUpdate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Portal: planes, ajustes, cupones, suscripciones por institución (también manuales) y pagos. Toda mutación audita. */
@RestController
@RequestMapping("/api/platform/billing")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformBillingController {

    private final PlanCatalogService catalog;
    private final BillingPlanStore plans;
    private final BillingSettings settings;
    private final PlatformSettings platformSettings;
    private final CouponService couponService;
    private final CouponStore coupons;
    private final ExemptionStore exemptions;
    private final CreditStore credits;
    private final AddonPackStore packs;
    private final PlatformBillingQueries queries;
    private final SubscriptionService subscriptions;
    private final SubscriptionStore subs;
    private final PaymentStore payments;
    private final TenantLookup tenants;
    private final Entitlements entitlements;
    private final cloud.aulasvirtuales.lms.billing.internal.EntitlementService entitlementService;

    public PlatformBillingController(PlanCatalogService catalog, BillingPlanStore plans, BillingSettings settings, PlatformSettings platformSettings,
                                     CouponService couponService, CouponStore coupons, PlatformBillingQueries queries, SubscriptionService subscriptions,
                                     SubscriptionStore subs, PaymentStore payments, TenantLookup tenants, Entitlements entitlements,
                                     ExemptionStore exemptions, CreditStore credits, AddonPackStore packs,
                                     cloud.aulasvirtuales.lms.billing.internal.EntitlementService entitlementService) {
        this.exemptions = exemptions;
        this.credits = credits;
        this.packs = packs;
        this.queries = queries;
        this.subscriptions = subscriptions;
        this.subs = subs;
        this.payments = payments;
        this.tenants = tenants;
        this.entitlements = entitlements;
        this.entitlementService = entitlementService;
        this.couponService = couponService;
        this.coupons = coupons;
        this.catalog = catalog;
        this.plans = plans;
        this.settings = settings;
        this.platformSettings = platformSettings;
    }

    @GetMapping("/settings")
    public BillingSettingsView getSettings() {
        return new BillingSettingsView(settings.annualDiscountPct(), settings.annualFreeMonths(), settings.graceDays(), settings.salesContactUrl().orElse(null),
                settings.withdrawalCommissionPct(), settings.withdrawalMinCents(), settings.contactEmail().orElse(null), settings.holdDays());
    }

    @PutMapping("/settings")
    public BillingSettingsView updateSettings(@Valid @RequestBody BillingSettingsUpdate body) {
        catalog.updateSettings(actor(), body.toValues());
        platformSettings.recordAudit(actor(), "billing.settings.update", null, String.join(",", body.toValues().keySet()));
        return getSettings();
    }

    @GetMapping("/plans")
    public List<PlanView> listPlans() { return plans.all().stream().map(this::view).toList(); }

    @PostMapping("/plans")
    @ResponseStatus(HttpStatus.CREATED)
    public PlanView createPlan(@Valid @RequestBody PlanCreate body) {
        BillingPlanStore.Plan p = catalog.create(body);
        platformSettings.recordAudit(actor(), "billing.plan.create", p.code(), "max=" + p.maxUsers() + " price=" + p.monthlyPriceCents());
        return view(p);
    }

    @PatchMapping("/plans/{id}")
    public PlanView updatePlan(@PathVariable UUID id, @Valid @RequestBody PlanUpdate body) {
        BillingPlanStore.Plan p = catalog.update(id, body);
        platformSettings.recordAudit(actor(), "billing.plan.update", p.code(), "max=" + p.maxUsers() + " price=" + p.monthlyPriceCents() + " active=" + p.active());
        return view(p);
    }

    @GetMapping("/coupons")
    public List<CouponView> listCoupons() {
        Map<UUID, String> codes = new HashMap<>();
        plans.all().forEach(p -> codes.put(p.id(), p.code()));
        return coupons.all().stream().map(c -> couponView(c, codes.get(c.planId()))).toList();
    }

    @PostMapping("/coupons")
    @ResponseStatus(HttpStatus.CREATED)
    public CouponView createCoupon(@Valid @RequestBody CouponCreate body) {
        CouponStore.Coupon c = couponService.create(actor(), body);
        platformSettings.recordAudit(actor(), "billing.coupon.create", c.code(), "plan=" + body.planCode().trim().toUpperCase(Locale.ROOT) + " period=" + c.period() + " max=" + c.maxRedemptions());
        return couponView(c);
    }

    /** Envío por lote de cupones de invitación (ADR-0102). Devuelve 200 aunque algún correo falle: el detalle va en {@code failed}/{@code invalid}. */
    @PostMapping("/coupons/send")
    public CouponBatchResult sendCoupons(@Valid @RequestBody CouponBatchSend body) {
        CouponBatchResult r = couponService.sendBatch(actor(), body, locale(body.locale()));
        platformSettings.recordAudit(actor(), "billing.coupon.send", r.batchId().toString(),
                "plan=" + body.planCode().trim().toUpperCase(Locale.ROOT) + " days=" + body.grantDays() + " created=" + r.created() + " sent=" + r.sent());
        return r;
    }

    @PostMapping("/coupons/{id}/send")
    public CouponView resendCoupon(@PathVariable UUID id, @RequestBody(required = false) @Valid CouponResend body) {
        CouponStore.Coupon c = couponService.resend(id, body == null ? null : body.message(), locale(body == null ? null : body.locale()));
        platformSettings.recordAudit(actor(), "billing.coupon.resend", c.code(), "to=" + c.recipientEmail());
        return couponView(c);
    }

    private static Locale locale(String tag) { return "en".equals(tag) ? Locale.ENGLISH : Locale.forLanguageTag("es"); }

    @PatchMapping("/coupons/{id}")
    public CouponView updateCoupon(@PathVariable UUID id, @Valid @RequestBody CouponUpdate body) {
        CouponStore.Coupon c = couponService.update(id, body);
        platformSettings.recordAudit(actor(), "billing.coupon.update", c.code(), "active=" + c.active() + " max=" + c.maxRedemptions());
        return couponView(c);
    }

    // ---- suscripciones por institución, suscripción manual y pagos (spec §6.6, §11)

    /** Una consulta de plan por institución (Entitlements cachea 30 s): aceptable a esta escala; el tope de página es 200. */
    @GetMapping("/subscriptions")
    public List<TenantSubscriptionRow> subscriptions(@RequestParam(required = false) String status, @RequestParam(required = false) String query,
                                                     @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        List<PlatformBillingQueries.TenantRow> rows = queries.subscriptions(blankToNull(status), blankToNull(query), pageOf(page), sizeOf(size));
        java.util.Set<UUID> exempt = exemptions.exemptAmong(rows.stream().map(PlatformBillingQueries.TenantRow::tenantId).toList());
        return rows.stream().map(r -> new TenantSubscriptionRow(r, entitlements.current(r.tenantId()).usedUsers(), exempt.contains(r.tenantId()))).toList();
    }

    @GetMapping("/tenants/{id}")
    public TenantBillingDetail tenant(@PathVariable UUID id) { return detail(id); }

    @PostMapping("/tenants/{id}/subscription")
    public TenantBillingDetail grant(@PathVariable UUID id, @Valid @RequestBody ManualSubscription body) {
        requireTenant(id);
        String planCode = body.planCode().trim().toUpperCase(Locale.ROOT);
        subscriptions.grantManual(id, actor(), planCode, body.period(), body.periodEnd(), body.note());
        platformSettings.recordAudit(actor(), "billing.subscription.manual", planCode, "tenant=" + id + " period=" + body.period() + " until=" + body.periodEnd());
        return detail(id);
    }

    @DeleteMapping("/tenants/{id}/subscription")
    public TenantBillingDetail revoke(@PathVariable UUID id) {
        requireTenant(id);
        subscriptions.revokeManual(id);
        platformSettings.recordAudit(actor(), "billing.subscription.revoke", null, "tenant=" + id);
        return detail(id);
    }

    @GetMapping("/payments")
    public List<PlatformBillingQueries.PaymentRow> payments(@RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
                                                            @RequestParam(required = false) UUID tenantId, @RequestParam(defaultValue = "0") int page,
                                                            @RequestParam(defaultValue = "50") int size) {
        return queries.payments(from, to, tenantId, pageOf(page), sizeOf(size));
    }

    /** Marca el pago como reembolsado en el registro local; el reembolso en sí se hace a mano en PayPal. Una segunda llamada responde 409. */
    @PostMapping("/payments/{id}/refunded")
    public void refunded(@PathVariable UUID id) {
        PaymentStore.Payment p = payments.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if ("MEMBERSHIP".equals(p.kind())) throw new DomainException(ErrorCode.BILLING_STATE);   // R11: los reembolsos de membresías entran por webhook
        if (!payments.markRefunded(id)) throw new DomainException(ErrorCode.BILLING_STATE);
        platformSettings.recordAudit(actor(), "billing.payment.refunded", null, "payment=" + id + " tenant=" + p.tenantId() + " amountCents=" + p.amountCents());
    }

    private void requireTenant(UUID id) {
        tenants.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    private TenantBillingDetail detail(UUID id) {
        requireTenant(id);
        PlatformBillingQueries.TenantRow row = queries.tenantRow(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        Map<UUID, BillingPlanStore.Plan> byId = new HashMap<>();
        plans.all().forEach(p -> byId.put(p.id(), p));
        Instant now = Instant.now();
        var ent = entitlements.current(id);
        var exemption = exemptions.of(id);
        return new TenantBillingDetail(new TenantSubscriptionRow(row, ent.usedUsers(), exemption.isPresent()),
                portalView(subs.currentOf(id, now).orElse(null), byId), portalView(subs.scheduledOf(id, now).orElse(null), byId),
                subs.historyOf(id, 50).stream().map(s -> portalView(s, byId)).toList(), queries.payments(null, null, id, 0, 50),
                ent, exemption.map(ExemptionStore.Exemption::note).orElse(null), credits.of(id).stream().map(PlatformBillingController::creditView).toList());
    }

    static CreditView creditView(CreditStore.Credit c) { return new CreditView(c.id(), c.kind(), c.units(), c.source(), c.reference(), c.note(), c.createdAt()); }
    static PackView packView(AddonPackStore.Pack p) { return new PackView(p.code(), p.name(), p.kind(), p.units(), p.bonusKind(), p.bonusUnits(), p.priceCents(), p.active(), p.sortOrder()); }

    // ---- exención (ADR-0103), créditos manuales y paquetes (ADR-0101)

    /** Exime (o deja de eximir) a la institución de todo cobro: todas las funciones sin límite, con o sin suscripción. */
    @PutMapping("/tenants/{id}/exemption")
    public TenantBillingDetail setExemption(@PathVariable UUID id, @Valid @RequestBody ExemptionUpdate body) {
        requireTenant(id);
        if (body.exempt()) exemptions.set(id, body.note(), actor()); else exemptions.clear(id);
        entitlementService.invalidate(id);
        platformSettings.recordAudit(actor(), "billing.exemption.update", id.toString(), "exempt=" + body.exempt());
        return detail(id);
    }

    /** Regala créditos (consultas de IA, minutos de reunión o de grabación) que no caducan. */
    @PostMapping("/tenants/{id}/credits")
    public TenantBillingDetail grantCredits(@PathVariable UUID id, @Valid @RequestBody CreditGrant body) {
        requireTenant(id);
        credits.insert(new CreditStore.Credit(UUID.randomUUID(), id, body.kind(), body.units(), "MANUAL", null, body.note(), actor(), Instant.now()));
        entitlementService.invalidate(id);
        platformSettings.recordAudit(actor(), "billing.credit.grant", id.toString(), "kind=" + body.kind() + " units=" + body.units());
        return detail(id);
    }

    @GetMapping("/packs")
    public List<PackView> listPacks() { return packs.all().stream().map(PlatformBillingController::packView).toList(); }

    @PutMapping("/packs/{code}")
    public PackView upsertPack(@PathVariable String code, @Valid @RequestBody PackUpsert body) {
        String c = code.trim().toUpperCase(Locale.ROOT);
        if (!c.equals(body.code().trim().toUpperCase(Locale.ROOT))) throw new DomainException(ErrorCode.VALIDATION, "code");
        if ((body.bonusKind() == null) != (body.bonusUnits() == null)) throw new DomainException(ErrorCode.VALIDATION, "bonusUnits");
        AddonPackStore.Pack p = new AddonPackStore.Pack(c, body.name().trim(), body.kind(), body.units(), body.bonusKind(), body.bonusUnits(), body.priceCents(),
                body.active() == null || body.active(), body.sortOrder() == null ? 100 : body.sortOrder());
        packs.upsert(p);
        platformSettings.recordAudit(actor(), "billing.pack.upsert", c, "price=" + p.priceCents() + " units=" + p.units());
        return packView(packs.byCode(c).orElse(p));
    }

    private static PlatformSubscriptionView portalView(SubscriptionStore.Sub s, Map<UUID, BillingPlanStore.Plan> plans) {
        if (s == null) return null;
        BillingPlanStore.Plan p = plans.get(s.planId());
        Cancellation c = s.cancellation();
        return new PlatformSubscriptionView(s.id(), p == null ? null : p.code(), p == null ? null : p.name(), s.period(), s.source(), s.status(), s.effectiveFrom(),
                s.currentPeriodStart(), s.currentPeriodEnd(), s.cancelAtPeriodEnd(), s.note(),
                c == null ? null : c.requestedAt(), c == null ? null : c.origin(), c == null ? null : c.reasonCode(), c == null ? null : c.reasonText());
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private static int pageOf(int page) { return Math.min(Math.max(0, page), 1_000_000); }

    private static int sizeOf(int size) { return Math.min(Math.max(1, size), 200); }

    private CouponView couponView(CouponStore.Coupon c) { return couponView(c, plans.byId(c.planId()).map(BillingPlanStore.Plan::code).orElse(null)); }

    private static CouponView couponView(CouponStore.Coupon c, String planCode) {
        return CouponService.view(c, planCode);
    }

    private PlanView view(BillingPlanStore.Plan p) {
        PlanCatalogService.PriceView v = catalog.view(p);
        BillingPlanStore.Quotas q = p.quotas();
        return new PlanView(p.id(), p.code(), p.name(), p.kind(), p.maxUsers(), p.monthlyPriceCents(), v.annualPriceCents(), p.annualAllowed(), p.active(),
                p.sortOrder(), p.description(), p.paypalPlanMonthlyId() != null, p.paypalPlanAnnualId() != null,
                q.aiCallsMonth(), q.meetingMinutesMonth(), q.recordingMinutesMonth(), q.transcriptionMinutesMonth(), q.videoGb(), q.commissionPct(), q.customDomain());
    }

    static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
