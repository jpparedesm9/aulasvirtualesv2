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
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: TenantResolver
 *
 * Implementation of {@link TenantLookup} with three 60-second caches: host to institution (active), host to institution for
 * certificate verification (active and suspended) and information per institution. The host caches also store "does not exist"
 * (with {@code TenantContext.PLATFORM} as a sentinel). Since they can take up to 60 s to reflect a change made on another replica, local
 * modifications call {@link #evict(UUID)} or, better, {@link #evictAfterCommit(UUID)}.
 */
@Component
public class TenantResolver implements TenantLookup {

    private final TenantRepository tenants;
    private final TenantDomainRepository domains;
    private final TenancyProperties props;
    /** host -> tenantId; TenantContext.PLATFORM is stored as "does not exist" to cache negatives. */
    private final Cache<String, UUID> hostCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(50_000).build();
    /** Like {@code hostCache} but for public verification (active and suspended): a separate cache so as not to mix the two criteria. */
    private final Cache<String, UUID> verificationHostCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(50_000).build();
    private final Cache<UUID, TenantInfo> infoCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(10_000).build();

    /**
     * Cached reads open a transaction only when the cache misses: annotating them with {@code @Transactional} took a pool connection
     * (and the RLS {@code set_config} calls) on every request even though the answer was already in memory. REQUIRED: if the caller
     * already has a transaction, it joins it.
     */
    private final TransactionTemplate readTx;

    public TenantResolver(TenantRepository tenants, TenantDomainRepository domains, TenancyProperties props,
                          PlatformTransactionManager txManager) {
        this.tenants = tenants;
        this.domains = domains;
        this.props = props;
        this.readTx = new TransactionTemplate(txManager);
        this.readTx.setReadOnly(true);
    }

    @Override
    public boolean isPlatformHost(String host) {
        return props.isPlatformHost(host);
    }

    @Override
    public Optional<UUID> resolveHost(String host) {
        if (host.isEmpty() || isPlatformHost(host)) return Optional.empty();
        UUID id = hostCache.get(host, h -> tenantOfHost(h, Set.of(TenantStatus.ACTIVE)));
        return TenantContext.PLATFORM.equals(id) ? Optional.empty() : Optional.of(id);
    }

    @Override
    public Optional<UUID> resolveHostForVerification(String host) {
        if (host.isEmpty() || isPlatformHost(host)) return Optional.empty();
        UUID id = verificationHostCache.get(host, h -> tenantOfHost(h, Set.of(TenantStatus.ACTIVE, TenantStatus.SUSPENDED)));
        return TenantContext.PLATFORM.equals(id) ? Optional.empty() : Optional.of(id);
    }

    /** The institution that owns the verified host if its status is among the admitted ones; otherwise, {@code PLATFORM} («does not exist»). */
    private UUID tenantOfHost(String host, Set<TenantStatus> admitted) {
        return readTx.execute(status -> domains.findVerifiedByHostname(host)
                .filter(d -> admitted.contains(d.getTenant().getStatus()))
                .map(d -> d.getTenant().getId())
                .orElse(TenantContext.PLATFORM));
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
    public Optional<TenantInfo> byId(UUID tenantId) {
        TenantInfo cached = infoCache.getIfPresent(tenantId);
        if (cached != null) return Optional.of(cached);
        Optional<TenantInfo> loaded = readTx.execute(status -> tenants.findById(tenantId).map(this::toInfo));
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
     * Function: evictAfterCommit
     *
     * Invalidates the caches after the current transaction's commit (if there is one): evicting inside the transaction
     * would allow a concurrent read to cache the previous state again before the change is committed. With no active transaction it invalidates them immediately. It discards all the host caches, not only
     * the institution's.
     *
     * Parameters:
     *
     *    tenantId - Modified institution.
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

    /**
     * Function: toInfo
     *
     * Direct projection of the entity (without going through the cache): useful to respond with a not-yet-committed state.
     *
     * Parameters:
     *
     *    t - Institution entity.
     *
     * Returns:
     *
     *    Its information, with the primary domain or, if there is none, the subdomain under the base domain.
     */
    public TenantInfo toInfo(Tenant t) {
        String primary = domains.findByTenantIdOrderByCreatedAt(t.getId()).stream()
                .filter(TenantDomain::isPrimary).map(TenantDomain::getHostname).findFirst()
                .orElse(t.getSlug() + "." + props.baseDomain());
        return new TenantInfo(t.getId(), t.getSlug(), t.getName(), t.getStatus(), t.getDefaultLocale(),
                List.copyOf(t.getSupportedLocales()), Map.copyOf(t.getSettings()), primary);
    }
}
