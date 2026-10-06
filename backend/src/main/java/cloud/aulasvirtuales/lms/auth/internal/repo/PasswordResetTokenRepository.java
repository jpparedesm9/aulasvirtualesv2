package cloud.aulasvirtuales.lms.auth.internal.repo;

import cloud.aulasvirtuales.lms.auth.internal.domain.PasswordResetToken;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PasswordResetTokenRepository extends JpaRepository<PasswordResetToken, UUID> {
    Optional<PasswordResetToken> findByTokenHash(String tokenHash);

    /** Consumo atómico: solo uno de varios confirm concurrentes con el mismo token obtiene 1 (y el token no debe estar vencido). */
    @Modifying
    @Query("update PasswordResetToken t set t.usedAt = :now where t.id = :id and t.usedAt is null and t.expiresAt > :now")
    int consume(@Param("id") UUID id, @Param("now") Instant now);

    /** Un solo token vigente por usuario: al pedir uno nuevo se anulan los anteriores sin usar. */
    @Modifying
    @Query("update PasswordResetToken t set t.usedAt = :now where t.userId = :userId and t.usedAt is null")
    int invalidateOutstanding(@Param("userId") UUID userId, @Param("now") Instant now);
}
