package cloud.aulasvirtuales.lms.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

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
import cloud.aulasvirtuales.lms.ai.internal.capacity.AiLeases;
import cloud.aulasvirtuales.lms.ai.internal.resilience.AiCircuitBreaker;
import cloud.aulasvirtuales.lms.ai.internal.usage.AiCallRecorder;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.AiTestSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeAnthropic;
import cloud.aulasvirtuales.lms.support.FakeBedrock;
import cloud.aulasvirtuales.lms.support.FakeDeepInfra;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class AiGatewayServiceTest extends AbstractIntegrationTest {

    @Autowired AiGateway gateway;
    @Autowired AiCatalog catalog;
    @Autowired AiCapacity capacity;
    @MockitoSpyBean AiLeases leases;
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
    UUID anthropicChat;

    @BeforeEach
    void setUp() {
        FakeDeepInfra.get().reset();
        FakeBedrock.get().reset();
        FakeAnthropic.get().reset();
        root = BunnyTestSettings.rootId(dataSource);
        AiTestSettings.configure(settings, root);
        settings.update(root, Map.of(SettingKeys.AI_QUEUE_MAX_WAIT_MS, "1000", SettingKeys.AI_QUEUE_FALLBACK_WAIT_MS, "500",
                SettingKeys.AI_RETRY_FAST_FAIL_MS, "10000", SettingKeys.AI_PROVIDER_TIMEOUT_MS, "5000",
                SettingKeys.AI_ANTHROPIC_API_KEY, AiTestSettings.ANTHROPIC_KEY, SettingKeys.AI_ANTHROPIC_BASE_URL, FakeAnthropic.get().baseUrl()));
        tenant = fixtures.provision("gw").tenantId();
        recorder.flush();   // filas en cola de la prueba anterior: sin esto se insertan después del DELETE
        jdbc.update("DELETE FROM ai_call");
        jdbc.update("DELETE FROM ai_lease");
        jdbc.update("DELETE FROM ai_embedding_cache");
        deepInfraChat = catalog.create(model(AiProvider.DEEPINFRA, AiModelSpec.Kind.CHAT, "test/di-chat", 2));
        bedrockChat = catalog.create(model(AiProvider.BEDROCK, AiModelSpec.Kind.CHAT, "test/br-chat", 2));
        deepInfraEmb = catalog.create(model(AiProvider.DEEPINFRA, AiModelSpec.Kind.EMBEDDING, "test/di-emb", 2));
        anthropicChat = catalog.create(model(AiProvider.ANTHROPIC, AiModelSpec.Kind.CHAT, "test/an-chat", 2));
        catalog.assign(AiSlot.STUDENT, deepInfraChat, List.of(bedrockChat), 0.0, 64);
        catalog.assign(AiSlot.TEACHER, bedrockChat, null, 0.5, null);
        catalog.assign(AiSlot.EMBEDDING, deepInfraEmb, null, 0.0, null);
        for (String k : List.of(DI, BR, "DEEPINFRA:test/di-emb", AN)) { breaker.reset(k); capacity.reset(k); }
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM ai_assignment_model");
        jdbc.update("UPDATE ai_assignment SET primary_model_id = NULL");
        jdbc.update("DELETE FROM ai_model WHERE model_id LIKE 'test/%'");
        catalog.invalidate();
        AiTestSettings.clear(settings, root);
    }

    static final String DI = "DEEPINFRA:test/di-chat";
    static final String BR = "BEDROCK:test/br-chat";
    static final String AN = "ANTHROPIC:test/an-chat";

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
    void rateLimitedPrimarySpillsOverWithoutRetryingWhenAnotherCandidateExists() {
        FakeDeepInfra.get().failAllWith(429);
        ChatResponse r = chat(AiSlot.STUDENT, false);
        assertThat(r.provider()).isEqualTo(AiProvider.BEDROCK);
        assertThat(r.wasFallback()).isTrue();
        assertThat(FakeDeepInfra.get().requests()).as("sin reintento: queda otro candidato en la cadena").hasSize(1);
        assertThat(FakeBedrock.get().requests()).hasSize(1);
        assertThat(calls("RATE_LIMITED")).isEqualTo(1);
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
            assertThat(r.queueWaitMs()).as("desborde inmediato: no espera maxWait en el primario").isLessThan(900);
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
    void statusIsReadyWhenOnlyAFallbackOfTheChainIsConfigured() {
        settings.clear(root, SettingKeys.AI_DEEPINFRA_API_KEY);   // primario STUDENT (DeepInfra) sin credenciales; respaldo Bedrock sí
        assertThat(gateway.status().student()).isTrue();
        assertThat(gateway.status().teacher()).isTrue();
        assertThat(gateway.status().embedding()).as("embeddings: solo primario").isFalse();
        assertThat(gateway.status().configured()).containsEntry(AiProvider.BEDROCK, true).containsEntry(AiProvider.DEEPINFRA, false);
    }

    @Test
    void providerWithoutCredentialsIsNotConfigured() {
        settings.clear(root, SettingKeys.AI_BEDROCK_ACCESS_KEY);   // TEACHER = solo Bedrock: la cadena filtrada queda vacía
        assertThatThrownBy(() -> chat(AiSlot.TEACHER, false)).extracting("code").isEqualTo(ErrorCode.AI_NOT_CONFIGURED);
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
        // Con otro candidato detrás, el primario no reintenta: su lease cubre una sola llamada.
        assertThat(leaseTtlMsDuring(DI, () -> chat(AiSlot.STUDENT, false))).isEqualTo(60_000L + 5_000);
        // Último candidato de la cadena: puede reintentar, el lease cubre llamada + backoff + reintento.
        catalog.assign(AiSlot.STUDENT, deepInfraChat, null, 0.0, 64);
        long ttl = leaseTtlMsDuring(DI, () -> chat(AiSlot.STUDENT, false));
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
    // ---------------------------------------------------------------- desborde entre los modelos de la cadena

    UUID chatModel(AiProvider p, String id, int cap) {
        UUID m = catalog.create(model(p, AiModelSpec.Kind.CHAT, id, cap));
        String key = p + ":" + id;
        breaker.reset(key);
        capacity.reset(key);
        return m;
    }

    void studentChain(UUID primary, UUID... rest) { catalog.assign(AiSlot.STUDENT, primary, List.of(rest), 0.0, 64); }

    /** Toma todo el cupo del modelo en ESTA réplica (semáforo local + lease). */
    List<AiCapacity.Permit> fill(String key, int cap) throws InterruptedException {
        List<AiCapacity.Permit> ps = new ArrayList<>();
        for (int i = 0; i < cap; i++) {
            AiCapacity.Permit p = capacity.acquire(key, cap, Duration.ZERO);
            assertThat(p).as("cupo libre para llenar " + key).isNotNull();
            ps.add(p);
        }
        return ps;
    }

    static void closeAll(List<AiCapacity.Permit> ps) { ps.forEach(AiCapacity.Permit::close); }

    int okBy(AiProvider p) {
        recorder.flush();
        return jdbc.queryForObject("SELECT count(*) FROM ai_call WHERE outcome = 'OK' AND provider = ?", Integer.class, p.name());
    }

    /**
     * Lanza n chats a la vez (todas esperan el mismo pistoletazo) y devuelve sus resultados (o la excepción). Hilos de plataforma,
     * como los de Tomcat: con hilos virtuales, el doAnswer de Mockito sobre el espía de AiLeases se bloquea bajo contención.
     */
    List<Object> concurrently(int n, Supplier<ChatResponse> call) throws Exception {
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Object>> fs = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(n)) {
            for (int i = 0; i < n; i++) {
                fs.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        return call.get();
                    } catch (RuntimeException e) {
                        return e;
                    }
                }));
            }
            ready.await(10, TimeUnit.SECONDS);
            go.countDown();
            List<Object> out = new ArrayList<>();
            for (Future<Object> f : fs) out.add(f.get(60, TimeUnit.SECONDS));
            return out;
        }
    }

    static long elapsedMs(long t0) { return (System.nanoTime() - t0) / 1_000_000; }

    @Test
    void chat_primarySaturated_spillsOverImmediatelyToSecond() throws Exception {
        settings.update(root, Map.of(SettingKeys.AI_QUEUE_MAX_WAIT_MS, "5000"));
        UUID diOne = chatModel(AiProvider.DEEPINFRA, "test/di-one", 1);
        studentChain(diOne, anthropicChat);
        List<AiCapacity.Permit> held = fill("DEEPINFRA:test/di-one", 1);
        try {
            long t0 = System.nanoTime();
            ChatResponse r = chat(AiSlot.STUDENT, false);
            assertThat(elapsedMs(t0)).as("no espera maxWait (5 s) en el primario").isLessThan(1000);
            assertThat(r.provider()).isEqualTo(AiProvider.ANTHROPIC);
            assertThat(r.wasFallback()).isTrue();
            assertThat(FakeDeepInfra.get().requests()).isEmpty();
            assertThat(FakeAnthropic.get().requests()).hasSize(1);
            recorder.flush();
            assertThat(jdbc.queryForObject("SELECT was_fallback FROM ai_call WHERE outcome = 'OK'", Boolean.class)).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_call WHERE outcome = 'BUSY' AND provider = 'DEEPINFRA' AND NOT was_fallback",
                    Integer.class)).isEqualTo(1);
        } finally {
            closeAll(held);
        }
    }

    @Test
    void chat_saturatedModel_isSkippedWithoutDbRoundTrip() throws Exception {
        UUID diOne = chatModel(AiProvider.DEEPINFRA, "test/di-one", 1);
        UUID wide = chatModel(AiProvider.ANTHROPIC, "test/an-wide", 50);
        studentChain(diOne, wide);
        String key = "DEEPINFRA:test/di-one";
        // Otra réplica tiene el único lease del primario: el semáforo local de esta réplica sigue libre, así que solo la pista de
        // saturación evita que cada petición abra una transacción en Postgres para descubrirlo.
        UUID remote = leases.tryAcquire(key, 1, Duration.ofMinutes(1));
        assertThat(remote).isNotNull();
        List<Long> probes = new CopyOnWriteArrayList<>();
        doAnswer(inv -> {
            if (key.equals(inv.getArgument(0))) probes.add(System.nanoTime());
            return inv.callRealMethod();
        }).when(leases).tryAcquire(anyString(), anyInt(), any());
        settings.update(root, Map.of(SettingKeys.AI_QUEUE_MAX_WAIT_MS, "5000"));
        try {
            long t0 = System.nanoTime();
            assertThat(chat(AiSlot.STUDENT, false).provider()).isEqualTo(AiProvider.ANTHROPIC);   // descubre la saturación
            List<Object> out = concurrently(49, () -> chat(AiSlot.STUDENT, false));
            assertThat(elapsedMs(t0)).as("desborde sin esperar maxWait (5 s)").isLessThan(3000);
            assertThat(out).allSatisfy(o -> assertThat(o).isInstanceOf(ChatResponse.class));
            assertThat(out).allSatisfy(o -> assertThat(((ChatResponse) o).provider()).isEqualTo(AiProvider.ANTHROPIC));
            long inWindow = probes.stream().filter(t -> (t - t0) / 1_000_000 < 500).count();
            assertThat(inWindow).as("intentos de lease al primario saturado en 500 ms").isLessThanOrEqualTo(1);
            assertThat(FakeDeepInfra.get().requests()).isEmpty();
        } finally {
            leases.release(remote, key);
        }
    }

    @Test
    void chat_provider429WithRetryAfter_coolsModelDown() throws Exception {
        studentChain(anthropicChat, deepInfraChat);
        FakeAnthropic.get().failNextWith(429, "2");
        long t0 = System.nanoTime();
        ChatResponse first = chat(AiSlot.STUDENT, false);
        assertThat(first.provider()).isEqualTo(AiProvider.DEEPINFRA);
        assertThat(first.wasFallback()).isTrue();
        assertThat(FakeAnthropic.get().requests()).hasSize(1);
        for (int i = 0; i < 3; i++) assertThat(chat(AiSlot.STUDENT, false).provider()).isEqualTo(AiProvider.DEEPINFRA);
        assertThat(elapsedMs(t0)).as("las llamadas de enfriamiento caben en los 2 s").isLessThan(2000);
        assertThat(FakeAnthropic.get().requests()).as("enfriado por Retry-After: no se le llama").hasSize(1);
        Thread.sleep(Math.max(0, 2100 - elapsedMs(t0)));   // el tiempo es el objeto de la prueba
        ChatResponse after = chat(AiSlot.STUDENT, false);
        assertThat(after.provider()).isEqualTo(AiProvider.ANTHROPIC);
        assertThat(after.wasFallback()).isFalse();
        assertThat(FakeAnthropic.get().requests()).hasSize(2);
    }

    @Test
    void chat_waitPass_picksFirstModelThatFreesUp() throws Exception {
        settings.update(root, Map.of(SettingKeys.AI_QUEUE_MAX_WAIT_MS, "5000"));
        List<AiCapacity.Permit> di = fill(DI, 2);
        List<AiCapacity.Permit> br = fill(BR, 2);
        try {
            Thread releaser = Thread.ofVirtual().start(() -> {
                try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                br.get(0).close();   // el SEGUNDO de la cadena se libera; el primario sigue lleno
            });
            long t0 = System.nanoTime();
            ChatResponse r = chat(AiSlot.STUDENT, false);
            long took = elapsedMs(t0);
            releaser.join(5000);
            assertThat(r.provider()).isEqualTo(AiProvider.BEDROCK);
            assertThat(r.wasFallback()).isTrue();
            assertThat(took).as("responde al liberarse el segundo (~1 s), no al agotar maxWait (5 s)").isBetween(900L, 1900L);
            assertThat(r.queueWaitMs()).isGreaterThanOrEqualTo(900);
            assertThat(FakeDeepInfra.get().requests()).isEmpty();
        } finally {
            closeAll(di);
            closeAll(br);
        }
    }

    @Test
    void chat_transientFailure_withNextCandidate_doesNotRetrySameModel() {
        FakeDeepInfra.get().failAllWith(503);
        ChatResponse r = chat(AiSlot.STUDENT, false);
        assertThat(r.provider()).isEqualTo(AiProvider.BEDROCK);
        assertThat(FakeDeepInfra.get().requests()).as("pasa directo al siguiente, sin backoff ni reintento").hasSize(1);
        assertThat(FakeBedrock.get().requests()).hasSize(1);
        // El último candidato sí reintenta una vez un fallo transitorio y rápido.
        FakeBedrock.get().reset();
        FakeBedrock.get().failNextWith(503, "ServiceUnavailableException");
        ChatResponse teacher = chat(AiSlot.TEACHER, false);
        assertThat(teacher.provider()).isEqualTo(AiProvider.BEDROCK);
        assertThat(FakeBedrock.get().requests()).hasSize(2);
    }

    @Test
    void chat_threeProvidersChain_distributesUnderLoad() throws Exception {
        settings.update(root, Map.of(SettingKeys.AI_QUEUE_MAX_WAIT_MS, "15000"));
        UUID di5 = chatModel(AiProvider.DEEPINFRA, "test/di-5", 5);
        UUID br5 = chatModel(AiProvider.BEDROCK, "test/br-5", 5);
        UUID an5 = chatModel(AiProvider.ANTHROPIC, "test/an-5", 5);
        studentChain(di5, br5, an5);
        FakeDeepInfra.get().delayMs(400);
        FakeBedrock.get().delayAllBy(Duration.ofMillis(400));
        FakeAnthropic.get().delayMs(400);
        List<Object> out = concurrently(30, () -> chat(AiSlot.STUDENT, false));
        assertThat(out).allSatisfy(o -> assertThat(o).isInstanceOf(ChatResponse.class));
        assertThat(okBy(AiProvider.DEEPINFRA)).isGreaterThanOrEqualTo(1);
        assertThat(okBy(AiProvider.BEDROCK)).isGreaterThanOrEqualTo(1);
        assertThat(okBy(AiProvider.ANTHROPIC)).isGreaterThanOrEqualTo(1);
        assertThat(calls("OK")).isEqualTo(30);
        recorder.flush();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_call WHERE outcome = 'OK' AND was_fallback", Integer.class))
                .isEqualTo(30 - okBy(AiProvider.DEEPINFRA));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_lease", Integer.class)).isZero();
    }

    @Test
    void chat_firstDown_secondServes_andBreakerOpens() {
        FakeDeepInfra.get().failAllWith(503);
        for (int i = 0; i < 5; i++) assertThat(chat(AiSlot.STUDENT, false).provider()).isEqualTo(AiProvider.BEDROCK);
        assertThat(breaker.isOpen(DI)).isTrue();
        assertThat(FakeDeepInfra.get().requests()).hasSize(5);
        for (int i = 0; i < 3; i++) {
            ChatResponse r = chat(AiSlot.STUDENT, false);
            assertThat(r.provider()).isEqualTo(AiProvider.BEDROCK);
            assertThat(r.wasFallback()).isTrue();
        }
        assertThat(FakeDeepInfra.get().requests()).as("con el breaker abierto no se llama al primario").hasSize(5);
        assertThat(calls("CIRCUIT_OPEN")).isEqualTo(3);
    }

    @Test
    void chat_allSaturated_returnsAiBusyWithinBudget() throws Exception {
        studentChain(deepInfraChat, bedrockChat, anthropicChat);
        List<AiCapacity.Permit> held = new ArrayList<>();
        held.addAll(fill(DI, 2));
        held.addAll(fill(BR, 2));
        held.addAll(fill(AN, 2));
        try {
            long t0 = System.nanoTime();
            assertThatThrownBy(() -> chat(AiSlot.STUDENT, false)).isInstanceOf(DomainException.class).satisfies(e -> {
                assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.AI_BUSY);
                assertThat(((DomainException) e).properties()).containsEntry("retryAfterSeconds", 5);
            });
            long took = elapsedMs(t0);
            // maxWait 1000 + fallbackWait 500 × (3 − 1) + 2 s
            assertThat(took).isLessThanOrEqualTo(1000 + 500 * 2 + 2000).isGreaterThanOrEqualTo(900);
            assertThat(FakeDeepInfra.get().requests()).isEmpty();
            assertThat(FakeBedrock.get().requests()).isEmpty();
            assertThat(FakeAnthropic.get().requests()).isEmpty();
        } finally {
            closeAll(held);
        }
    }

    @Test
    void chat_unconfiguredProviderInChain_isSkipped() {
        studentChain(anthropicChat, deepInfraChat);
        settings.clear(root, SettingKeys.AI_ANTHROPIC_API_KEY);
        ChatResponse r = chat(AiSlot.STUDENT, false);
        assertThat(r.provider()).isEqualTo(AiProvider.DEEPINFRA);
        assertThat(r.wasFallback()).as("fallback = no es el primero de la cadena completa").isTrue();
        assertThat(FakeAnthropic.get().requests()).isEmpty();
        recorder.flush();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_call WHERE provider = 'ANTHROPIC'", Integer.class)).isZero();
    }

    @Test
    void chat_allUnconfigured_isNotConfigured() {
        studentChain(anthropicChat, bedrockChat);
        settings.clear(root, SettingKeys.AI_ANTHROPIC_API_KEY);
        settings.clear(root, SettingKeys.AI_BEDROCK_ACCESS_KEY);
        assertThatThrownBy(() -> chat(AiSlot.STUDENT, false)).extracting("code").isEqualTo(ErrorCode.AI_NOT_CONFIGURED);
        assertThat(FakeAnthropic.get().requests()).isEmpty();
        assertThat(FakeBedrock.get().requests()).isEmpty();
    }

    @Test
    void chat_spilloverAnswerIsNotCached() throws Exception {
        List<AiCapacity.Permit> held = fill(DI, 2);
        try {
            ChatResponse r = chat(AiSlot.STUDENT, true);
            assertThat(r.provider()).isEqualTo(AiProvider.BEDROCK);
            assertThat(asTenant(() -> jdbc.queryForObject("SELECT count(*) FROM ai_chat_cache", Integer.class))).isZero();
            assertThat(chat(AiSlot.STUDENT, true).fromCache()).isFalse();
            assertThat(FakeBedrock.get().requests()).hasSize(2);
        } finally {
            closeAll(held);
        }
    }

    @Test
    void chat_anthropic529_spillsOver() {
        studentChain(anthropicChat, deepInfraChat);
        FakeAnthropic.get().failNextWith(529);
        ChatResponse r = chat(AiSlot.STUDENT, false);
        assertThat(r.provider()).isEqualTo(AiProvider.DEEPINFRA);
        assertThat(r.wasFallback()).isTrue();
        assertThat(FakeAnthropic.get().requests()).as("sobrecargado: al siguiente sin reintentar").hasSize(1);
        assertThat(calls("ERROR")).isEqualTo(1);
        assertThat(calls("OK")).isEqualTo(1);
    }

    @Test
    void retryOnTheLastCandidateIsSkippedWhenTheFirstFailureOpensTheBreaker() {
        for (int i = 0; i < 4; i++) breaker.record(BR, false);
        FakeBedrock.get().failAllWith(503, "ServiceUnavailableException");
        assertThatThrownBy(() -> chat(AiSlot.TEACHER, false)).extracting("code").isEqualTo(ErrorCode.AI_PROVIDER_ERROR);
        assertThat(breaker.isOpen(BR)).isTrue();
        assertThat(FakeBedrock.get().requests()).hasSize(1);
    }
    @Test
    void chat_primaryTransientError_fallbackMomentarilyFull_waitsAndServes() throws Exception {
        settings.update(root, Map.of(SettingKeys.AI_QUEUE_MAX_WAIT_MS, "5000"));
        FakeDeepInfra.get().failNextWith(503);
        List<AiCapacity.Permit> br = fill(BR, 2);
        try {
            CountDownLatch started = new CountDownLatch(1);
            Thread releaser = Thread.ofVirtual().start(() -> {
                try {
                    started.await();
                    Thread.sleep(500);   // el respaldo se libera ~500 ms después: el tiempo es el objeto de la prueba
                } catch (InterruptedException e) {
                    return;
                }
                br.get(0).close();
            });
            long t0 = System.nanoTime();
            started.countDown();
            ChatResponse r = chat(AiSlot.STUDENT, false);
            long took = elapsedMs(t0);
            releaser.join(5000);
            assertThat(r.provider()).as("un 503 puntual del primario no se convierte en AI_BUSY").isEqualTo(AiProvider.BEDROCK);
            assertThat(r.wasFallback()).isTrue();
            assertThat(took).as("dentro del presupuesto (maxWait 5 s)").isLessThan(5000);
            assertThat(FakeDeepInfra.get().requests()).hasSize(1);
            assertThat(calls("ERROR")).isEqualTo(1);
            assertThat(calls("OK")).isEqualTo(1);
        } finally {
            closeAll(br);
        }
    }

    @Test
    void chat_primaryTransientError_fallbackStaysFull_returnsAiBusyWithinBudget() throws Exception {
        FakeDeepInfra.get().failNextWith(503);
        List<AiCapacity.Permit> br = fill(BR, 2);
        try {
            long t0 = System.nanoTime();
            assertThatThrownBy(() -> chat(AiSlot.STUDENT, false)).isInstanceOf(DomainException.class).satisfies(e -> {
                assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.AI_BUSY);
                assertThat(((DomainException) e).properties()).containsEntry("retryAfterSeconds", 5);
            });
            assertThat(elapsedMs(t0)).as("esperó al respaldo hasta maxWait (1 s) y no más de maxWait + 2 s")
                    .isGreaterThanOrEqualTo(900).isLessThanOrEqualTo(1000 + 2000);
            assertThat(FakeBedrock.get().requests()).isEmpty();
        } finally {
            closeAll(br);
        }
    }

    @Test
    void chat_waitPass_noProviderCallAfterDeadlineEvenIfAnotherCandidateIsFree() throws Exception {
        // maxWait 1 s. DI y BR llenos; DI se libera a ~300 ms y su llamada falla lentamente (1,5 s), pasada la fecha límite;
        // BR se libera a ~500 ms: al fallar DI, la pasada ya vencida no debe llamar a BR.
        settings.update(root, Map.of(SettingKeys.AI_QUEUE_MAX_WAIT_MS, "1000"));
        FakeDeepInfra.get().delayMs(1500);
        FakeDeepInfra.get().failAllWith(500);
        List<AiCapacity.Permit> di = fill(DI, 2);
        List<AiCapacity.Permit> br = fill(BR, 2);
        try {
            Thread releaser = Thread.ofVirtual().start(() -> {
                try {
                    Thread.sleep(300);
                    di.get(0).close();
                    Thread.sleep(200);
                    br.get(0).close();
                } catch (InterruptedException e) {
                    // fin
                }
            });
            assertThatThrownBy(() -> chat(AiSlot.STUDENT, false)).isInstanceOf(DomainException.class)
                    .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.AI_BUSY));
            releaser.join(5000);
            assertThat(FakeDeepInfra.get().requests()).hasSize(1);
            assertThat(FakeBedrock.get().requests()).as("vencida maxWait: no se llama a más modelos").isEmpty();
        } finally {
            closeAll(di);
            closeAll(br);
        }
    }

    @Test
    void chat_allNonCapacityFailures_stillAiProviderError() {
        FakeDeepInfra.get().failAllWith(400);
        FakeBedrock.get().failAllWith(500, "InternalServerException");
        assertThatThrownBy(() -> chat(AiSlot.STUDENT, false)).isInstanceOf(DomainException.class)
                .extracting("code").isEqualTo(ErrorCode.AI_PROVIDER_ERROR);
        assertThat(calls("BUSY")).as("sin pasada de espera: nadie estaba ocupado").isZero();
        assertThat(FakeDeepInfra.get().requests()).hasSize(1);
        assertThat(FakeBedrock.get().requests()).as("el último candidato reintenta una vez").hasSize(2);
    }
}
