package cloud.aulasvirtuales.lms.material.internal.web;

import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.material.internal.QuotaService;
import cloud.aulasvirtuales.lms.material.internal.domain.TenantQuota;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.QuotaDefaultsDto;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.TenantQuotaDto;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.TenantQuotaUpdate;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Cuotas de material desde el portal superadmin (spec §6 y §8). Las de una institución se leen y escriben en su contexto (RLS). */
@RestController
@RequestMapping("/api/platform")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformQuotaController {

    private final QuotaService quotas;
    private final PlatformSettings settings;
    private final TenantLookup tenants;

    public PlatformQuotaController(QuotaService quotas, PlatformSettings settings, TenantLookup tenants) {
        this.quotas = quotas;
        this.settings = settings;
        this.tenants = tenants;
    }

    @GetMapping("/material/quota-defaults")
    public QuotaDefaultsDto defaults() {
        QuotaService.Defaults d = quotas.defaults();
        return new QuotaDefaultsDto(d.fileBytesLimit(), d.maxFileBytes());
    }

    @PutMapping("/material/quota-defaults")
    public QuotaDefaultsDto updateDefaults(@Valid @RequestBody QuotaDefaultsDto body) {
        settings.update(actor(), Map.of(SettingKeys.MATERIAL_DEFAULT_FILE_BYTES_LIMIT, Long.toString(body.fileBytesLimit()),
                SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES, Long.toString(body.maxFileBytes())));
        return defaults();
    }

    @GetMapping("/tenants/{tenantId}/quota")
    public TenantQuotaDto tenantQuota(@PathVariable UUID tenantId) {
        requireTenant(tenantId);
        return TenantContext.runAs(tenantId, () -> view(tenantId));
    }

    @PutMapping("/tenants/{tenantId}/quota")
    public TenantQuotaDto updateTenantQuota(@PathVariable UUID tenantId, @Valid @RequestBody TenantQuotaUpdate body) {
        requireTenant(tenantId);
        TenantQuotaDto out = TenantContext.runAs(tenantId, () -> {
            quotas.saveFileOverride(body.fileBytesLimit(), body.maxFileBytes());
            return view(tenantId);
        });
        settings.recordAudit(actor(), "material.quota.update", null,
                "tenant=" + tenantId + " file=" + body.fileBytesLimit() + " max=" + body.maxFileBytes());
        return out;
    }

    private TenantQuotaDto view(UUID tenantId) {
        QuotaView q = quotas.current();
        TenantQuota o = quotas.override().orElse(null);
        return new TenantQuotaDto(tenantId, o == null ? null : o.getFileBytesLimit(), o == null ? null : o.getMaxFileBytes(),
                q.fileBytesLimit(), q.maxFileBytes(), q.fileBytesUsed());
    }

    private void requireTenant(UUID tenantId) {
        if (tenants.byId(tenantId).isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
