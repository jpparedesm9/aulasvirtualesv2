package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.EmbeddingRequest;
import cloud.aulasvirtuales.lms.ai.EmbeddingResponse;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
 * Indexado por lotes de la búsqueda semántica para la institución del contexto (spec §5–§6). Una pasada:
 * <ol>
 *   <li>Con {@code app.forum.semantic.enabled=false} o {@code AiGateway.status().embedding()} falso no hace nada (ni llama al proveedor).</li>
 *   <li><b>Sonda</b>: {@code embed(["sonda"])} (texto fijo; la caché de embeddings del gateway la abarata) da el modelo y las
 *       dimensiones actuales, así un cambio de modelo se detecta aunque no haya mensajes nuevos.</li>
 *   <li>Lotes de {@code batch-size} hasta {@code max-per-tenant-per-tick} mensajes: lectura en una transacción corta de solo lectura,
 *       {@code embed} <b>fuera de toda transacción</b> y guardado en una transacción nueva ({@link EmbeddingStore#save}: omite lo que
 *       se ocultó o borró entretanto; lo editado se guarda con el hash de lo embebido y la siguiente pasada lo reindexa).</li>
 * </ol>
 * Un fallo del gateway (en la sonda o en un lote) termina la pasada sin excepción y sin perder lo ya guardado; se reintenta en el
 * siguiente tick. Excepción: un {@code AI_PROVIDER_ERROR} de un lote se reintenta texto a texto, y un texto que falla solo o
 * cuyo vector se descarta queda en una espera en memoria ({@link #BACKOFF}, acotada, por réplica) mientras su texto fuente no cambie,
 * para que un mensaje «veneno» no bloquee el indexado de la institución. Un vector incoherente (dimensiones, valores no finitos, norma cero o que no cabe en {@code real}) se descarta. Los
 * avisos nunca llevan textos, vectores ni datos de personas: solo la clase de la excepción o recuentos. Dos réplicas a la vez solo
 * pagan un embedding repetido: el guardado es idempotente ({@code ON CONFLICT}).
 */
@Component
class SemanticIndexJobs {

    private static final Logger log = LoggerFactory.getLogger(SemanticIndexJobs.class);

    /** Texto fijo de la sonda del modelo. */
    static final String PROBE = "sonda";

    /** Espera máxima por cupo del gateway: un job no debe quedarse esperando; si está ocupado, ya habrá otro tick. */
    static final Duration MAX_WAIT = Duration.ofSeconds(5);

    private final EmbeddingStore store;
    private final AiGateway ai;
    private final SemanticProperties props;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    SemanticIndexJobs(EmbeddingStore store, AiGateway ai, SemanticProperties props, PlatformTransactionManager txManager) {
        this.store = store;
        this.ai = ai;
        this.props = props;
        this.read = new TransactionTemplate(txManager);
        this.read.setReadOnly(true);
        this.read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.write = new TransactionTemplate(txManager);
        this.write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private record Model(String id, int dimensions) { }

    private record Probed(Model model, long atNanos) { }

    private record Backoff(byte[] hash, Instant until) { }

    /** Espera de un mensaje cuyo texto falla solo o da un vector inválido: no se reintenta hasta entonces salvo si cambia. */
    static final Duration BACKOFF = Duration.ofHours(6);

    /** Tope de entradas de la espera (memoria acotada); llena, no se anotan más hasta que caduquen. */
    static final int MAX_BACKOFF = 10_000;

    /**
     * Última sonda: el modelo de Embeddings es de la plataforma (no de la institución), así que una sonda vale para todas las
     * instituciones durante un {@code tick}; el estado ({@code status().embedding()}) sí se consulta en cada pasada.
     */
    private volatile Probed probed;

    private final Map<UUID, Backoff> backoff = new ConcurrentHashMap<>();

    /** Una pasada para la institución del contexto; idempotente. */
    void tick() {
        if (!props.enabled()) return;
        Model model = model();
        if (model == null) return;
        Set<UUID> attempted = new HashSet<>();
        int remaining = props.maxPerTenantPerTick();
        boolean[] anySuccess = {false};
        while (remaining > 0) {
            int size = Math.min(props.batchSize(), remaining);
            Map<UUID, byte[]> waiting = waiting();
            List<EmbeddingStore.Pending> batch = read.execute(st -> store.pending(size, model.id(), model.dimensions(), attempted, waiting));
            if (batch == null || batch.isEmpty()) return;
            batch.forEach(p -> {
                attempted.add(p.postId());
                backoff.remove(p.postId());   // vuelve a salir: caducó o su texto cambió
            });
            remaining -= batch.size();

            Outcome outcome = embedBatch(batch, model, anySuccess);
            if (outcome == Outcome.STOP) return;
            if (batch.size() < size) return;
        }
    }

    private enum Outcome { CONTINUE, STOP }

    /**
     * Embebe y guarda un lote. Un {@code AI_PROVIDER_ERROR} de un lote de varios textos puede deberse a uno solo (un texto que el
     * proveedor rechaza siempre): se reintenta cada texto por separado y los que fallan solos quedan en espera, siempre que en la
     * pasada algo haya funcionado (si nada funciona, el proveedor está caído y no se anota nada). Cualquier otro fallo termina la pasada.
     */
    private Outcome embedBatch(List<EmbeddingStore.Pending> batch, Model model, boolean[] anySuccess) {
        EmbeddingResponse response;
        try {
            response = embed(batch);
        } catch (DomainException e) {
            if (e.code() != ErrorCode.AI_PROVIDER_ERROR || batch.size() == 1) return stop(e);
            return oneByOne(batch, model, anySuccess);
        } catch (RuntimeException e) {
            return stop(e);
        }
        if (response == null) return Outcome.STOP;
        anySuccess[0] = true;
        saveAll(batch, response);
        // el modelo cambió durante la pasada: lo guardado lleva su modelo real; la siguiente pasada vuelve a sondear
        if (!model.id().equals(response.modelId()) || model.dimensions() != response.dimensions()) {
            probed = null;
            return Outcome.STOP;
        }
        return Outcome.CONTINUE;
    }

    private Outcome oneByOne(List<EmbeddingStore.Pending> batch, Model model, boolean[] anySuccess) {
        List<EmbeddingStore.Pending> failed = new ArrayList<>();
        for (EmbeddingStore.Pending p : batch) {
            try {
                EmbeddingResponse r = embed(List.of(p));
                if (r == null) return Outcome.STOP;
                anySuccess[0] = true;
                saveAll(List.of(p), r);
                if (!model.id().equals(r.modelId()) || model.dimensions() != r.dimensions()) {
                    probed = null;
                    return Outcome.STOP;
                }
            } catch (DomainException e) {
                if (e.code() != ErrorCode.AI_PROVIDER_ERROR) return stop(e);
                failed.add(p);
                if (!anySuccess[0] && failed.size() >= 2) return stop(e);   // nada funciona: proveedor caído, no un texto
            } catch (RuntimeException e) {
                return stop(e);
            }
        }
        if (!failed.isEmpty() && anySuccess[0]) {
            failed.forEach(this::waitFor);
            log.warn("Embeddings del foro: {} mensajes rechazados por el proveedor quedan en espera", failed.size());
        }
        return Outcome.CONTINUE;
    }

    private Outcome stop(RuntimeException e) {
        log.info("Embeddings del foro fallidos, pasada terminada: {}", e.getClass().getName());
        return Outcome.STOP;
    }

    /** Guarda cada vector válido en su propia transacción: un mensaje borrado entretanto no deshace el resto del lote. */
    private void saveAll(List<EmbeddingStore.Pending> batch, EmbeddingResponse response) {
        for (Valid v : validate(batch, response)) {
            try {
                write.executeWithoutResult(st -> store.save(v.pending().postId(), v.pending().spaceId(), response.modelId(),
                        response.dimensions(), v.vector(), v.norm(), v.pending().hash()));
            } catch (DataIntegrityViolationException e) {
                log.info("Vector de un mensaje del foro no guardado: {}", e.getClass().getName());
            }
        }
    }

    /** Modelo y dimensiones actuales (sonda memorizada durante un tick), o null si la IA de embeddings no está disponible. */
    private Model model() {
        try {
            if (!ai.status().embedding()) return null;
        } catch (RuntimeException e) {
            log.info("Estado de la IA no disponible, pasada omitida: {}", e.getClass().getName());
            return null;
        }
        Probed last = probed;
        if (last != null && System.nanoTime() - last.atNanos() < props.tick().toNanos()) return last.model();
        Model m = probe();
        probed = m == null ? null : new Probed(m, System.nanoTime());
        return m;
    }

    /** Sonda: {@code embed(["sonda"])} fuera de toda transacción; null si falla (sin excepción). */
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

    /** {@code embed} de los textos del lote fuera de toda transacción; null si la respuesta no trae modelo. Los fallos se propagan. */
    private EmbeddingResponse embed(List<EmbeddingStore.Pending> batch) {
        EmbeddingResponse r = ai.embed(new EmbeddingRequest(batch.stream().map(EmbeddingStore.Pending::text).toList(), MAX_WAIT));
        if (r == null || r.modelId() == null || r.modelId().isBlank()) {
            log.warn("Respuesta de embeddings sin modelo: pasada terminada");
            return null;
        }
        return r;
    }

    /** Mensajes en espera vigentes (id → hash del texto fuente con el que fallaron); limpia los caducados. */
    private Map<UUID, byte[]> waiting() {
        Instant now = Instant.now();
        backoff.values().removeIf(b -> !b.until().isAfter(now));
        Map<UUID, byte[]> out = new HashMap<>();
        backoff.forEach((id, b) -> out.put(id, b.hash()));
        return out;
    }

    private void waitFor(EmbeddingStore.Pending p) {
        if (backoff.size() >= MAX_BACKOFF) return;
        backoff.put(p.postId(), new Backoff(p.hash(), Instant.now().plus(BACKOFF)));
    }

    private record Valid(EmbeddingStore.Pending pending, float[] vector, double norm) { }

    /** Vectores coherentes con la respuesta y guardables; el resto se descarta con un aviso de recuento (sin datos). */
    private List<Valid> validate(List<EmbeddingStore.Pending> batch, EmbeddingResponse r) {
        List<Valid> out = new ArrayList<>();
        if (r.vectors() == null || r.vectors().size() != batch.size() || r.dimensions() <= 0) {
            log.warn("Embeddings descartados: la respuesta no corresponde al lote ({} vectores para {} textos)",
                    r.vectors() == null ? 0 : r.vectors().size(), batch.size());
            return out;   // respuesta rota del lote entero: no se culpa a ningún mensaje
        }
        int discarded = 0;
        for (int i = 0; i < batch.size(); i++) {
            float[] v = usable(r.vectors().get(i), r.dimensions());
            if (v == null) {
                discarded++;
                waitFor(batch.get(i));
                continue;
            }
            double sum = 0;
            for (float x : v) sum += (double) x * x;
            out.add(new Valid(batch.get(i), v, Math.sqrt(sum)));
        }
        if (discarded > 0) log.warn("Embeddings descartados: {} de {} vectores con dimensiones, valores o norma no válidos", discarded, batch.size());
        return out;
    }

    /**
     * Copia guardable del vector o null: longitud = dimensiones declaradas, todos los valores finitos y norma (acumulada en
     * {@code double}) finita y mayor que cero también como {@code real}. Los subnormales se guardan como 0 (Postgres puede
     * rechazarlos al leer el literal y no cambian el parecido).
     */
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
