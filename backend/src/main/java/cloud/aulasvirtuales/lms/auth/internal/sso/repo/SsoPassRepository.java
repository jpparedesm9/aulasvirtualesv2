package cloud.aulasvirtuales.lms.auth.internal.sso.repo;

import cloud.aulasvirtuales.lms.auth.internal.sso.domain.SsoPass;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface SsoPassRepository extends JpaRepository<SsoPass, String> {

    /** Marca {@code used_at} solo si el pase es de esa institución, no se usó y no caducó; devuelve el pase o nada, en una sentencia. */
    @Transactional
    @Query(value = """
            UPDATE sso_pass SET used_at = :now
             WHERE pass_hash = :passHash AND tenant_id = :tenantId AND used_at IS NULL AND expires_at > :now
            RETURNING *""", nativeQuery = true)
    Optional<SsoPass> consume(@Param("passHash") String passHash, @Param("tenantId") UUID tenantId, @Param("now") Instant now);

    @Transactional
    @Modifying
    @Query("delete from SsoPass p where p.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);
}
