package cloud.aulasvirtuales.lms.ai.internal.cache;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.internal.AiJobs;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class AiCacheTest extends AbstractIntegrationTest {

    @Autowired ChatCache chat;
    @Autowired EmbeddingCache embeddings;
    @Autowired AiJobs jobs;
    @Autowired TestFixtures fixtures;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txm;

    UUID a;
    UUID b;

    @BeforeEach
    void tenants() {
        a = fixtures.provision("ca").tenantId();
        b = fixtures.provision("cb").tenantId();
        jdbc.update("DELETE FROM ai_embedding_cache");
    }

    /** SQL directo con la RLS aplicada: sin app.tenant_id el rol de la app no ve filas de ai_chat_cache. */
    <T> T asTenant(UUID tenant, Supplier<T> sql) {
        return TenantContext.runAs(tenant, () -> new TransactionTemplate(txm).execute(status -> sql.get()));
    }

    @Test
    void chatCacheIsIsolatedByTenant() {
        byte[] key = CacheKeys.chat("M", List.of(), 10, false, Map.of());
        TenantContext.runAs(a, () -> chat.put(a, key, "M", "respuesta A", 10, 5, Duration.ofHours(1)));
        assertThat(TenantContext.runAs(a, () -> chat.get(a, key))).hasValueSatisfying(h -> {
            assertThat(h.content()).isEqualTo("respuesta A");
            assertThat(h.promptTokens()).isEqualTo(10);
        });
        assertThat(TenantContext.runAs(b, () -> chat.get(b, key))).isEmpty();
        assertThat(TenantContext.runAs(b, () -> chat.get(a, key))).as("RLS: B no ve la fila de A ni pidiéndola por id").isEmpty();
        assertThat(asTenant(a, () -> jdbc.queryForObject("SELECT hits FROM ai_chat_cache WHERE tenant_id = ?", Integer.class, a))).isEqualTo(1);
    }

    @Test
    void expiredChatEntriesAreInvisibleAndSwept() {
        byte[] key = CacheKeys.chat("M", List.of(), 11, false, Map.of());
        TenantContext.runAs(a, () -> chat.put(a, key, "M", "vieja", 1, 1, Duration.ofHours(1)));
        asTenant(a, () -> jdbc.update("UPDATE ai_chat_cache SET expires_at = now() - interval '1 minute' WHERE tenant_id = ?", a));
        assertThat(TenantContext.runAs(a, () -> chat.get(a, key))).isEmpty();
        jobs.sweep();
        assertThat(asTenant(a, () -> jdbc.queryForObject("SELECT count(*) FROM ai_chat_cache WHERE tenant_id = ?", Integer.class, a))).isZero();
    }

    @Test
    void embeddingCacheMixesHitsAndMissesKeepingOrder() {
        List<byte[]> keys = List.of(CacheKeys.embedding("E", 1024, Map.of(), "uno"), CacheKeys.embedding("E", 1024, Map.of(), "dos"), CacheKeys.embedding("E", 1024, Map.of(), "tres"));
        embeddings.put("E", List.of(keys.get(0), keys.get(2)), List.of(new float[] {1f, 1f}, new float[] {3f, 3f}), Duration.ofDays(1));
        Map<Integer, float[]> hits = embeddings.get("E", keys);
        assertThat(hits).containsOnlyKeys(0, 2);
        assertThat(hits.get(2)).containsExactly(3f, 3f);
        assertThat(embeddings.get("OTHER", keys)).isEmpty();
        jdbc.update("UPDATE ai_embedding_cache SET expires_at = now() - interval '1 minute'");
        assertThat(embeddings.get("E", keys)).isEmpty();
        assertThat(jobs.sweep()).isGreaterThanOrEqualTo(2);
    }
}
