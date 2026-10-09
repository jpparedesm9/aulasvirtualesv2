package cloud.aulasvirtuales.lms.site.internal.repo;

import cloud.aulasvirtuales.lms.site.internal.domain.SiteMaintenanceEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SiteMaintenanceRepository extends JpaRepository<SiteMaintenanceEntity, UUID> {

    /** Fila de la institución con bloqueo de escritura: serializa el PUT de la institución y el de la plataforma. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from SiteMaintenanceEntity m where m.id = :id")
    Optional<SiteMaintenanceEntity> lockById(@Param("id") UUID id);

    /** Crea la fila apagada si no existe (idempotente ante dos primeras peticiones simultáneas). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "insert into site_maintenance(tenant_id) values (:id) on conflict (tenant_id) do nothing", nativeQuery = true)
    void insertIfAbsent(@Param("id") UUID id);
}
