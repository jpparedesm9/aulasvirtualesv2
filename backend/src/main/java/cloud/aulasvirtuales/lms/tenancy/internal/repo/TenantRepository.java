package cloud.aulasvirtuales.lms.tenancy.internal.repo;

import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TenantRepository extends JpaRepository<Tenant, UUID> {
    Optional<Tenant> findBySlug(String slug);
    boolean existsBySlug(String slug);

    @Query("select t.id from Tenant t where t.status = cloud.aulasvirtuales.lms.tenancy.TenantStatus.ACTIVE order by t.createdAt")
    List<UUID> activeIds();
}
