package cloud.aulasvirtuales.lms.media.internal.videoservice;

import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.EmbeddingRequest;
import cloud.aulasvirtuales.lms.ai.EmbeddingResponse;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Embeddings de los chunks del conocimiento de los vídeos de la institución del contexto (spec VIDEO_SERVICE §3.9), calcado de
 * {@code SemanticIndexJobs} del foro. Una pasada:
 * <ol>
 *   <li>Con {@code app.media.videoservice.index.enabled=false} o {@code AiGateway.status().embedding()} falso no hace nada.</li>
 *   <li><b>Sonda</b> {@code embed(["sonda"])}: modelo y dimensiones actuales (un cambio de modelo se detecta sin chunks nuevos).</li>
 *   <li>Lotes de {@code index.batch-size} hasta {@code index.max-per-tick} chunks: lectura en una tx corta de solo lectura, {@code embed}
 *       <b>fuera de toda transacción</b> y cada vector guardado en su propia tx nueva ({@link VideoChunkEmbeddingStore#save}).</li>
 * </ol>
 * Un fallo del gateway termina la pasada sin excepción y sin perder lo guardado. Un {@code AI_PROVIDER_ERROR} de un lote se reintenta
 * texto a texto; un texto que falla solo (o cuyo vector es incoherente) se aparta en memoria ({@link #BACKOFF}, por réplica) mientras su
 * {@code text_hash} no cambie: si otro texto de la tanda funcionó, en el acto; si no, al {@link #MAX_STRIKES}.º fallo en pasadas seguidas.
 * Los avisos nunca llevan textos ni vectores. Dos réplicas a la vez solo pagan un embedding repetido ({@code ON CONFLICT}).
 */
@Component
public class VideoChunkIndexJobs {

    private static final Logger log = LoggerFactory.getLogger(VideoChunkIndexJobs.class);

    static final String PROBE = "sonda";
    static final Duration MAX_WAIT = Duration.ofSeconds(5);
    static final Duration BACKOFF = Duration.ofHours(6);
    static final int MAX_ENTRIES = 10_000;
    static final int MAX_STRIKES = 3;
    static final int MAX_CONSECUTIVE_FAILURES = 2;
    /** Límite del gateway por texto (unidades UTF-16); un chunk más largo se embebe recortado. */
    static final int MAX_CHARS = 8_000;
    /** Vigencia de la sonda: el modelo es de la plataforma, una sonda vale para todas las instituciones de una ronda del planificador. */
    static final Duration PROBE_TTL = Duration.ofMinutes(1);

    private final VideoChunkEmbeddingStore store;
    private final AiGateway ai;
    private final VideoServiceProperties.Index props;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    /** Solo pruebas: {@link Duration#ZERO} sondea en cada pasada. */
    volatile Duration probeTtl = PROBE_TTL;

    public VideoChunkIndexJobs(VideoChunkEmbeddingStore store, AiGateway ai, VideoServiceProperties props, PlatformTransactionManager txManager) {
        this.store = store;
        this.ai = ai;
        this.props = props.index();
        this.read = new TransactionTemplate(txManager);
        this.read.setReadOnly(true);
        this.read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.write = new TransactionTemplate(txManager);
        this.write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private record Model(String id, int dimensions) { }

    private record Probed(Model model, long atNanos) { }

    private record Skip(byte[] hash, Instant until) { }

    private record Strike(byte[] hash, int count) { }

    private volatile Probed probed;
    private final Map<UUID, Skip> skip = new ConcurrentHashMap<>();
    private final Map<UUID, Strike> strikes = new ConcurrentHashMap<>();

    /** {@code app.media.videoservice.index.enabled}: el planificador no recorre instituciones si es falso. */
    public boolean enabled() { return props.enabled(); }

    /** Una pasada para la institución del contexto; idempotente. */
    public void tick() {
        if (!props.enabled()) return;
        Model model = model();
        if (model == null) return;
        Set<UUID> attempted = new HashSet<>();
        int remaining = props.maxPerTick();
        while (remaining > 0) {
            int size = Math.min(props.batchSize(), remaining);
            Map<UUID, byte[]> skipped = skipped();
            List<VideoChunkEmbeddingStore.Pending> batch = read.execute(st ->
                    store.pending(model.id(), model.dimensions(), size, attempted, skipped));
            if (batch == null || batch.isEmpty()) return;
            batch.forEach(p -> {
                attempted.add(p.chunkId());
                skip.remove(p.chunkId());
            });
            remaining -= batch.size();
            if (embedBatch(batch, model) == Outcome.STOP) return;
            if (batch.size() < size) return;
        }
    }

    private enum Outcome { CONTINUE, STOP }

    private Outcome embedBatch(List<VideoChunkEmbeddingStore.Pending> batch, Model model) {
        EmbeddingResponse response;
        try {
            response = embed(batch);
        } catch (DomainException e) {
            if (e.code() != ErrorCode.AI_PROVIDER_ERROR) return stop(e);
            if (batch.size() > 1) return oneByOne(batch, model);
            strike(batch.get(0));
            return stop(e);
        } catch (RuntimeException e) {
            return stop(e);
        }
        if (response == null) return Outcome.STOP;
        return saved(batch, response, model);
    }

    /** Texto a texto tras un {@code AI_PROVIDER_ERROR} del lote; ver la descripción de la clase. */
    private Outcome oneByOne(List<VideoChunkEmbeddingStore.Pending> batch, Model model) {
        List<VideoChunkEmbeddingStore.Pending> failed = new ArrayList<>();
        boolean anySuccess = false;
        int consecutive = 0;
        Outcome outcome = Outcome.CONTINUE;
        for (VideoChunkEmbeddingStore.Pending p : batch) {
            try {
                EmbeddingResponse r = embed(List.of(p));
                if (r == null) {
                    outcome = Outcome.STOP;
                    break;
                }
                anySuccess = true;
                consecutive = 0;
                if (saved(List.of(p), r, model) == Outcome.STOP) {
                    outcome = Outcome.STOP;
                    break;
                }
            } catch (DomainException e) {
                if (e.code() != ErrorCode.AI_PROVIDER_ERROR) {
                    outcome = stop(e);
                    break;
                }
                failed.add(p);
                if (++consecutive >= MAX_CONSECUTIVE_FAILURES) {
                    outcome = stop(e);
                    break;
                }
            } catch (RuntimeException e) {
                outcome = stop(e);
                break;
            }
        }
        if (anySuccess) {
            failed.forEach(this::setAside);
            if (!failed.isEmpty()) log.warn("Embeddings de los vídeos: {} chunks rechazados por el proveedor quedan en espera", failed.size());
        } else {
            failed.forEach(this::strike);
        }
        return outcome;
    }

    /** Guarda la respuesta; STOP si el modelo cambió durante la pasada (lo guardado lleva su modelo real; se vuelve a sondear). */
    private Outcome saved(List<VideoChunkEmbeddingStore.Pending> batch, EmbeddingResponse response, Model model) {
        saveAll(batch, response);
        if (!model.id().equals(response.modelId()) || model.dimensions() != response.dimensions()) {
            probed = null;
            return Outcome.STOP;
        }
        return Outcome.CONTINUE;
    }

    private Outcome stop(RuntimeException e) {
        log.info("Embeddings de los vídeos fallidos, pasada terminada: {}", e.getClass().getName());
        return Outcome.STOP;
    }

    /** Cada vector válido en su propia transacción: un chunk borrado entretanto no deshace el resto del lote. */
    private void saveAll(List<VideoChunkEmbeddingStore.Pending> batch, EmbeddingResponse response) {
        for (Valid v : validate(batch, response)) {
            VideoChunkEmbeddingStore.Pending p = v.pending();
            try {
                write.executeWithoutResult(st -> store.save(p.chunkId(), p.tenantId(), p.videoId(), response.modelId(), response.dimensions(),
                        v.vector(), (float) v.norm(), p.hash()));
                strikes.remove(p.chunkId());
            } catch (DataIntegrityViolationException e) {
                log.info("Vector de un chunk de vídeo no guardado: {}", e.getClass().getName());
            }
        }
    }

    private Model model() {
        try {
            if (!ai.status().embedding()) return null;
        } catch (RuntimeException e) {
            log.info("Estado de la IA no disponible, pasada omitida: {}", e.getClass().getName());
            return null;
        }
        Probed last = probed;
        if (last != null && System.nanoTime() - last.atNanos() < probeTtl.toNanos()) return last.model();
        Model m = probe();
        probed = m == null ? null : new Probed(m, System.nanoTime());
        return m;
    }

    private Model probe() {
        try {
            EmbeddingResponse r = ai.embed(new EmbeddingRequest(List.of(PROBE), MAX_WAIT));
            if (r == null || r.modelId() == null || r.modelId().isBlank() || r.dimensions() <= 0) {
                log.warn("Sonda de embeddings sin modelo o dimensiones válidos: pasada omitida");
                return null;
            }
            return new Model(r.modelId(), r.dimensions());
        } catch (RuntimeException e) {
            log.info("Sonda de embeddings fallida, pasada omitida: {}", e.getClass().getName());
            return null;
        }
    }

    private EmbeddingResponse embed(List<VideoChunkEmbeddingStore.Pending> batch) {
        EmbeddingResponse r = ai.embed(new EmbeddingRequest(batch.stream().map(p -> clip(p.text())).toList(), MAX_WAIT));
        if (r == null || r.modelId() == null || r.modelId().isBlank()) {
            log.warn("Respuesta de embeddings sin modelo: pasada terminada");
            return null;
        }
        return r;
    }

    /** Recorta a {@link #MAX_CHARS} unidades UTF-16 sin partir un par sustituto. */
    static String clip(String text) {
        if (text.length() <= MAX_CHARS) return text;
        int end = Character.isHighSurrogate(text.charAt(MAX_CHARS - 1)) ? MAX_CHARS - 1 : MAX_CHARS;
        return text.substring(0, end);
    }

    private Map<UUID, byte[]> skipped() {
        Instant now = Instant.now();
        skip.values().removeIf(k -> !k.until().isAfter(now));
        Map<UUID, byte[]> out = new HashMap<>();
        skip.forEach((id, k) -> out.put(id, k.hash()));
        return out;
    }

    private void setAside(VideoChunkEmbeddingStore.Pending p) {
        strikes.remove(p.chunkId());
        if (skip.size() >= MAX_ENTRIES && !skip.containsKey(p.chunkId())) return;
        skip.put(p.chunkId(), new Skip(p.hash(), Instant.now().plus(BACKOFF)));
    }

    private void strike(VideoChunkEmbeddingStore.Pending p) {
        if (strikes.size() >= MAX_ENTRIES && !strikes.containsKey(p.chunkId())) strikes.clear();
        Strike s = strikes.compute(p.chunkId(), (id, old) ->
                new Strike(p.hash(), old != null && Arrays.equals(old.hash(), p.hash()) ? old.count() + 1 : 1));
        if (s.count() >= MAX_STRIKES) setAside(p);
    }

    private record Valid(VideoChunkEmbeddingStore.Pending pending, float[] vector, double norm) { }

    private List<Valid> validate(List<VideoChunkEmbeddingStore.Pending> batch, EmbeddingResponse r) {
        List<Valid> out = new ArrayList<>();
        if (r.vectors() == null || r.vectors().size() != batch.size() || r.dimensions() <= 0) {
            log.warn("Embeddings descartados: la respuesta no corresponde al lote ({} vectores para {} textos)",
                    r.vectors() == null ? 0 : r.vectors().size(), batch.size());
            return out;
        }
        int discarded = 0;
        for (int i = 0; i < batch.size(); i++) {
            float[] v = usable(r.vectors().get(i), r.dimensions());
            if (v == null) {
                discarded++;
                setAside(batch.get(i));
                continue;
            }
            double sum = 0;
            for (float x : v) sum += (double) x * x;
            out.add(new Valid(batch.get(i), v, Math.sqrt(sum)));
        }
        if (discarded > 0) log.warn("Embeddings descartados: {} de {} vectores con dimensiones, valores o norma no válidos", discarded, batch.size());
        return out;
    }

    /** Copia guardable del vector o null (mismas reglas que el foro: dimensiones, valores finitos, norma &gt; 0 como {@code real}). */
    static float[] usable(float[] vector, int dimensions) {
        if (vector == null || vector.length != dimensions) return null;
        float[] v = new float[dimensions];
        double sum = 0;
        for (int i = 0; i < dimensions; i++) {
            float x = vector[i];
            if (!Float.isFinite(x)) return null;
            v[i] = Math.abs(x) < Float.MIN_NORMAL ? 0f : x;
            sum += (double) v[i] * v[i];
        }
        double norm = Math.sqrt(sum);
        float stored = (float) norm;
        return norm > 0 && Float.isFinite(stored) && stored > 0 ? v : null;
    }
}
