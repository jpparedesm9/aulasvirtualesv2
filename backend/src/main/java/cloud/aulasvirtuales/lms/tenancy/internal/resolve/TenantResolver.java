package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class TenantResolver implements TenantLookup {

    private final TenantRepository tenants;
    private final TenantDomainRepository domains;
    private final TenancyProperties props;
    /** host → tenantId; se guarda TenantContext.PLATFORM como "no existe" para cachear negativos. */
    private final Cache<String, UUID> hostCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(50_000).build();
    private final Cache<UUID, TenantInfo> infoCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(10_000).build();

    public TenantResolver(TenantRepository tenants, TenantDomainRepository domains, TenancyProperties props) {
        this.tenants = tenants;
        this.domains = domains;
        this.props = props;
    }

    @Override
    public boolean isPlatformHost(String host) {
        return props.isPlatformHost(host);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> resolveHost(String host) {
        if (host.isEmpty() || isPlatformHost(host)) return Optional.empty();
        UUID id = hostCache.get(host, h -> domains.findByHostname(h)
                .filter(TenantDomain::isVerified)
                .filter(d -> d.getTenant().getStatus() != TenantStatus.SUSPENDED)
                .map(d -> d.getTenant().getId())
                .orElse(TenantContext.PLATFORM));
        return TenantContext.PLATFORM.equals(id) ? Optional.empty() : Optional.of(id);
    }

    @Override
    public Optional<TenantInfo> current() {
        return TenantContext.current().filter(id -> !TenantContext.PLATFORM.equals(id)).flatMap(this::byId);
    }

    @Override
    public TenantInfo require() {
        return current().orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TenantInfo> byId(UUID tenantId) {
        TenantInfo cached = infoCache.getIfPresent(tenantId);
        if (cached != null) return Optional.of(cached);
        Optional<TenantInfo> loaded = tenants.findById(tenantId).map(this::toInfo);
        loaded.ifPresent(i -> infoCache.put(tenantId, i));
        return loaded;
    }

    public void evict(UUID tenantId) {
        infoCache.invalidate(tenantId);
        hostCache.invalidateAll();
    }

    private TenantInfo toInfo(Tenant t) {
        String primary = domains.findByTenantIdOrderByCreatedAt(t.getId()).stream()
                .filter(TenantDomain::isPrimary).map(TenantDomain::getHostname).findFirst()
                .orElse(t.getSlug() + "." + props.baseDomain());
        return new TenantInfo(t.getId(), t.getSlug(), t.getName(), t.getStatus(), t.getDefaultLocale(),
                List.copyOf(t.getSupportedLocales()), Map.copyOf(t.getSettings()), primary);
    }
}
