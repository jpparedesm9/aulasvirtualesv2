package cloud.aulasvirtuales.lms.ai.internal;

import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.ai.AiStatus;
import cloud.aulasvirtuales.lms.ai.ChatMessage;
import cloud.aulasvirtuales.lms.ai.ChatRequest;
import cloud.aulasvirtuales.lms.ai.ChatResponse;
import cloud.aulasvirtuales.lms.ai.EmbeddingRequest;
import cloud.aulasvirtuales.lms.ai.EmbeddingResponse;
import cloud.aulasvirtuales.lms.ai.internal.cache.CacheKeys;
import cloud.aulasvirtuales.lms.ai.internal.cache.ChatCache;
import cloud.aulasvirtuales.lms.ai.internal.cache.EmbeddingCache;
import cloud.aulasvirtuales.lms.ai.internal.capacity.AiCapacity;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiPlan;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiRouter;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfigProvider;
import cloud.aulasvirtuales.lms.ai.internal.provider.AiProviders;
import cloud.aulasvirtuales.lms.ai.internal.provider.ChatParams;
import cloud.aulasvirtuales.lms.ai.internal.provider.ProviderChat;
import cloud.aulasvirtuales.lms.ai.internal.provider.ProviderException;
import cloud.aulasvirtuales.lms.ai.internal.resilience.AiCircuitBreaker;
import cloud.aulasvirtuales.lms.ai.internal.usage.AiCallRecord;
import cloud.aulasvirtuales.lms.ai.internal.usage.AiCallRecord.Outcome;
import cloud.aulasvirtuales.lms.ai.internal.usage.AiCallRecorder;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Orquestación (spec §6): plan → caché → intento en el primario (breaker, cupo, llamada, un reintento si el fallo fue transitorio y
 * rápido) → respaldo con espera corta → AI_BUSY / AI_PROVIDER_ERROR. Cada intento deja una fila en ai_call; nunca texto.
 */
@Service
public class AiGatewayService implements AiGateway {

    private static final Logger log = LoggerFactory.getLogger(AiGatewayService.class);
    static final int MAX_MESSAGES = 64;
    static final int MAX_CHAT_CHARS = 200_000;
    static final int MAX_TEXTS = 256;
    static final int MAX_TEXT_CHARS = 8_000;
    static final int EMBED_BATCH = 96;
    static final int RETRY_AFTER_SECONDS = 5;
    static final long RETRY_BACKOFF_MS = 300;
    static final long RETRY_JITTER_MS = 500;
    static final Duration LEASE_MARGIN = Duration.ofSeconds(5);

    /** Resultado de un intento sobre un modelo. transientFailure = merecía reintento (429, 5xx, red, respuesta inválida). */
    private record Attempt(ProviderChat chat, List<float[]> vectors, Outcome failure, boolean transientFailure) {
        static Attempt ok(ProviderChat c) { return new Attempt(c, null, null, false); }
        static Attempt ok(List<float[]> v) { return new Attempt(null, v, null, false); }
        static Attempt failed(Outcome o, boolean transientFailure) { return new Attempt(null, null, o, transientFailure); }
        boolean succeeded() { return failure == null; }
        boolean capacityProblem() { return failure == Outcome.BUSY || failure == Outcome.CIRCUIT_OPEN; }
    }

    private final AiRouter router;
    private final AiConfigProvider config;
    private final AiProviders providers;
    private final AiCapacity capacity;
    private final AiCircuitBreaker breaker;
    private final ChatCache chatCache;
    private final EmbeddingCache embeddingCache;
    private final AiCallRecorder recorder;

    public AiGatewayService(AiRouter router, AiConfigProvider config, AiProviders providers, AiCapacity capacity, AiCircuitBreaker breaker,
                            ChatCache chatCache, EmbeddingCache embeddingCache, AiCallRecorder recorder) {
        this.router = router;
        this.config = config;
        this.providers = providers;
        this.capacity = capacity;
        this.breaker = breaker;
        this.chatCache = chatCache;
        this.embeddingCache = embeddingCache;
        this.recorder = recorder;
    }

