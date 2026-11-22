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
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Class: AiGatewayService
 *
 * Orquestación (spec §6): plan → caché → cadena de modelos (primario + respaldos activos con credenciales) → AI_BUSY /
 * AI_PROVIDER_ERROR. Cada intento deja una fila en ai_call; nunca texto.
 *
 * Desborde inmediato ({@link #runChain}): primero se pide cupo SIN esperar en cada modelo de la cadena, en orden, y responde el
 * primero que lo consigue; un fallo pasa al siguiente. Si ninguno respondió y alguno estaba ocupado (BUSY) se espera por ésos, hasta
 * maxWait, repitiendo esa pasada cada vez que se libera cupo en cualquiera de ellos (o cada segundo). El primario sigue siendo el
 * preferido: se desborda por cupo, no hay reparto ponderado. Un modelo se reintenta (una vez, fallo transitorio y rápido) solo si
 * no queda otro candidato disponible detrás. Embeddings no tiene cadena ni desborde.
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

    /**
     * Class: Attempt
     *
     * Resultado de un intento sobre un modelo. transientFailure = merecía reintento (429, 5xx, red, respuesta inválida).
     */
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
    private final org.springframework.context.ApplicationEventPublisher publisher;

    public AiGatewayService(AiRouter router, AiConfigProvider config, AiProviders providers, AiCapacity capacity, AiCircuitBreaker breaker,
                            ChatCache chatCache, EmbeddingCache embeddingCache, AiCallRecorder recorder,
                            org.springframework.context.ApplicationEventPublisher publisher) {
        this.publisher = publisher;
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

    /**
     * Function: chat
     *
     * Atiende un chat: valida la petición, resuelve el plan de la sección (modelo primario y respaldos) y deja solo los modelos con
     * credenciales. Si la petición es cacheable (temperatura efectiva 0, {@code cacheable} y TTL de chat distinto de cero) mira la
     * caché antes de llamar a un proveedor; un acierto no consume cupo, queda registrado con resultado CACHE y devuelve
     * {@code fromCache = true}. Si no, recorre la cadena con {@link #runChain}.
     *
     * Una respuesta de un modelo de respaldo nunca se guarda en la caché con la clave del primario: la caché es «lo que respondió
     * ESE modelo». Una respuesta vacía cuenta como respuesta inválida del proveedor.
     *
     * Parameters:
     *
     *    req - Petición; {@code maxTokens} y {@code temperature} nulos toman los de la asignación y {@code maxWait} nulo el de la
     *          configuración.
     *
     * Returns:
     *
     *    El texto, qué modelo respondió, si fue respaldo o caché, los tokens usados y las esperas.
     *
     * Throws:
     *
     *    DomainException AI_NOT_CONFIGURED si ningún modelo de la cadena tiene credenciales; AI_BUSY (con
     *    {@code retryAfterSeconds}) si no hubo cupo dentro de {@code maxWait}; AI_PROVIDER_ERROR si los proveedores fallaron.
     *    IllegalStateException si hay una transacción activa en el hilo.
     */
    @Override
    public ChatResponse chat(ChatRequest req) {
        requireNoTransaction();
        UUID tenant = TenantContext.require();
        validate(req);
        AiConfig cfg = config.current();
        AiPlan plan = router.resolve(req.slot());
        List<AiModelSpec> chain = plan.chain().stream().filter(m -> cfg.isConfigured(m.provider())).toList();
        if (chain.isEmpty()) throw new DomainException(ErrorCode.AI_NOT_CONFIGURED);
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
        AiModelSpec[] used = new AiModelSpec[1];
        Attempt a = runChain(cfg, chain, plan.primary(), req.slot(), tenant, maxWait, waited, latency, used, model -> () -> {
            ProviderChat c = providers.chat(model.provider()).chat(cfg, model, req.messages(), params);
            if (c.content() == null || c.content().isBlank()) throw new InvalidResponse();
            return Attempt.ok(c);
        });
        if (!a.succeeded()) throw failure(a);
        boolean fallback = !used[0].key().equals(plan.primary().key());
        ProviderChat c = a.chat();
        // Un desborde nunca se guarda con la clave del primario: la caché es «lo que respondió ESE modelo».
        if (cacheable && !fallback) cacheStore(tenant, key, used[0], c, cfg);
        return new ChatResponse(c.content(), used[0].provider(), used[0].modelId(), fallback, false, c.promptTokens(), c.completionTokens(),
                c.cachedTokens(), latency[0], waited[0]);
    }

    // ---------------------------------------------------------------- la cadena: pasada de desborde y pasada de espera

    /**
     * Function: runChain
     *
     * Recorre la cadena (ya filtrada a proveedores con credenciales). {@code head} es el primero de la cadena COMPLETA: todo lo
     * que atienda otro modelo es respaldo (ChatResponse.fallback y ai_call.was_fallback).
     *
     * Dos pasadas:
     *
     * - Pasada de desborde: en orden, un intento con {@code maxWait = ZERO} por modelo; uno que {@link AiCapacity#looksSaturated}
     *   se salta sin tocar la BD (queda como BUSY en ai_call). El primero que consigue cupo y responde gana; un fallo pasa al
     *   siguiente.
     * - Pasada de espera, si alguno estaba ocupado (BUSY), aunque otros fallaran por error: sobre los BUSY, se aparca hasta
     *   que se libere cupo en cualquiera (o el sondeo de 1 s) y repite la pasada, sin escribir una fila por vuelta, hasta
     *   agotar maxWait. Si vence, una sola fila BUSY con la espera, atribuida al primer candidato.
     *
     * Si todos fallaron por error (ninguno BUSY) devuelve el último fallo sin esperar; con {@code maxWait} cero y algún modelo
     * ocupado devuelve BUSY.
     */
    private Attempt runChain(AiConfig cfg, List<AiModelSpec> chain, AiModelSpec head, AiSlot slot, UUID tenant, Duration maxWait,
                             long[] waited, long[] latency, AiModelSpec[] used,
                             java.util.function.Function<AiModelSpec, java.util.function.Supplier<Attempt>> call) {
        Duration timeout = cfg.providerTimeout();
        Attempt last = null;
        List<AiModelSpec> busy = new ArrayList<>();
        for (int i = 0; i < chain.size(); i++) {
            AiModelSpec m = chain.get(i);
            boolean fallback = !m.key().equals(head.key());
            Attempt a;
            if (capacity.looksSaturated(m.key())) {
                record(tenant, slot, m, fallback, false, 0, 0, 0, 0, 0, Outcome.BUSY, BigDecimal.ZERO);
                a = Attempt.failed(Outcome.BUSY, true);
            } else {
                a = attempt(cfg, m, slot, tenant, Duration.ZERO, lastAvailable(chain, i), fallback, timeout, waited, latency, call.apply(m));
            }
            if (a.succeeded()) {
                used[0] = m;
                return a;
            }
            if (a.failure() == Outcome.BUSY) busy.add(m);
            last = a;
            if (i + 1 < chain.size()) log.info("IA {} {} {} → {} {}", m.provider(), m.modelId(), a.failure(), chain.get(i + 1).provider(),
                    chain.get(i + 1).modelId());
        }
        // Se espera si alguno estaba ocupado, aunque otros fallaran por error: un 503 puntual del primario con el respaldo
        // lleno un instante no debe acabar en AI_BUSY sin esperar. Si todos fallaron por error, AI_PROVIDER_ERROR al momento.
        if (busy.isEmpty()) return last;
        if (maxWait.isZero()) return Attempt.failed(Outcome.BUSY, true);   // alguno sigue ocupado: AI_BUSY + Retry-After
        return waitPass(cfg, busy, head, slot, tenant, maxWait, waited, latency, used, call, last);
    }

    private Attempt waitPass(AiConfig cfg, List<AiModelSpec> candidates, AiModelSpec head, AiSlot slot, UUID tenant, Duration maxWait,
                             long[] waited, long[] latency, AiModelSpec[] used,
                             java.util.function.Function<AiModelSpec, java.util.function.Supplier<Attempt>> call, Attempt last) {
        List<AiModelSpec> live = new ArrayList<>(candidates);
        long waitedBefore = waited[0];   // queuedMs ya cuenta desde t0: no se suma dos veces si un intento de esta pasada falla
        long t0 = System.nanoTime();
        long deadline = t0 + maxWait.toNanos();
        while (!live.isEmpty()) {
            Map<String, Long> seen = new java.util.LinkedHashMap<>();
            for (AiModelSpec m : live) seen.put(m.key(), capacity.generation(m.key()));   // antes de mirar: un aviso posterior no se pierde
            for (int i = 0; i < live.size(); i++) {
                AiModelSpec m = live.get(i);
                if (breaker.isOpen(m.key()) || capacity.looksSaturated(m.key())) continue;
                boolean allowRetry = lastAvailable(live, i);
                AiCapacity.Permit permit;
                try {
                    permit = capacity.acquire(m.key(), m.maxConcurrency(), Duration.ZERO, leaseTtl(cfg, cfg.providerTimeout(), allowRetry));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return last;
                }
                if (permit == null) continue;
                boolean fallback = !m.key().equals(head.key());
                long queuedMs = ms(t0) + permit.waitedMs();
                if (!breaker.allows(m.key())) {   // se abrió (o hay una prueba en curso) mientras esperaba
                    permit.close();
                    record(tenant, slot, m, fallback, false, 0, 0, 0, 0, queuedMs, Outcome.CIRCUIT_OPEN, BigDecimal.ZERO);
                    last = Attempt.failed(Outcome.CIRCUIT_OPEN, true);
                    live.remove(i--);
                    continue;
                }
                log.info("IA cupo libre tras {} ms en {} {}", queuedMs, m.provider(), m.modelId());
                waited[0] = waitedBefore;
                Attempt a = withPermit(cfg, m, slot, tenant, permit, queuedMs, allowRetry, fallback, waited, latency, call.apply(m));
                if (a.succeeded()) {
                    used[0] = m;
                    return a;
                }
                last = a;
                live.remove(i--);
                if (System.nanoTime() - deadline > 0) break;   // vencida maxWait durante el intento: no se llama a más modelos
            }
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remainingMs <= 0) break;
            try {
                capacity.awaitRelease(seen, Math.min(remainingMs, AiCapacity.SAFETY_POLL_MS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (live.isEmpty()) return last;   // todos los que esperaban fallaron por otra cosa: ese es el último fallo
        long w = ms(t0);
        waited[0] = waitedBefore + w;
        AiModelSpec m = live.get(0);
        record(tenant, slot, m, !m.key().equals(head.key()), false, 0, 0, 0, 0, w, Outcome.BUSY, BigDecimal.ZERO);
        return Attempt.failed(Outcome.BUSY, true);
    }

    /**
     * true si detrás de {@code list[i]} no queda otro modelo utilizable ahora (breaker cerrado y sin pista de saturación): solo
     * entonces vale la pena el backoff y el reintento en el mismo modelo; si queda otro, se pasa a él directamente.
     */
    private boolean lastAvailable(List<AiModelSpec> list, int i) {
        for (int j = i + 1; j < list.size(); j++) {
            String k = list.get(j).key();
            if (!breaker.isOpen(k) && !capacity.looksSaturated(k)) return false;
        }
        return true;
    }

    // ---------------------------------------------------------------- embeddings

    /**
     * Function: embed
     *
     * Calcula embeddings. No tiene respaldo (un índice usa un solo modelo; mezclar vectores de dos modelos lo corrompe): todos los
     * vectores de la respuesta, de caché o recién calculados, son del primario, y un lote que falla corta la petición con AI_BUSY /
     * AI_PROVIDER_ERROR.
     *
     * Los textos que no están en la caché se envían en lotes de {@code EMBED_BATCH}. Un vector cuya longitud no coincide con las
     * dimensiones del catálogo se trata como respuesta inválida y nunca se cachea.
     *
     * Throws:
     *
     *    DomainException AI_INPUT_TOO_LARGE si hay más de {@code MAX_TEXTS} textos o alguno supera {@code MAX_TEXT_CHARS}.
     *    IllegalStateException si hay una transacción activa en el hilo.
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
            Attempt a = attemptEmbed(cfg, plan.primary(), texts, tenant, maxWait, waited, latency);
            if (!a.succeeded()) throw failure(a);
            for (int j = 0; j < batch.size(); j++) out[batch.get(j)] = a.vectors().get(j);
            if (!cfg.embeddingTtl().isZero()) {
                embeddingStore(plan.primary().key(), batch.stream().map(keys::get).toList(), a.vectors(), cfg.embeddingTtl());
            }
        }
        int dims = out.length == 0 ? 0 : out[0].length;
        return new EmbeddingResponse(List.of(out), plan.primary().modelId(), dims, hits.size());
    }

    private Attempt attemptEmbed(AiConfig cfg, AiModelSpec model, List<String> texts, UUID tenant, Duration maxWait,
                                 long[] waited, long[] latency) {
        // Embeddings: un solo modelo, nunca respaldo; puede reintentar (es el último y único candidato).
        return attempt(cfg, model, AiSlot.EMBEDDING, tenant, maxWait, true, false, embedCallTimeout(cfg, model, texts.size()), waited, latency, () -> {
            List<float[]> v = providers.embedding(model.provider()).embed(cfg, model, texts);
            if (v.size() != texts.size()) throw new InvalidResponse();
            // Un vector de otra longitud que la del catálogo corrompería el índice: respuesta inválida, nunca se cachea.
            if (model.dimensions() != null) for (float[] f : v) if (f == null || f.length != model.dimensions()) throw new InvalidResponse();
            return Attempt.ok(v);
        });
    }

    /**
     * Function: embedCallTimeout
     *
     * Plazo máximo de UNA llamada de embeddings sobre un lote. Bedrock Titan hace un InvokeModel por texto, en serie, cada uno
     * acotado por el plazo del proveedor: el lote puede durar plazo × tamaño. DeepInfra y Bedrock Cohere hacen una sola llamada.
     */
    static Duration embedCallTimeout(AiConfig cfg, AiModelSpec model, int batchSize) {
        boolean sequential = model.provider() == AiProvider.BEDROCK && !model.modelId().startsWith("cohere.");
        return sequential ? cfg.providerTimeout().multipliedBy(Math.max(1, batchSize)) : cfg.providerTimeout();
    }

    /**
     * TTL del lease (spec §6.1/§14): debe cubrir todo lo que el permiso puede durar, o el lease caducaría con la llamada en
     * vuelo y otra réplica superaría el cupo. Con reintento (último candidato disponible de la cadena, o Embeddings): llamada +
     * backoff + reintento ≤ 2 × plazo + fastFail (el primer intento solo reintenta si duró menos de fastFail; el backoff ≤ 0,8 s
     * cabe en el margen) + 5 s. Sin reintento: plazo + 5 s.
     */
    static Duration leaseTtl(AiConfig cfg, Duration callTimeout, boolean allowRetry) {
        return allowRetry ? callTimeout.multipliedBy(2).plus(cfg.fastFail()).plus(LEASE_MARGIN) : callTimeout.plus(LEASE_MARGIN);
    }

    // ---------------------------------------------------------------- un intento (cupo, breaker, llamada, reintento)

    private static final class InvalidResponse extends RuntimeException { }

    /**
     * Un intento sobre un modelo: breaker → cupo → llamada → un reintento si el fallo fue transitorio y rápido y
     * {@code allowRetry} (último candidato disponible de la cadena). {@code fallback} = el modelo no es el primero de la cadena
     * completa; así queda en ai_call.was_fallback.
     */
    private Attempt attempt(AiConfig cfg, AiModelSpec model, AiSlot slot, UUID tenant, Duration maxWait, boolean allowRetry, boolean fallback,
                            Duration callTimeout, long[] waited, long[] latency, java.util.function.Supplier<Attempt> call) {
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
        return withPermit(cfg, model, slot, tenant, permit, permit.waitedMs(), allowRetry, fallback, waited, latency, call);
    }

    /** La llamada con el cupo ya tomado (lo libera siempre); {@code queuedMs} = lo que se esperó por él. */
    private Attempt withPermit(AiConfig cfg, AiModelSpec model, AiSlot slot, UUID tenant, AiCapacity.Permit permit, long queuedMs,
                               boolean allowRetry, boolean fallback, long[] waited, long[] latency, java.util.function.Supplier<Attempt> call) {
        String key = model.key();
        try (permit) {
            waited[0] += queuedMs;
            Attempt a = once(cfg, model, slot, tenant, fallback, queuedMs, latency, call);
            if (a.succeeded() || !allowRetry || !a.transientFailure() || latency[0] >= cfg.fastFail().toMillis()) return a;
            if (!breaker.allows(key)) return a;   // el fallo abrió el breaker: no insistir contra un modelo caído
            if (capacity.isCooling(key)) return a;   // 429 con Retry-After: el proveedor pidió esperar más que el backoff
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
            if (c != null && slot.isChat()) publisher.publishEvent(new cloud.aulasvirtuales.lms.ai.AiChatCompleted(tenant, slot));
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
            if (e.rateLimited() && e.retryAfterSeconds() != null && e.retryAfterSeconds() > 0) {
                capacity.markCooling(model.key(), Duration.ofSeconds(e.retryAfterSeconds()));   // tope de 30 s en AiCapacity
            }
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
        Map<AiProvider, Boolean> configured = new java.util.EnumMap<>(AiProvider.class);
        for (AiProvider p : AiProvider.values()) configured.put(p, cfg.isConfigured(p));
        return new AiStatus(ready(cfg, AiSlot.TEACHER, true), ready(cfg, AiSlot.STUDENT, true), ready(cfg, AiSlot.EMBEDDING, false), configured);
    }

    /** Lista si algún modelo de la cadena (solo el primario si no admite respaldo) está activo y su proveedor tiene credenciales. */
    private boolean ready(AiConfig cfg, AiSlot slot, boolean wholeChain) {
        try {
            AiPlan plan = router.resolve(slot);
            if (!wholeChain) return cfg.isConfigured(plan.primary().provider());
            return plan.chain().stream().anyMatch(m -> cfg.isConfigured(m.provider()));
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
