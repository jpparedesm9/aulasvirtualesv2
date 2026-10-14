package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore;
import cloud.aulasvirtuales.lms.billing.internal.BillingSettings;
import cloud.aulasvirtuales.lms.billing.internal.PlanCatalogService;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.BillingSettingsUpdate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.BillingSettingsView;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanCreate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanUpdate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Portal: planes, ajustes de cobros (y, en tareas posteriores, suscripciones, pagos y cupones). Toda mutación audita. */
@RestController
@RequestMapping("/api/platform/billing")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformBillingController {

    private final PlanCatalogService catalog;
    private final BillingPlanStore plans;
    private final BillingSettings settings;
    private final PlatformSettings platformSettings;

    public PlatformBillingController(PlanCatalogService catalog, BillingPlanStore plans, BillingSettings settings, PlatformSettings platformSettings) {
        this.catalog = catalog;
        this.plans = plans;
        this.settings = settings;
        this.platformSettings = platformSettings;
    }

    @GetMapping("/settings")
    public BillingSettingsView getSettings() {
        return new BillingSettingsView(settings.annualDiscountPct(), settings.graceDays(), settings.salesContactUrl().orElse(null), settings.payoutFeePct());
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

    private PlanView view(BillingPlanStore.Plan p) {
        PlanCatalogService.PriceView v = catalog.view(p);
        return new PlanView(p.id(), p.code(), p.name(), p.kind(), p.maxUsers(), p.monthlyPriceCents(), v.annualPriceCents(), p.annualAllowed(), p.active(),
                p.sortOrder(), p.description(), p.paypalPlanMonthlyId() != null, p.paypalPlanAnnualId() != null);
    }

    static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