    // ---------------------------------------------------------------- chat

    @Override
    public ChatResponse chat(ChatRequest req) {
        requireNoTransaction();
        UUID tenant = TenantContext.require();
        validate(req);
        AiConfig cfg = config.current();
        AiPlan plan = router.resolve(req.slot());
        requireCredentials(cfg, plan.primary());
        double temperature = req.temperature() != null ? req.temperature() : plan.temperature();
        Integer maxTokens = req.maxTokens() != null ? req.maxTokens() : plan.maxTokens();
        ChatParams params = new ChatParams(maxTokens, temperature, req.json());
        boolean cacheable = req.cacheable() && temperature == 0.0 && !cfg.chatTtl().isZero();

        byte[] key = cacheable ? CacheKeys.chat(plan.primary().key(), req.messages(), maxTokens, req.json(), plan.primary().extraParams()) : null;
        if (cacheable) {
            Optional<ChatCache.Hit> hit = cacheLookup(tenant, key);
            if (hit.isPresent()) {
                ChatCache.Hit h = hit.get();
                record(tenant, req.slot(), plan.primary(), false, true, h.promptTokens(), h.completionTokens(), 0, 0, 0, Outcome.CACHE, BigDecimal.ZERO);
                return new ChatResponse(h.content(), plan.primary().provider(), plan.primary().modelId(), false, true,
                        h.promptTokens(), h.completionTokens(), 0, 0, 0);
            }
        }

        Duration maxWait = req.maxWait() != null ? req.maxWait() : cfg.maxWait();
        long[] waited = new long[1];
        long[] latency = new long[1];
        Attempt a = attemptChat(cfg, plan.primary(), req, params, tenant, maxWait, true, waited, latency);
        boolean fallback = false;
        if (!a.succeeded() && plan.hasFallback() && cfg.isConfigured(plan.fallback().provider())) {
            fallback = true;
            a = attemptChat(cfg, plan.fallback(), req, params, tenant, cfg.fallbackWait(), false, waited, latency);
        }
        if (!a.succeeded()) throw failure(a);
        AiModelSpec used = fallback ? plan.fallback() : plan.primary();
        ProviderChat c = a.chat();
        if (cacheable && !fallback) cacheStore(tenant, key, used, c, cfg);
        return new ChatResponse(c.content(), used.provider(), used.modelId(), fallback, false, c.promptTokens(), c.completionTokens(),
                c.cachedTokens(), latency[0], waited[0]);
    }

    private Attempt attemptChat(AiConfig cfg, AiModelSpec model, ChatRequest req, ChatParams params, UUID tenant, Duration maxWait,
                                boolean allowRetry, long[] waited, long[] latency) {
        return attempt(cfg, model, req.slot(), tenant, maxWait, allowRetry, cfg.providerTimeout(), waited, latency, () -> {
            ProviderChat c = providers.chat(model.provider()).chat(cfg, model, req.messages(), params);
            if (c.content() == null || c.content().isBlank()) throw new InvalidResponse();
            return Attempt.ok(c);
        });
    }

    // ---------------------------------------------------------------- embeddings

