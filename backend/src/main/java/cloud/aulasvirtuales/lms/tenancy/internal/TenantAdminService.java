package cloud.aulasvirtuales.lms.tenancy.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.TenantResolver;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class TenantAdminService {

    private static final Set<String> ALLOWED_SETTINGS = Set.of("password", "lockout");
    private static final Set<String> LOCALES = Set.of("es", "en");

    private final TenantRepository tenants;
    private final TenantResolver resolver;

    public TenantAdminService(TenantRepository tenants, TenantResolver resolver) {
        this.tenants = tenants;
        this.resolver = resolver;
    }

    public TenantInfo updateSettings(String name, String defaultLocale, List<String> supportedLocales, Map<String, Object> settings) {
        Tenant t = tenants.findById(TenantContext.require()).orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
        if (name != null && !name.isBlank()) t.rename(name.trim());
        if (supportedLocales != null) {
            if (supportedLocales.isEmpty() || !LOCALES.containsAll(supportedLocales)) throw new DomainException(ErrorCode.VALIDATION);
            t.setSupportedLocales(supportedLocales);
        }
        if (defaultLocale != null) {
            if (!t.getSupportedLocales().contains(defaultLocale)) throw new DomainException(ErrorCode.VALIDATION);
            t.setDefaultLocale(defaultLocale);
        }
        if (settings != null) {
            if (!ALLOWED_SETTINGS.containsAll(settings.keySet())) throw new DomainException(ErrorCode.VALIDATION);
            t.setSettings(settings);
        }
        tenants.flush();
        resolver.evict(t.getId());
        return resolver.byId(t.getId()).orElseThrow();
    }

    @Transactional(readOnly = true)
    public Page<TenantInfo> listAll(Pageable pageable) {
        return tenants.findAll(pageable).map(t -> resolver.byId(t.getId()).orElseThrow());
    }

    public TenantInfo setStatus(UUID tenantId, TenantStatus status) {
        Tenant t = tenants.findById(tenantId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        t.setStatus(status);
        tenants.flush();
        resolver.evict(tenantId);
        return resolver.byId(tenantId).orElseThrow();
    }
}
