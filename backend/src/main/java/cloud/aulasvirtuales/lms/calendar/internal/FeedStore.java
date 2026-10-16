package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Enlace de suscripción al calendario: un hash SHA-256 por usuario (nunca el token). La RLS acota al tenant actual. */
@Component
public class FeedStore {
    /** Cada cuánto como mucho se escribe {@code last_used_at}: los suscriptores refrescan a menudo. */
    static final Duration TOUCH_EVERY = Duration.ofHours(1);

    public record Feed(UUID userId, Instant createdAt, Instant lastUsedAt) { }

    private final JdbcClient jdbc;
    public FeedStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Crea el enlace de {@code userId} o lo sustituye (rota): el hash anterior deja de servir y el uso se reinicia. */
    @Transactional
    public void replace(UUID userId, String tokenHash) {
        jdbc.sql("""
                INSERT INTO calendar_feed (tenant_id, user_id, token_hash)
                VALUES (:tenant, :user, :hash)
                ON CONFLICT (user_id) DO UPDATE SET token_hash = EXCLUDED.token_hash, created_at = now(), last_used_at = NULL""")
                .param("tenant", TenantContext.require()).param("user", userId).param("hash", tokenHash).update();
    }

    @Transactional(readOnly = true)
    public Optional<Feed> find(UUID userId) {
        return jdbc.sql("SELECT user_id, created_at, last_used_at FROM calendar_feed WHERE user_id = :u")
                .param("u", userId)
                .query((rs, i) -> new Feed(rs.getObject("user_id", UUID.class), rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        Optional.ofNullable(rs.getObject("last_used_at", OffsetDateTime.class)).map(OffsetDateTime::toInstant).orElse(null)))
                .optional();
    }

    /** El usuario dueño de ese hash en la institución actual (el de otra institución no se ve por la RLS). */
    @Transactional(readOnly = true)
    public Optional<UUID> userByHash(String tokenHash) {
        return jdbc.sql("SELECT user_id FROM calendar_feed WHERE token_hash = :h").param("h", tokenHash).query(UUID.class).optional();
    }

    /** Desactiva el enlace; {@code true} si había uno. */
    @Transactional
    public boolean delete(UUID userId) {
        return jdbc.sql("DELETE FROM calendar_feed WHERE user_id = :u").param("u", userId).update() > 0;
    }

    /** Anota el uso en {@code now} solo si no hay uso previo o fue hace más de una hora (una escritura por hora, no por petición). */
    @Transactional
    public void touch(UUID userId, Instant now) {
        jdbc.sql("""
                UPDATE calendar_feed SET last_used_at = :now
                 WHERE user_id = :u AND (last_used_at IS NULL OR last_used_at < :limit)""")
                .param("now", now.atOffset(ZoneOffset.UTC)).param("u", userId).param("limit", now.minus(TOUCH_EVERY).atOffset(ZoneOffset.UTC)).update();
    }
}
