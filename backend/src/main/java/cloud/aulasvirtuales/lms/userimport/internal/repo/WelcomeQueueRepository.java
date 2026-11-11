package cloud.aulasvirtuales.lms.userimport.internal.repo;

import cloud.aulasvirtuales.lms.userimport.internal.domain.WelcomeQueueEntry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WelcomeQueueRepository extends JpaRepository<WelcomeQueueEntry, UUID> {
    /** Ids de las {@code limit} bienvenidas pendientes más antiguas de la institución del contexto (sin bloquear). */
    @Query(value = "SELECT id FROM welcome_queue WHERE status = 'PENDING' ORDER BY created_at, id LIMIT :limit", nativeQuery = true)
    List<UUID> oldestPendingIds(@Param("limit") int limit);

    /**
     * Bloquea la entrada hasta el fin de la transacción si sigue pendiente. {@code SKIP LOCKED}: vacío al instante si otra réplica la
     * está entregando, que así no la entrega dos veces.
     */
    @Query(value = "SELECT * FROM welcome_queue WHERE id = :id AND status = 'PENDING' FOR UPDATE SKIP LOCKED", nativeQuery = true)
    Optional<WelcomeQueueEntry> lockPending(@Param("id") UUID id);

    /** Cuántas entradas tiene el trabajo por estado: filas {@code [status, count]}. */
    @Query(value = "SELECT status, count(*) FROM welcome_queue WHERE job_id = :jobId GROUP BY status", nativeQuery = true)
    List<Object[]> countByStatusOfJob(@Param("jobId") UUID jobId);

    /** Borra las entradas ya terminadas (entregadas, saltadas o fallidas) creadas antes de {@code cutoff}; las pendientes nunca. */
    @Modifying
    @Query("delete from WelcomeQueueEntry e where e.status <> cloud.aulasvirtuales.lms.userimport.internal.domain.WelcomeQueueEntry.Status.PENDING and e.createdAt < :cutoff")
    int deleteFinishedBefore(@Param("cutoff") Instant cutoff);
}
