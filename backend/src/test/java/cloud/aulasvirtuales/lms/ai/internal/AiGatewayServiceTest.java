package cloud.aulasvirtuales.lms.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.ai.ChatMessage;
import cloud.aulasvirtuales.lms.ai.ChatRequest;
import cloud.aulasvirtuales.lms.ai.ChatResponse;
import cloud.aulasvirtuales.lms.ai.EmbeddingRequest;
import cloud.aulasvirtuales.lms.ai.EmbeddingResponse;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog.ModelInput;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.capacity.AiCapacity;
import cloud.aulasvirtuales.lms.ai.internal.resilience.AiCircuitBreaker;
import cloud.aulasvirtuales.lms.ai.internal.usage.AiCallRecorder;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.AiTestSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBedrock;
import cloud.aulasvirtuales.lms.support.FakeDeepInfra;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class AiGatewayServiceTest extends AbstractIntegrationTest {

    @Autowired AiGateway gateway;
    @Autowired AiCatalog catalog;
    @Autowired AiCapacity capacity;
    @Autowired AiCircuitBreaker breaker;
    @Autowired AiCallRecorder recorder;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txm;

    UUID root;
    UUID tenant;
    UUID deepInfraChat;
    UUID bedrockChat;
    UUID deepInfraEmb;

    @BeforeEach
    void setUp() {
        FakeDeepInfra.get().reset();
        FakeBedrock.get().reset();
        root = BunnyTestSettings.rootId(dataSource);
        AiTestSettings.configure(settings, root);
        settings.update(root, Map.of(SettingKeys.AI_QUEUE_MAX_WAIT_MS, "1000", SettingKeys.AI_QUEUE_FALLBACK_WAIT_MS, "500",
                SettingKeys.AI_RETRY_FAST_FAIL_MS, "10000", SettingKeys.AI_PROVIDER_TIMEOUT_MS, "5000"));
        tenant = fixtures.provision("gw").tenantId();
        recorder.flush();   // filas en cola de la prueba anterior: sin esto se insertan después del DELETE
        jdbc.update("DELETE FROM ai_call");
        jdbc.update("DELETE FROM ai_lease");
        jdbc.update("DELETE FROM ai_embedding_cache");
        deepInfraChat = catalog.create(model(AiProvider.DEEPINFRA, AiModelSpec.Kind.CHAT, "test/di-chat", 2));
        bedrockChat = catalog.create(model(AiProvider.BEDROCK, AiModelSpec.Kind.CHAT, "test/br-chat", 2));
        deepInfraEmb = catalog.create(model(AiProvider.DEEPINFRA, AiModelSpec.Kind.EMBEDDING, "test/di-emb", 2));
        catalog.assign(AiSlot.STUDENT, deepInfraChat, List.of(bedrockChat), 0.0, 64);
        catalog.assign(AiSlot.TEACHER, bedrockChat, null, 0.5, null);
        catalog.assign(AiSlot.EMBEDDING, deepInfraEmb, null, 0.0, null);
        for (String k : List.of("DEEPINFRA:test/di-chat", "BEDROCK:test/br-chat", "DEEPINFRA:test/di-emb")) { breaker.reset(k); capacity.reset(k); }
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM ai_assignment_model");
        jdbc.update("UPDATE ai_assignment SET primary_model_id = NULL");
        jdbc.update("DELETE FROM ai_model WHERE model_id LIKE 'test/%'");
        catalog.invalidate();
        AiTestSettings.clear(settings, root);
    }

    static ModelInput model(AiProvider p, AiModelSpec.Kind kind, String id, int cap) {
        return new ModelInput(p, kind, id, id, new BigDecimal("1.00"), new BigDecimal("2.00"), new BigDecimal("0.10"), cap, true,
                kind == AiModelSpec.Kind.EMBEDDING ? 64 : null, Map.of(), true, 1, null);
    }

    ChatResponse chat(AiSlot slot, boolean cacheable) {
        return TenantContext.runAs(tenant, () -> gateway.chat(new ChatRequest(slot, List.of(ChatMessage.stableSystem("s"), ChatMessage.user("hola")),
                null, null, false, cacheable, null)));
    }

    /** SQL directo con la RLS aplicada: sin app.tenant_id el rol de la app no ve filas de ai_chat_cache. */
    <T> T asTenant(Supplier<T> sql) {
        return TenantContext.runAs(tenant, () -> new TransactionTemplate(txm).execute(status -> sql.get()));
    }

    int calls(String outcome) {
        recorder.flush();
        return jdbc.queryForObject("SELECT count(*) FROM ai_call WHERE outcome = ?", Integer.class, outcome);
    }

    @Test
    void happyPathRecordsUsageWithCost() {
        ChatResponse r = chat(AiSlot.STUDENT, false);
        assertThat(r.content()).isEqualTo("OK");
        assertThat(r.provider()).isEqualTo(AiProvider.DEEPINFRA);
        assertThat(r.wasFallback()).isFalse();
        assertThat(r.fromCache()).isFalse();
        assertThat(r.cachedTokens()).isEqualTo(4);
        assertThat(FakeDeepInfra.get().requests().get(0).body().path("max_tokens").asInt()).isEqualTo(64);
        assertThat(calls("OK")).isEqualTo(1);
        recorder.flush();
        // 12 prompt (4 cached) → 8×1 + 4×0.1 + 3×2 = 14.4 / 1e6
        assertThat(jdbc.queryForObject("SELECT cost_usd FROM ai_call", BigDecimal.class)).isEqualByComparingTo("0.000014");
        assertThat(jdbc.queryForObject("SELECT tenant_id FROM ai_call", UUID.class)).isEqualTo(tenant);
    }

    @Test
    void cacheHitSkipsProviderAndIsIsolatedByTenant() {
        chat(AiSlot.STUDENT, true);
        ChatResponse again = chat(AiSlot.STUDENT, true);
        assertThat(again.fromCache()).isTrue();
        assertThat(FakeDeepInfra.get().requests()).hasSize(1);
        assertThat(calls("CACHE")).isEqualTo(1);
        UUID other = fixtures.provision("gw2").tenantId();
        TenantContext.runAs(other, () -> gateway.chat(new ChatRequest(AiSlot.STUDENT, List.of(ChatMessage.stableSystem("s"), ChatMessage.user("hola")), null, null, false, true, null)));
        assertThat(FakeDeepInfra.get().requests()).hasSize(2);
    }

    @Test
    void nonZeroTemperatureIsNeverCached() {
        TenantContext.runAs(tenant, () -> gateway.chat(new ChatRequest(AiSlot.STUDENT, List.of(ChatMessage.user("x")), null, 0.7, false, true, null)));
        TenantContext.runAs(tenant, () -> gateway.chat(new ChatRequest(AiSlot.STUDENT, List.of(ChatMessage.user("x")), null, 0.7, false, true, null)));
        assertThat(FakeDeepInfra.get().requests()).hasSize(2);
    }

    @Test
    void rateLimitedPrimaryRetriesOnceThenFallsBackToOtherProvider() {
        FakeDeepInfra.get().failAllWith(429);
        ChatResponse r = chat(AiSlot.STUDENT, false);
        assertThat(r.provider()).isEqualTo(AiProvider.BEDROCK);
        assertThat(r.wasFallback()).isTrue();
        assertThat(FakeDeepInfra.get().requests()).hasSize(2);           // intento + un reintento
        assertThat(FakeBedrock.get().requests()).hasSize(1);
        assertThat(calls("RATE_LIMITED")).isEqualTo(2);
        assertThat(calls("OK")).isEqualTo(1);
        recorder.flush();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_call WHERE was_fallback", Integer.class)).isEqualTo(1);
    }

    @Test
    void nonTransientErrorDoesNotRetryButFallsBack() {
        FakeDeepInfra.get().failAllWith(400);
        ChatResponse r = chat(AiSlot.STUDENT, false);
        assertThat(r.wasFallback()).isTrue();
        assertThat(FakeDeepInfra.get().requests()).hasSize(1);
        assertThat(calls("ERROR")).isEqualTo(1);
    }

    @Test
    void noFallbackSurfacesProviderError() {
        FakeBedrock.get().failAllWith(500, "InternalServerException");
        assertThatThrownBy(() -> chat(AiSlot.TEACHER, false)).isInstanceOf(DomainException.class)
                .extracting("code").isEqualTo(ErrorCode.AI_PROVIDER_ERROR);
    }

    @Test
    void fullQueueOnPrimaryUsesFallbackAndBusyWhenBothFull() throws Exception {
        try (var a = capacity.acquire("DEEPINFRA:test/di-chat", 2, Duration.ZERO); var b = capacity.acquire("DEEPINFRA:test/di-chat", 2, Duration.ZERO)) {
            ChatResponse r = chat(AiSlot.STUDENT, false);
            assertThat(r.wasFallback()).isTrue();
            assertThat(r.queueWaitMs()).isGreaterThanOrEqualTo(900);
            assertThat(calls("BUSY")).isEqualTo(1);
            try (var c = capacity.acquire("BEDROCK:test/br-chat", 2, Duration.ZERO); var d = capacity.acquire("BEDROCK:test/br-chat", 2, Duration.ZERO)) {
                assertThatThrownBy(() -> chat(AiSlot.STUDENT, false)).isInstanceOf(DomainException.class).satisfies(e -> {
                    assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.AI_BUSY);
                    assertThat(((DomainException) e).properties()).containsEntry("retryAfterSeconds", 5);
                });
            }
        }
    }

    @Test
    void openBreakerGoesStraightToFallback() {
        for (int i = 0; i < 20; i++) breaker.record("DEEPINFRA:test/di-chat", false);
        ChatResponse r = chat(AiSlot.STUDENT, false);
        assertThat(r.wasFallback()).isTrue();
        assertThat(FakeDeepInfra.get().requests()).isEmpty();
        assertThat(calls("CIRCUIT_OPEN")).isEqualTo(1);
    }

    @Test
    void emptyContentIsInvalidAndFallsBack() {
        FakeDeepInfra.get().respondWith("");
        ChatResponse r = chat(AiSlot.STUDENT, true);
        assertThat(r.wasFallback()).isTrue();
        assertThat(calls("INVALID")).isGreaterThanOrEqualTo(1);
        assertThat(asTenant(() -> jdbc.queryForObject("SELECT count(*) FROM ai_chat_cache", Integer.class))).isEqualTo(
                asTenant(() -> jdbc.queryForObject("SELECT count(*) FROM ai_chat_cache WHERE content <> ''", Integer.class)));
    }

    @Test
    void missingPrimaryIsNotConfigured() {
        jdbc.update("DELETE FROM ai_model WHERE id = ?", deepInfraChat);   // ON DELETE SET NULL
        catalog.invalidate();
        assertThatThrownBy(() -> chat(AiSlot.STUDENT, false)).extracting("code").isEqualTo(ErrorCode.AI_NOT_CONFIGURED);
        assertThat(gateway.status().student()).isFalse();
        assertThat(gateway.status().teacher()).isTrue();
    }

    @Test
    void providerWithoutCredentialsIsNotConfigured() {
        settings.clear(root, SettingKeys.AI_DEEPINFRA_API_KEY);
        assertThatThrownBy(() -> chat(AiSlot.STUDENT, false)).extracting("code").isEqualTo(ErrorCode.AI_NOT_CONFIGURED);
    }

    @Test
    void inputLimitsAreCheckedLocally() {
        assertThatThrownBy(() -> TenantContext.runAs(tenant, () -> gateway.chat(new ChatRequest(AiSlot.STUDENT,
                List.of(ChatMessage.user("x".repeat(200_001))), null, null, false, false, null))))
                .extracting("code").isEqualTo(ErrorCode.AI_INPUT_TOO_LARGE);
        assertThatThrownBy(() -> TenantContext.runAs(tenant, () -> gateway.chat(new ChatRequest(AiSlot.EMBEDDING, List.of(ChatMessage.user("x")), null, null, false, false, null))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(FakeDeepInfra.get().requests()).isEmpty();
    }

    @Test
    void embeddingsUseCacheAndBatchesKeepingOrder() {
        FakeDeepInfra.get().embeddingSize(64);   // = dimensions del modelo del catálogo
        EmbeddingResponse first = TenantContext.runAs(tenant, () -> gateway.embed(new EmbeddingRequest(List.of("uno", "dos"), null)));
        assertThat(first.vectors()).hasSize(2);
        assertThat(first.fromCache()).isZero();
        assertThat(first.dimensions()).isEqualTo(64);
        EmbeddingResponse second = TenantContext.runAs(tenant, () -> gateway.embed(new EmbeddingRequest(List.of("dos", "tres", "uno"), null)));
        assertThat(second.fromCache()).isEqualTo(2);
        assertThat(second.vectors().get(0)).containsExactly(first.vectors().get(1));
        assertThat(second.vectors().get(2)).containsExactly(first.vectors().get(0));
        assertThat(FakeDeepInfra.get().requests()).hasSize(2);
        assertThat(FakeDeepInfra.get().requests().get(1).body().path("input").size()).isEqualTo(1);
        assertThat(calls("OK")).isEqualTo(2);
    }

    @Test
    void embeddingsNeverFallBack() {
        UUID bedrockEmb = catalog.create(model(AiProvider.BEDROCK, AiModelSpec.Kind.EMBEDDING, "test/br-emb", 2));
        jdbc.update("INSERT INTO ai_assignment_model (slot, position, model_id) VALUES ('EMBEDDING', 1, ?)", bedrockEmb);   // SQL directo: assign() lo rechaza
        catalog.invalidate();
        FakeDeepInfra.get().failAllWith(500);
        assertThatThrownBy(() -> TenantContext.runAs(tenant, () -> gateway.embed(new EmbeddingRequest(List.of("uno"), null))))
                .isInstanceOf(DomainException.class).extracting("code").isEqualTo(ErrorCode.AI_PROVIDER_ERROR);
        assertThat(FakeBedrock.get().requests()).isEmpty();
        recorder.flush();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_call WHERE slot = 'EMBEDDING'", Integer.class)).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_call WHERE was_fallback", Integer.class)).isZero();
    }

    @Test
    void vectorOfOtherLengthThanCatalogIsInvalidAndNeverCached() {
        // Catálogo: 64 dimensiones; el proveedor devuelve 8 (p. ej. modelo reconfigurado en el proveedor).
        assertThatThrownBy(() -> TenantContext.runAs(tenant, () -> gateway.embed(new EmbeddingRequest(List.of("uno", "dos"), null))))
                .isInstanceOf(DomainException.class).extracting("code").isEqualTo(ErrorCode.AI_PROVIDER_ERROR);
        assertThat(calls("INVALID")).isPositive();
        assertThat(calls("OK")).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_embedding_cache", Integer.class)).isZero();
    }

    long leaseTtlMsDuring(String modelKey, Supplier<?> call) throws Exception {
        try (ExecutorService ex = Executors.newSingleThreadExecutor()) {
            Future<?> f = ex.submit(call::get);
            Long ttl = null;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (ttl == null && System.nanoTime() < deadline) {
                List<Long> rows = jdbc.queryForList(
                        "SELECT (extract(epoch FROM (expires_at - acquired_at)) * 1000)::bigint FROM ai_lease WHERE model_key = ?", Long.class, modelKey);
                if (rows.isEmpty()) Thread.sleep(20); else ttl = rows.get(0);
            }
            f.get(30, TimeUnit.SECONDS);
            assertThat(ttl).as("lease visible mientras el proveedor responde").isNotNull();
            return ttl;
        }
    }

    @Test
    void leaseTtlCoversProviderTimeoutRetryAndBackoff() throws Exception {
        settings.update(root, Map.of(SettingKeys.AI_PROVIDER_TIMEOUT_MS, "60000"));
        FakeDeepInfra.get().delayMs(1500);
        long ttl = leaseTtlMsDuring("DEEPINFRA:test/di-chat", () -> chat(AiSlot.STUDENT, false));
        assertThat(ttl).isGreaterThanOrEqualTo(125_000L).isEqualTo(60_000L * 2 + 10_000 + 5_000);
    }

    @Test
    void leaseTtlOfASequentialBedrockEmbeddingBatchScalesWithItsSize() throws Exception {
        settings.update(root, Map.of(SettingKeys.AI_PROVIDER_TIMEOUT_MS, "60000"));
        UUID titan = catalog.create(new ModelInput(AiProvider.BEDROCK, AiModelSpec.Kind.EMBEDDING, "test/br-titan", "test/br-titan", new BigDecimal("1.00"),
                new BigDecimal("2.00"), new BigDecimal("0.10"), 2, true, null, Map.of(), true, 1, null));
        catalog.assign(AiSlot.EMBEDDING, titan, null, 0.0, null);
        breaker.reset("BEDROCK:test/br-titan");
        capacity.reset("BEDROCK:test/br-titan");
        FakeBedrock.get().delayNextBy(Duration.ofMillis(1500));
        long ttl = leaseTtlMsDuring("BEDROCK:test/br-titan",
                () -> TenantContext.runAs(tenant, () -> gateway.embed(new EmbeddingRequest(List.of("uno", "dos"), null))));
        // Titan: un InvokeModel por texto, en serie → plazo por intento = 2 × 60 s; con reintento: 2 × 120 s + fastFail + 5 s
        assertThat(ttl).isEqualTo(2 * 120_000L + 10_000 + 5_000);
    }

    @Test
    void refusesToRunInsideAnOpenTransaction() {
        assertThatThrownBy(() -> new TransactionTemplate(txm).executeWithoutResult(status -> chat(AiSlot.STUDENT, false)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("transacción");
        assertThatThrownBy(() -> new TransactionTemplate(txm).executeWithoutResult(status ->
                TenantContext.runAs(tenant, () -> gateway.embed(new EmbeddingRequest(List.of("uno"), null)))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(FakeDeepInfra.get().requests()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_lease", Integer.class)).isZero();
    }

    @Test
    void clientErrorsDoNotOpenTheBreaker() {
        FakeDeepInfra.get().failAllWith(400);
        for (int i = 0; i < 20; i++) assertThat(chat(AiSlot.STUDENT, false).wasFallback()).isTrue();
        assertThat(breaker.isOpen("DEEPINFRA:test/di-chat")).as("un 400 es problema de la petición, no caída del modelo").isFalse();
        assertThat(FakeDeepInfra.get().requests()).hasSize(20);
        assertThat(calls("ERROR")).isEqualTo(20);
    }

    @Test
    void authErrorsStillFeedTheBreaker() {
        FakeDeepInfra.get().failAllWith(401);
        for (int i = 0; i < 5; i++) chat(AiSlot.STUDENT, false);
        assertThat(breaker.isOpen("DEEPINFRA:test/di-chat")).isTrue();
    }

    @Test
    void retryIsSkippedWhenTheFirstFailureOpensTheBreaker() {
        for (int i = 0; i < 4; i++) breaker.record("DEEPINFRA:test/di-chat", false);   // uno más y abre (mín. 5 muestras, 50 %)
        FakeDeepInfra.get().failAllWith(429);
        ChatResponse r = chat(AiSlot.STUDENT, false);
        assertThat(r.wasFallback()).isTrue();
        assertThat(breaker.isOpen("DEEPINFRA:test/di-chat")).isTrue();
        assertThat(FakeDeepInfra.get().requests()).as("sin reintento contra un breaker abierto").hasSize(1);
        assertThat(calls("RATE_LIMITED")).isEqualTo(1);
    }
}
