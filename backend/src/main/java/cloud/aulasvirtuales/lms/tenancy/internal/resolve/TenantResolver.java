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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class TenantResolver implements TenantLookup {

    private final TenantRepository tenants;
    private final TenantDomainRepository domains;
    private final TenancyProperties props;
    /** host → tenantId; se guarda TenantContext.PLATFORM como "no existe" para cachear negativos. */
    private final Cache<String, UUID> hostCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(50_000).build();
    /** Como {@code hostCache} pero para la verificación pública (activas y suspendidas): caché aparte para no mezclar los dos criterios. */
    private final Cache<String, UUID> verificationHostCache = Caffeine.newBuilder()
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
        UUID id = hostCache.get(host, h -> domains.findVerifiedByHostname(h)
                .filter(d -> d.getTenant().getStatus() == TenantStatus.ACTIVE)
                .map(d -> d.getTenant().getId())
                .orElse(TenantContext.PLATFORM));
        return TenantContext.PLATFORM.equals(id) ? Optional.empty() : Optional.of(id);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> resolveHostForVerification(String host) {
        if (host.isEmpty() || isPlatformHost(host)) return Optional.empty();
        UUID id = verificationHostCache.get(host, h -> domains.findVerifiedByHostname(h)
                .filter(d -> d.getTenant().getStatus() == TenantStatus.ACTIVE || d.getTenant().getStatus() == TenantStatus.SUSPENDED)
                .map(d -> d.getTenant().getId())
                .orElse(TenantContext.PLATFORM));
        return TenantContext.PLATFORM.equals(id) ? Optional.empty() : Optional.of(id);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> activeTenantIds() {
        return tenants.activeIds();
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> verifiedCustomHostnames() {
        return domains.verifiedCustomHostnames();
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

    @Override
    public void evict(UUID tenantId) {
        infoCache.invalidate(tenantId);
        hostCache.invalidateAll();
        verificationHostCache.invalidateAll();
    }

    /**
     * Invalida las cachés tras el commit de la transacción en curso (si la hay): evict dentro de la transacción
     * permitiría a una lectura concurrente volver a cachear el estado anterior antes de que se confirme el cambio.
     */
    public void evictAfterCommit(UUID tenantId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() { evict(tenantId); }
            });
        } else {
            evict(tenantId);
        }
    }

    /** Proyección directa de la entidad (sin pasar por la caché): útil para responder con estado aún no confirmado. */
    public TenantInfo toInfo(Tenant t) {
        String primary = domains.findByTenantIdOrderByCreatedAt(t.getId()).stream()
                .filter(TenantDomain::isPrimary).map(TenantDomain::getHostname).findFirst()
                .orElse(t.getSlug() + "." + props.baseDomain());
        return new TenantInfo(t.getId(), t.getSlug(), t.getName(), t.getStatus(), t.getDefaultLocale(),
                List.copyOf(t.getSupportedLocales()), Map.copyOf(t.getSettings()), primary);
    }
}