    /**
     * Embeddings no tiene respaldo (un índice usa un solo modelo; mezclar vectores de dos modelos lo corrompe): todos los vectores de la
     * respuesta, de caché o recién calculados, son del primario, y un lote que falla corta la petición con AI_BUSY / AI_PROVIDER_ERROR.
     */
    @Override
    public EmbeddingResponse embed(EmbeddingRequest req) {
        requireNoTransaction();
        UUID tenant = TenantContext.require();
        if (req.texts().size() > MAX_TEXTS) throw new DomainException(ErrorCode.AI_INPUT_TOO_LARGE);
        for (String t : req.texts()) if (t == null || t.length() > MAX_TEXT_CHARS) throw new DomainException(ErrorCode.AI_INPUT_TOO_LARGE);
        AiConfig cfg = config.current();
        AiPlan plan = router.resolve(AiSlot.EMBEDDING);
        requireCredentials(cfg, plan.primary());

        List<byte[]> keys = new ArrayList<>();
        AiModelSpec model = plan.primary();
        for (String t : req.texts()) keys.add(CacheKeys.embedding(model.key(), model.dimensions(), model.extraParams(), t));
        Map<Integer, float[]> hits = cfg.embeddingTtl().isZero() ? Map.of() : embeddingLookup(plan.primary().key(), keys);
        float[][] out = new float[req.texts().size()][];
        hits.forEach((i, v) -> out[i] = v);
        List<Integer> missing = new ArrayList<>();
        for (int i = 0; i < out.length; i++) if (out[i] == null) missing.add(i);

        Duration maxWait = req.maxWait() != null ? req.maxWait() : cfg.maxWait();
        for (int from = 0; from < missing.size(); from += EMBED_BATCH) {
            List<Integer> batch = missing.subList(from, Math.min(missing.size(), from + EMBED_BATCH));
            List<String> texts = batch.stream().map(i -> CacheKeys.normalize(req.texts().get(i))).toList();
            long[] waited = new long[1];
            long[] latency = new long[1];
            Attempt a = attemptEmbed(cfg, plan.primary(), texts, tenant, maxWait, true, waited, latency);
            if (!a.succeeded()) throw failure(a);
            for (int j = 0; j < batch.size(); j++) out[batch.get(j)] = a.vectors().get(j);
            if (!cfg.embeddingTtl().isZero()) {
                embeddingStore(plan.primary().key(), batch.stream().map(keys::get).toList(), a.vectors(), cfg.embeddingTtl());
            }
        }
        int dims = out.length == 0 ? 0 : out[0].length;
        return new EmbeddingResponse(List.of(out), plan.primary().modelId(), dims, hits.size());
    }

    private Attempt attemptEmbed(AiConfig cfg, AiModelSpec model, List<String> texts, UUID tenant, Duration maxWait, boolean allowRetry,
                                 long[] waited, long[] latency) {
        return attempt(cfg, model, AiSlot.EMBEDDING, tenant, maxWait, allowRetry, embedCallTimeout(cfg, model, texts.size()), waited, latency, () -> {
            List<float[]> v = providers.embedding(model.provider()).embed(cfg, model, texts);
            if (v.size() != texts.size()) throw new InvalidResponse();
            // Un vector de otra longitud que la del catálogo corrompería el índice: respuesta inválida, nunca se cachea.
            if (model.dimensions() != null) for (float[] f : v) if (f == null || f.length != model.dimensions()) throw new InvalidResponse();
            return Attempt.ok(v);
        });
    }

    /**
     * Plazo máximo de UNA llamada de embeddings sobre un lote. Bedrock Titan hace un InvokeModel por texto, en serie, cada uno
     * acotado por el plazo del proveedor: el lote puede durar plazo × tamaño. DeepInfra y Bedrock Cohere hacen una sola llamada.
     */
    static Duration embedCallTimeout(AiConfig cfg, AiModelSpec model, int batchSize) {
        boolean sequential = model.provider() == AiProvider.BEDROCK && !model.modelId().startsWith("cohere.");
        return sequential ? cfg.providerTimeout().multipliedBy(Math.max(1, batchSize)) : cfg.providerTimeout();
    }

    /**
     * TTL del lease (spec §6.1/§14): debe cubrir todo lo que el permiso puede durar, o el lease caducaría con la llamada en
     * vuelo y otra réplica superaría el cupo. Primario (puede reintentar): llamada + backoff + reintento ≤ 2 × plazo + fastFail
     * (el primer intento solo reintenta si duró menos de fastFail; el backoff ≤ 0,8 s cabe en el margen) + 5 s. Respaldo:
     * plazo + 5 s.
     */
    static Duration leaseTtl(AiConfig cfg, Duration callTimeout, boolean allowRetry) {
        return allowRetry ? callTimeout.multipliedBy(2).plus(cfg.fastFail()).plus(LEASE_MARGIN) : callTimeout.plus(LEASE_MARGIN);
    }

    // ---------------------------------------------------------------- un intento (cupo, breaker, llamada, reintento)

    private static final class InvalidResponse extends RuntimeException { }

