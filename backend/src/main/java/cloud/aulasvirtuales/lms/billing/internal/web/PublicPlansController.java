package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.AddonPackStore;
import cloud.aulasvirtuales.lms.billing.internal.BillingSettings;
import cloud.aulasvirtuales.lms.billing.internal.PlanCatalogService;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PublicPlans;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Planes activos con precios para la landing y la pantalla de la institución. Válido en cualquier host (la landing es el apex). */
@RestController
public class PublicPlansController {
    private final PlanCatalogService catalog;
    private final BillingSettings settings;
    private final AddonPackStore packs;

    public PublicPlansController(PlanCatalogService catalog, BillingSettings settings, AddonPackStore packs) {
        this.catalog = catalog;
        this.settings = settings;
        this.packs = packs;
    }

    @GetMapping("/api/public/plans")
    public ResponseEntity<PublicPlans> plans() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePublic())
                .body(new PublicPlans(catalog.publicPlans(), settings.annualDiscountPct(), settings.annualFreeMonths(), settings.salesContactUrl().orElse(null),
                        packs.active().stream().map(PlatformBillingController::packView).toList()));
    }
}
