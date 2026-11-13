package cloud.aulasvirtuales.lms.tenancy.internal.repo;

import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface TenantRepository extends JpaRepository<Tenant, UUID> {
    /** Fila bloqueada para escritura: serializa las lecturas-modificaciones-escrituras de los ajustes. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Tenant t where t.id = :id")
    Optional<Tenant> findForUpdate(@org.springframework.data.repository.query.Param("id") UUID id);

    Optional<Tenant> findBySlug(String slug);
    boolean existsBySlug(String slug);

    @Query("select t.id from Tenant t where t.status = cloud.aulasvirtuales.lms.tenancy.TenantStatus.ACTIVE order by t.createdAt")
    List<UUID> activeIds();
}
