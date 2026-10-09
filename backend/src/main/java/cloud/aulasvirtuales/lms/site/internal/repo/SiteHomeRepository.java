package cloud.aulasvirtuales.lms.site.internal.repo;

import cloud.aulasvirtuales.lms.site.internal.domain.SiteHomeEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SiteHomeRepository extends JpaRepository<SiteHomeEntity, UUID> {

    /** Fila de la institución con bloqueo de escritura: serializa guardar, publicar, restaurar y descartar. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from SiteHomeEntity h where h.id = :id")
    Optional<SiteHomeEntity> lockById(@Param("id") UUID id);

    /** Crea la fila con el borrador vacío si no existe (idempotente ante dos primeras peticiones simultáneas). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "insert into site_home(tenant_id, draft) values (:id, cast(:draft as jsonb)) on conflict (tenant_id) do nothing",
            nativeQuery = true)
    void insertIfAbsent(@Param("id") UUID id, @Param("draft") String draft);
}
