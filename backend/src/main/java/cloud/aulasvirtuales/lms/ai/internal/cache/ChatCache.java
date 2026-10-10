package cloud.aulasvirtuales.lms.ai.internal.cache;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Respuestas deterministas por institución (ai_chat_cache, RLS). Solo la escribe el gateway y solo para temperature = 0. */
@Component
public class ChatCache {

    public record Hit(String content, int promptTokens, int completionTokens) { }

    private final JdbcTemplate jdbc;

    public ChatCache(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional
    public Optional<Hit> get(UUID tenantId, byte[] key) {
        var rows = jdbc.query("""
                UPDATE ai_chat_cache SET hits = hits + 1
                 WHERE tenant_id = ? AND cache_key = ? AND expires_at > now()
                 RETURNING content, prompt_tokens, completion_tokens""",
                (rs, i) -> new Hit(rs.getString(1), rs.getInt(2), rs.getInt(3)), tenantId, key);
        return rows.stream().findFirst();
    }

    @Transactional
    public void put(UUID tenantId, byte[] key, String modelKey, String content, int promptTokens, int completionTokens, Duration ttl) {
        if (ttl.isZero() || ttl.isNegative() || content == null || content.isBlank()) return;
        jdbc.update("""
                INSERT INTO ai_chat_cache (cache_key, tenant_id, model_key, content, prompt_tokens, completion_tokens, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, cache_key) DO UPDATE SET content = excluded.content, prompt_tokens = excluded.prompt_tokens,
                  completion_tokens = excluded.completion_tokens, expires_at = excluded.expires_at, created_at = now(), hits = 0""",
                key, tenantId, modelKey, content, promptTokens, completionTokens, Timestamp.from(Instant.now().plus(ttl)));
    }

    /**
     * Con FORCE ROW LEVEL SECURITY un DELETE sin app.tenant_id no ve filas: el barrido se hace por institución
     * (AiJobs recorre TenantContext.runAs por cada una), como MediaScheduler.poll().
     */
    @Transactional
    public int sweepCurrentTenant() {
        return jdbc.update("DELETE FROM ai_chat_cache WHERE expires_at <= now()");
    }
}
