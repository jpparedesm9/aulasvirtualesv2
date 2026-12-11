package cloud.aulasvirtuales.lms.designer.internal.web;

import cloud.aulasvirtuales.lms.designer.internal.DesignerAccessStore;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Class: PlatformDesignerController
 *
 * Platform console endpoint that turns the class designer on or off for one institution. Every change is audited as
 * {@code designer.access.update}; an unknown institution is a 404.
 */
@RestController
@RequestMapping("/api/platform/tenants/{tenantId}/designer")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformDesignerController {

    /** Request body of the switch. */
    public record DesignerSwitchRequest(@NotNull Boolean enabled) { }

    /** State of the switch for an institution. */
    public record DesignerSwitchView(UUID tenantId, boolean enabled) { }

    private final DesignerAccessStore access;
    private final PlatformSettings settings;
    private final TenantLookup tenants;

    public PlatformDesignerController(DesignerAccessStore access, PlatformSettings settings, TenantLookup tenants) {
        this.access = access;
        this.settings = settings;
        this.tenants = tenants;
    }

    @GetMapping
    public DesignerSwitchView get(@PathVariable UUID tenantId) {
        requireTenant(tenantId);
        return new DesignerSwitchView(tenantId, TenantContext.runAs(tenantId, access::isEnabled));
    }

    @PutMapping
    public DesignerSwitchView put(@PathVariable UUID tenantId, @Valid @RequestBody DesignerSwitchRequest body) {
        requireTenant(tenantId);
        UUID actor = AuthenticatedPrincipal.current().userId();
        boolean enabled = body.enabled();
        TenantContext.runAs(tenantId, () -> access.setEnabled(enabled, actor));
        settings.recordAudit(actor, "designer.access.update", null, "tenant=" + tenantId + " enabled=" + enabled);
        return new DesignerSwitchView(tenantId, enabled);
    }

    private void requireTenant(UUID tenantId) {
        if (tenants.byId(tenantId).isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
    }
}
