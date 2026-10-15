package cloud.aulasvirtuales.lms.ai.internal.usage;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Agregados de ai_call para el portal. */
@Component
public class AiUsageQueries {

    public record ModelUsage(AiProvider provider, String modelId, long calls, long promptTokens, long completionTokens, long cachedTokens,
                             BigDecimal costUsd, long fallbackCalls, long cacheCalls, long errorCalls, int p50LatencyMs, int p95LatencyMs,
                             int p95QueueMs) { }

    public record TenantUsage(UUID tenantId, long calls, BigDecimal costUsd) { }

    private final JdbcClient jdbc;

    public AiUsageQueries(DataSource dataSource) { this.jdbc = JdbcClient.create(dataSource); }

    public List<ModelUsage> byModel(int days) {
        return jdbc.sql("""
                SELECT provider, model_id, count(*), coalesce(sum(prompt_tokens),0), coalesce(sum(completion_tokens),0), coalesce(sum(cached_tokens),0),
                       coalesce(sum(cost_usd),0), count(*) FILTER (WHERE was_fallback AND outcome = 'OK'), count(*) FILTER (WHERE from_cache),
                       count(*) FILTER (WHERE outcome NOT IN ('OK','CACHE','BUSY','CIRCUIT_OPEN')),
                       coalesce(percentile_cont(0.5) WITHIN GROUP (ORDER BY latency_ms) FILTER (WHERE NOT from_cache), 0),
                       coalesce(percentile_cont(0.95) WITHIN GROUP (ORDER BY latency_ms) FILTER (WHERE NOT from_cache), 0),
                       coalesce(percentile_cont(0.95) WITHIN GROUP (ORDER BY queue_wait_ms), 0)
                  FROM ai_call WHERE at >= now() - make_interval(days => :days)
                 GROUP BY provider, model_id ORDER BY 7 DESC, 3 DESC""").param("days", clamp(days))
                .query((rs, i) -> new ModelUsage(AiProvider.valueOf(rs.getString(1)), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getLong(5),
                        rs.getLong(6), rs.getBigDecimal(7), rs.getLong(8), rs.getLong(9), rs.getLong(10), (int) rs.getDouble(11),
                        (int) rs.getDouble(12), (int) rs.getDouble(13))).list();
    }

    public List<TenantUsage> topTenants(int days, int limit) {
        return jdbc.sql("""
                SELECT tenant_id, count(*), coalesce(sum(cost_usd),0) FROM ai_call
                 WHERE at >= now() - make_interval(days => :days) AND tenant_id IS NOT NULL
                 GROUP BY tenant_id ORDER BY 3 DESC, 2 DESC LIMIT :limit""").param("days", clamp(days)).param("limit", Math.max(1, Math.min(limit, 100)))
                .query((rs, i) -> new TenantUsage(rs.getObject(1, UUID.class), rs.getLong(2), rs.getBigDecimal(3))).list();
    }

    private static int clamp(int days) { return Math.max(1, Math.min(days, 365)); }
}
