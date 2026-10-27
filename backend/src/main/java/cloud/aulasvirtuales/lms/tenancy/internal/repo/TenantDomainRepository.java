package cloud.aulasvirtuales.lms.tenancy.internal.repo;

import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TenantDomainRepository extends JpaRepository<TenantDomain, UUID> {
    /**
     * Solo la fila VERIFIED dice a quién pertenece un hostname (como mucho una: índice único parcial). Varios tenants
     * pueden tener reclamos sin verificar del mismo hostname, así que no hay búsqueda de una sola fila por hostname a secas.
     */
    @Query("select d from TenantDomain d where d.hostname = ?1"
            + " and d.verificationStatus = cloud.aulasvirtuales.lms.tenancy.internal.domain.DomainVerificationStatus.VERIFIED")
    Optional<TenantDomain> findVerifiedByHostname(String hostname);
    /** Global (sin RLS): dominios propios verificados de instituciones activas, para los orígenes permitidos y el CORS del bucket (§3.8). */
    @Query("select distinct d.hostname from TenantDomain d where d.kind = cloud.aulasvirtuales.lms.tenancy.internal.domain.DomainKind.CUSTOM"
            + " and d.verificationStatus = cloud.aulasvirtuales.lms.tenancy.internal.domain.DomainVerificationStatus.VERIFIED"
            + " and d.tenant.status = cloud.aulasvirtuales.lms.tenancy.TenantStatus.ACTIVE order by d.hostname")
    List<String> verifiedCustomHostnames();
    boolean existsByHostname(String hostname);
    boolean existsByTenantIdAndHostname(UUID tenantId, String hostname);
    List<TenantDomain> findByTenantIdOrderByCreatedAt(UUID tenantId);
}
