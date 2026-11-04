package cloud.aulasvirtuales.lms.material.internal.web;

import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.material.internal.QuotaService;
import cloud.aulasvirtuales.lms.material.internal.domain.TenantQuota;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.MeetingsDto;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.MeetingsUpdate;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.QuotaDefaultsDto;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.TenantQuotaDto;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.TenantQuotaUpdate;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.VideoProviderDto;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.VideoProviderUpdate;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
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
        return new QuotaDefaultsDto(d.fileBytesLimit(), d.maxFileBytes(), d.videoBytesLimit(), d.maxVideoBytes());
    }

    @PutMapping("/material/quota-defaults")
    public QuotaDefaultsDto updateDefaults(@Valid @RequestBody QuotaDefaultsDto body) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(SettingKeys.MATERIAL_DEFAULT_FILE_BYTES_LIMIT, Long.toString(body.fileBytesLimit()));
        values.put(SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES, Long.toString(body.maxFileBytes()));
        if (body.videoBytesLimit() != null) values.put(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, Long.toString(body.videoBytesLimit()));
        if (body.maxVideoBytes() != null) values.put(SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES, Long.toString(body.maxVideoBytes()));
        settings.update(actor(), values);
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
            quotas.saveOverride(body.fileBytesLimit(), body.maxFileBytes(), body.videoBytesLimit(), body.maxVideoBytes());
            return view(tenantId);
        });
        settings.recordAudit(actor(), "material.quota.update", null, "tenant=" + tenantId + " file=" + body.fileBytesLimit()
                + " max=" + body.maxFileBytes() + " video=" + body.videoBytesLimit() + " maxVideo=" + body.maxVideoBytes());
        return out;
    }

    @GetMapping("/tenants/{tenantId}/video-provider")
    public VideoProviderDto videoProvider(@PathVariable UUID tenantId) {
        requireTenant(tenantId);
        return TenantContext.runAs(tenantId, () -> videoProviderView(tenantId));
    }

    /** Endpoint propio (no el PUT de cuotas, que reemplaza los cuatro límites); auditado. */
    @PutMapping("/tenants/{tenantId}/video-provider")
    public VideoProviderDto updateVideoProvider(@PathVariable UUID tenantId, @Valid @RequestBody VideoProviderUpdate body) {
        requireTenant(tenantId);
        VideoProviderDto out = TenantContext.runAs(tenantId, () -> {
            quotas.setVideoProvider(body.videoProvider());
            return videoProviderView(tenantId);
        });
        settings.recordAudit(actor(), "material.video_provider.update", null, "tenant=" + tenantId + " provider=" + (body.videoProvider() == null ? "default" : body.videoProvider()));
        return out;
    }

    @GetMapping("/tenants/{tenantId}/meetings")
    public MeetingsDto meetings(@PathVariable UUID tenantId) {
        requireTenant(tenantId);
        return TenantContext.runAs(tenantId, () -> new MeetingsDto(tenantId, quotas.meetingsEnabled()));
    }

    /** Interruptor de reuniones por institución; auditado. No comprueba que RealtimeKit esté configurado: eso lo hace el calendario al entrar. */
    @PutMapping("/tenants/{tenantId}/meetings")
    public MeetingsDto updateMeetings(@PathVariable UUID tenantId, @RequestBody MeetingsUpdate body) {
        requireTenant(tenantId);
        MeetingsDto out = TenantContext.runAs(tenantId, () -> {
            quotas.setMeetingsEnabled(body.enabled());
            return new MeetingsDto(tenantId, quotas.meetingsEnabled());
        });
        settings.recordAudit(actor(), "calendar.meetings.update", null, "tenant=" + tenantId + " enabled=" + body.enabled());
        return out;
    }

    private VideoProviderDto videoProviderView(UUID tenantId) {
        return new VideoProviderDto(tenantId, quotas.videoProviderOverride().orElse(null), quotas.videoDestination(), quotas.bunnyConfigured(),
                quotas.videoServiceConfigured(), quotas.s3MaxVideoBytes(), quotas.videoServiceMaxVideoBytes());
    }

    private TenantQuotaDto view(UUID tenantId) {
        QuotaView q = quotas.current();
        TenantQuota o = quotas.override().orElse(null);
        return new TenantQuotaDto(tenantId, o == null ? null : o.getFileBytesLimit(), o == null ? null : o.getMaxFileBytes(),
                q.fileBytesLimit(), q.maxFileBytes(), q.fileBytesUsed(),
                o == null ? null : o.getVideoBytesLimit(), o == null ? null : o.getMaxVideoBytes(),
                q.videoBytesLimit(), q.maxVideoBytes(), q.videoBytesUsed());
    }

    private void requireTenant(UUID tenantId) {
        if (tenants.byId(tenantId).isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