    /**
     * Un intento sobre un modelo: breaker → cupo → llamada → un reintento si el fallo fue transitorio y rápido (solo en el
     * primario). allowRetry es true solo para el primario: el respaldo no reintenta (el usuario ya esperó), así que
     * `fallback = !allowRetry` es exactamente «esta llamada es del respaldo» y así queda en ai_call.was_fallback.
     */
    private Attempt attempt(AiConfig cfg, AiModelSpec model, AiSlot slot, UUID tenant, Duration maxWait, boolean allowRetry,
                            Duration callTimeout, long[] waited, long[] latency, java.util.function.Supplier<Attempt> call) {
        boolean fallback = !allowRetry;
        String key = model.key();
        if (!breaker.allows(key)) {
            record(tenant, slot, model, fallback, false, 0, 0, 0, 0, 0, Outcome.CIRCUIT_OPEN, BigDecimal.ZERO);
            return Attempt.failed(Outcome.CIRCUIT_OPEN, true);
        }
        AiCapacity.Permit permit;
        try {
            permit = capacity.acquire(key, model.maxConcurrency(), maxWait, leaseTtl(cfg, callTimeout, allowRetry));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Attempt.failed(Outcome.BUSY, true);
        }
        if (permit == null) {
            waited[0] += maxWait.toMillis();
            record(tenant, slot, model, fallback, false, 0, 0, 0, 0, maxWait.toMillis(), Outcome.BUSY, BigDecimal.ZERO);
            return Attempt.failed(Outcome.BUSY, true);
        }
        try (permit) {
            waited[0] += permit.waitedMs();
            Attempt a = once(cfg, model, slot, tenant, fallback, permit.waitedMs(), latency, call);
            if (a.succeeded() || !allowRetry || !a.transientFailure() || latency[0] >= cfg.fastFail().toMillis()) return a;
            if (!breaker.allows(key)) return a;   // el fallo abrió el breaker: no insistir contra un modelo caído
            sleep(RETRY_BACKOFF_MS + ThreadLocalRandom.current().nextLong(RETRY_JITTER_MS));
            return once(cfg, model, slot, tenant, fallback, 0, latency, call);
        }
    }

    /**
     * Una llamada HTTP: registra la fila de ai_call (con was_fallback) y alimenta el breaker. Un 4xx distinto de 401/403/429 es un
     * problema de la petición, no del modelo: queda en ai_call como ERROR pero no cuenta para el breaker.
     */
    private Attempt once(AiConfig cfg, AiModelSpec model, AiSlot slot, UUID tenant, boolean fallback, long queueWaitMs, long[] latency,
                         java.util.function.Supplier<Attempt> call) {
        long t0 = System.nanoTime();
        try {
            Attempt a = call.get();
            latency[0] = ms(t0);
            breaker.record(model.key(), true);
            ProviderChat c = a.chat();
            int pt = c == null ? 0 : c.promptTokens();
            int ct = c == null ? 0 : c.completionTokens();
            int cached = c == null ? 0 : c.cachedTokens();
            record(tenant, slot, model, fallback, false, pt, ct, cached, latency[0], queueWaitMs, Outcome.OK, model.costUsd(pt, ct, cached));
            return a;
        } catch (InvalidResponse e) {
            latency[0] = ms(t0);
            breaker.record(model.key(), false);
            record(tenant, slot, model, fallback, false, 0, 0, 0, latency[0], queueWaitMs, Outcome.INVALID, BigDecimal.ZERO);
            return Attempt.failed(Outcome.INVALID, true);
        } catch (ProviderException e) {
            latency[0] = ms(t0);
            if (!requestProblem(e.status())) breaker.record(model.key(), false);
            Outcome o = e.rateLimited() ? Outcome.RATE_LIMITED : e.timeout() ? Outcome.TIMEOUT : Outcome.ERROR;
            log.warn("IA {} {}: {} (HTTP {})", model.provider(), model.modelId(), o, e.status());
            record(tenant, slot, model, fallback, false, 0, 0, 0, latency[0], queueWaitMs, o, BigDecimal.ZERO);
            return Attempt.failed(o, e.transientFailure());
        } catch (RuntimeException e) {
            latency[0] = ms(t0);
            breaker.record(model.key(), false);
            log.warn("IA {} {}: {}", model.provider(), model.modelId(), e.getClass().getSimpleName());
            record(tenant, slot, model, fallback, false, 0, 0, 0, latency[0], queueWaitMs, Outcome.ERROR, BigDecimal.ZERO);
            return Attempt.failed(Outcome.ERROR, false);
        }
    }

