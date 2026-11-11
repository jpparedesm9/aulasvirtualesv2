package cloud.aulasvirtuales.lms.userimport.internal.repo;

import cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportJob;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserImportJobRepository extends JpaRepository<UserImportJob, UUID> {

    /** El trabajo pendiente o en curso de la institución del contexto (hay como mucho uno). */
    @Query("""
            select j from UserImportJob j
            where j.status in (cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportJob.Status.PENDING, cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportJob.Status.RUNNING)
            order by j.createdAt""")
    List<UserImportJob> findActive();

    /** Bloquea el trabajo hasta el fin de la transacción: los pasos de una persona en dos réplicas no se pisan los contadores. */
    @Query(value = "SELECT * FROM user_import_job WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<UserImportJob> lock(@Param("id") UUID id);

    /** Bloquea el trabajo activo de la institución del contexto (vacío si no hay ninguno). */
    @Query(value = """
            SELECT * FROM user_import_job WHERE status IN ('PENDING', 'RUNNING') ORDER BY created_at LIMIT 1 FOR UPDATE""", nativeQuery = true)
    Optional<UserImportJob> lockActive();

    /** Los creados desde {@code since} y el activo, aunque sea anterior; más recientes primero. */
    @Query("""
            select j from UserImportJob j
            where j.createdAt >= :since or j.status in (cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportJob.Status.PENDING, cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportJob.Status.RUNNING)
            order by j.createdAt desc""")
    List<UserImportJob> recent(@Param("since") Instant since);

    /** Borra los trabajos terminados creados antes de {@code cutoff} (sus filas caen en cascada); los activos nunca. */
    @Modifying
    @Query("""
            delete from UserImportJob j
            where j.status in (cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportJob.Status.COMPLETED, cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportJob.Status.FAILED) and j.createdAt < :cutoff""")
    int deleteFinishedBefore(@Param("cutoff") Instant cutoff);
}
