package cloud.aulasvirtuales.lms.auth.internal.repo;

import cloud.aulasvirtuales.lms.auth.internal.domain.RefreshToken;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {
    Optional<RefreshToken> findByTokenHash(String tokenHash);

    Optional<RefreshToken> findFirstByUserIdOrderByCreatedAtDesc(UUID userId);

    /**
     * Instante en que el token fue rotado (revoked_at con replaced_by informado), leído de la BD sin pasar por la
     * entidad cacheada. Vacío si el token no se rotó (logout, revocación masiva) o aún no consta el reemplazo.
     */
    @Query("select t.revokedAt from RefreshToken t where t.id = :id and t.replacedBy is not null")
    Optional<Instant> findRotatedAt(@Param("id") UUID id);

    /** Reclamo atómico: solo uno de varios refresh concurrentes con el mismo token obtiene 1. */
    @Modifying
    @Query("update RefreshToken t set t.revokedAt = :now where t.id = :id and t.revokedAt is null")
    int claim(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying
    @Query("update RefreshToken t set t.replacedBy = :next where t.id = :id")
    int markReplaced(@Param("id") UUID id, @Param("next") UUID next);

    @Modifying
    @Query("update RefreshToken t set t.revokedAt = :now where t.userId = :userId and t.revokedAt is null")
    int revokeAllForUser(@Param("userId") UUID userId, @Param("now") Instant now);

    @Modifying
    @Query("update RefreshToken t set t.revokedAt = :now where t.familyId = :family and t.revokedAt is null")
    int revokeFamily(@Param("family") UUID family, @Param("now") Instant now);
}
