package cloud.aulasvirtuales.lms.site.internal.web;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.site.internal.MaintenanceService;
import cloud.aulasvirtuales.lms.site.internal.web.SiteDtos.MaintenanceRequest;
import cloud.aulasvirtuales.lms.site.internal.web.SiteDtos.MaintenanceView;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Ajustes del modo mantenimiento de la institución (spec §6). La retención de plataforma es de solo lectura aquí. */
@RestController
@RequestMapping("/api/tenant/site/maintenance")
@PreAuthorize("@perm.has('tenant:maintenance:manage')")
public class SiteMaintenanceController {

    private final MaintenanceService maintenance;
    private final PlatformSettings settings;

    public SiteMaintenanceController(MaintenanceService maintenance, PlatformSettings settings) {
        this.maintenance = maintenance;
        this.settings = settings;
    }

    @GetMapping
    public MaintenanceView get() { return dto(maintenance.current()); }

    @PutMapping
    public MaintenanceView put(@Valid @RequestBody MaintenanceRequest body) {
        UUID actor = AuthenticatedPrincipal.current().userId();
        MaintenanceService.Settings s = maintenance.update(new MaintenanceService.Update(body.enabled(), body.title(), body.message(),
                body.startsAt(), body.endsAt(), Boolean.TRUE.equals(body.showEndsAt())), actor);
        settings.recordAudit(actor, "site.maintenance.update", null, "tenant=" + TenantContext.require() + " enabled=" + s.enabled()
                + " active=" + s.active() + " startsAt=" + s.startsAt() + " endsAt=" + s.endsAt());
        return dto(s);
    }

    private static MaintenanceView dto(MaintenanceService.Settings s) {
        return new MaintenanceView(s.enabled(), s.title(), s.message(), s.startsAt(), s.endsAt(), s.showEndsAt(), s.platformHold(),
                s.platformHoldMessage(), s.active());
    }
}
