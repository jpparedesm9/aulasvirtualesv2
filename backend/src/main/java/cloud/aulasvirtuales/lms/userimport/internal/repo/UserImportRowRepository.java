package cloud.aulasvirtuales.lms.userimport.internal.repo;

import cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportRow;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserImportRowRepository extends JpaRepository<UserImportRow, UUID> {
    List<UserImportRow> findByJobIdOrderByLine(UUID jobId);

    /** Todas las filas de una persona del trabajo (también las ya cerradas), por línea: la revalidación necesita la primera. */
    List<UserImportRow> findByJobIdAndEmailKeyOrderByLine(UUID jobId, String emailKey);

    long countByJobIdAndStatus(UUID jobId, UserImportRow.Status status);

    long countByJobIdAndEmailKeyAndStatus(UUID jobId, String emailKey, UserImportRow.Status status);

    /** Las {@code limit} personas siguientes con filas pendientes, en el orden de su primera fila del archivo. */
    @Query(value = """
            SELECT email_key FROM user_import_row WHERE job_id = :jobId AND status = 'PENDING'
            GROUP BY email_key ORDER BY min(line) LIMIT :limit""", nativeQuery = true)
    List<String> nextPeople(@Param("jobId") UUID jobId, @Param("limit") int limit);

    /** Bloquea las filas pendientes de una persona; {@code SKIP LOCKED}: las que otra réplica tiene se dejan. */
    @Query(value = """
            SELECT * FROM user_import_row WHERE job_id = :jobId AND email_key = :emailKey AND status = 'PENDING'
            ORDER BY line FOR UPDATE SKIP LOCKED""", nativeQuery = true)
    List<UserImportRow> lockPendingOf(@Param("jobId") UUID jobId, @Param("emailKey") String emailKey);

    /** Bloquea la fila si sigue pendiente; vacío si ya se cerró o la tiene otra réplica. */
    @Query(value = "SELECT * FROM user_import_row WHERE id = :id AND status = 'PENDING' FOR UPDATE SKIP LOCKED", nativeQuery = true)
    Optional<UserImportRow> lockPending(@Param("id") UUID id);

    /** Cierra con error las filas aún pendientes de un trabajo que no puede seguir. */
    @Modifying
    @Query(value = """
            UPDATE user_import_row SET status = 'ERROR', outcome = 'ERROR', reason = :reason
            WHERE job_id = :jobId AND status = 'PENDING'""", nativeQuery = true)
    int failPending(@Param("jobId") UUID jobId, @Param("reason") String reason);
}
