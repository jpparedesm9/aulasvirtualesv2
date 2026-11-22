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
 * Implementación de {@link TenantLookup} con tres cachés de 60 segundos: host a institución (activas), host a institución para la
 * verificación de certificados (activas y suspendidas) e información por institución. Las cachés de host guardan también el "no existe"
 * (con {@code TenantContext.PLATFORM} como centinela). Como pueden tardar hasta 60 s en reflejar un cambio hecho en otra réplica, las
 * modificaciones locales llaman a {@link #evict(UUID)} o, mejor, a {@link #evictAfterCommit(UUID)}.
 */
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

    /**
     * Las lecturas con caché abren transacción solo al fallar la caché: anotarlas con {@code @Transactional} tomaba una conexión del
     * pool (y los {@code set_config} de la RLS) en cada petición aunque la respuesta ya estuviera en memoria. REQUIRED: si el llamador
     * ya tiene transacción, se une a ella.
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

    /** La institución dueña del host verificado si su estado está entre los admitidos; si no, {@code PLATFORM} («no existe»). */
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
     * Invalida las cachés tras el commit de la transacción en curso (si la hay): evict dentro de la transacción
     * permitiría a una lectura concurrente volver a cachear el estado anterior antes de que se confirme el cambio. Sin transacción activa las invalida al instante. Descarta todas las cachés de host, no solo
     * las de la institución.
     *
     * Parameters:
     *
     *    tenantId - Institución modificada.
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
     * Proyección directa de la entidad (sin pasar por la caché): útil para responder con estado aún no confirmado.
     *
     * Parameters:
     *
     *    t - Entidad de la institución.
     *
     * Returns:
     *
     *    Su información, con el dominio primario o, si no hay, el subdominio bajo el dominio base.
     */
    public TenantInfo toInfo(Tenant t) {
        String primary = domains.findByTenantIdOrderByCreatedAt(t.getId()).stream()
                .filter(TenantDomain::isPrimary).map(TenantDomain::getHostname).findFirst()
                .orElse(t.getSlug() + "." + props.baseDomain());
        return new TenantInfo(t.getId(), t.getSlug(), t.getName(), t.getStatus(), t.getDefaultLocale(),
                List.copyOf(t.getSupportedLocales()), Map.copyOf(t.getSettings()), primary);
    }
}
