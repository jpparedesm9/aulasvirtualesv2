package cloud.aulasvirtuales.lms.site.internal.web;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.site.internal.MaintenanceService;
import cloud.aulasvirtuales.lms.site.internal.web.SiteDtos.PlatformHoldRequest;
import cloud.aulasvirtuales.lms.site.internal.web.SiteDtos.PlatformHoldView;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Retención de plataforma: pone a una institución en mantenimiento sin que su administrador pueda levantarla (spec §6). */
@RestController
@RequestMapping("/api/platform/tenants/{tenantId}/maintenance")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformMaintenanceController {

    private final MaintenanceService maintenance;
    private final PlatformSettings settings;
    private final TenantLookup tenants;

    public PlatformMaintenanceController(MaintenanceService maintenance, PlatformSettings settings, TenantLookup tenants) {
        this.maintenance = maintenance;
        this.settings = settings;
        this.tenants = tenants;
    }

    @GetMapping
    public PlatformHoldView get(@PathVariable UUID tenantId) {
        requireTenant(tenantId);
        return dto(TenantContext.runAs(tenantId, maintenance::hold));
    }

    @PutMapping
    public PlatformHoldView put(@PathVariable UUID tenantId, @Valid @RequestBody PlatformHoldRequest body) {
        requireTenant(tenantId);
        UUID actor = AuthenticatedPrincipal.current().userId();
        MaintenanceService.HoldState out = TenantContext.runAs(tenantId, () -> maintenance.setHold(body.hold(), body.message()));
        settings.recordAudit(actor, "site.maintenance.platform_hold", null, "tenant=" + tenantId + " hold=" + out.hold());
        return dto(out);
    }

    private void requireTenant(UUID tenantId) {
        if (tenants.byId(tenantId).isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
    }

    private static PlatformHoldView dto(MaintenanceService.HoldState s) { return new PlatformHoldView(s.hold(), s.message()); }
}