    static boolean requestProblem(int status) {
        return status >= 400 && status <= 499 && status != 401 && status != 403 && status != 429;
    }

    private static void requireNoTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("AiGateway no debe llamarse dentro de una transacción abierta");
        }
    }

    // La caché es una optimización: si falla (BD, serialización) la llamada sigue sin ella. Solo se registra la clase, nunca contenido.

    private Optional<ChatCache.Hit> cacheLookup(UUID tenant, byte[] key) {
        try {
            return chatCache.get(tenant, key);
        } catch (RuntimeException e) {
            log.warn("IA caché de chat no disponible (lectura): {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private void cacheStore(UUID tenant, byte[] key, AiModelSpec model, ProviderChat c, AiConfig cfg) {
        try {
            chatCache.put(tenant, key, model.key(), c.content(), c.promptTokens(), c.completionTokens(), cfg.chatTtl());
        } catch (RuntimeException e) {
            log.warn("IA caché de chat no disponible (escritura): {}", e.getClass().getSimpleName());
        }
    }

    private Map<Integer, float[]> embeddingLookup(String modelKey, List<byte[]> keys) {
        try {
            return embeddingCache.get(modelKey, keys);
        } catch (RuntimeException e) {
            log.warn("IA caché de embeddings no disponible (lectura): {}", e.getClass().getSimpleName());
            return Map.of();
        }
    }

    private void embeddingStore(String modelKey, List<byte[]> keys, List<float[]> vectors, Duration ttl) {
        try {
            embeddingCache.put(modelKey, keys, vectors, ttl);
        } catch (RuntimeException e) {
            log.warn("IA caché de embeddings no disponible (escritura): {}", e.getClass().getSimpleName());
        }
    }

    private DomainException failure(Attempt a) {
        if (a.capacityProblem()) return new DomainException(ErrorCode.AI_BUSY).withProperty("retryAfterSeconds", RETRY_AFTER_SECONDS);
        return new DomainException(ErrorCode.AI_PROVIDER_ERROR);
    }

    @Override
    public AiStatus status() {
        AiConfig cfg = config.current();
        return new AiStatus(ready(cfg, AiSlot.TEACHER), ready(cfg, AiSlot.STUDENT), ready(cfg, AiSlot.EMBEDDING));
    }

    private boolean ready(AiConfig cfg, AiSlot slot) {
        try {
            return cfg.isConfigured(router.resolve(slot).primary().provider());
        } catch (DomainException e) {
            return false;
        }
    }

    private static void validate(ChatRequest req) {
        if (req.messages().size() > MAX_MESSAGES) throw new DomainException(ErrorCode.AI_INPUT_TOO_LARGE);
        long chars = 0;
        for (ChatMessage m : req.messages()) chars += m.content().length();
        if (chars > MAX_CHAT_CHARS) throw new DomainException(ErrorCode.AI_INPUT_TOO_LARGE);
    }

    private static void requireCredentials(AiConfig cfg, AiModelSpec model) {
        if (!cfg.isConfigured(model.provider())) throw new DomainException(ErrorCode.AI_NOT_CONFIGURED);
    }

    private void record(UUID tenant, AiSlot slot, AiModelSpec model, boolean fallback, boolean fromCache, int pt, int ct, int cached,
                        long latencyMs, long queueMs, Outcome outcome, BigDecimal cost) {
        recorder.record(new AiCallRecord(tenant, slot, model.provider(), model.modelId(), fallback, fromCache, pt, ct, cached, latencyMs, queueMs,
                outcome, cost));
    }

    private static long ms(long t0) { return (System.nanoTime() - t0) / 1_000_000; }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
