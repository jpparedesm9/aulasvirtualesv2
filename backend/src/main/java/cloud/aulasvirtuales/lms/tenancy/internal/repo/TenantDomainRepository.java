package cloud.aulasvirtuales.lms.tenancy.internal.repo;

import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TenantDomainRepository extends JpaRepository<TenantDomain, UUID> {
    Optional<TenantDomain> findByHostname(String hostname);
    boolean existsByHostname(String hostname);
    List<TenantDomain> findByTenantIdOrderByCreatedAt(UUID tenantId);
}
