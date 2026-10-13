package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.EmbeddingRequest;
import cloud.aulasvirtuales.lms.ai.EmbeddingResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * siguiente tick. Un vector incoherente (dimensiones, valores no finitos, norma cero o que no cabe en {@code real}) se descarta. Los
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

    /** Una pasada para la institución del contexto; idempotente. */
    void tick() {
        if (!props.enabled()) return;
        Model model = probe();
        if (model == null) return;
        Set<java.util.UUID> attempted = new HashSet<>();
        int remaining = props.maxPerTenantPerTick();
        while (remaining > 0) {
            int size = Math.min(props.batchSize(), remaining);
            List<EmbeddingStore.Pending> batch = read.execute(st -> store.pending(size, model.id(), model.dimensions(), attempted));
            if (batch == null || batch.isEmpty()) return;
            batch.forEach(p -> attempted.add(p.postId()));
            remaining -= batch.size();

            EmbeddingResponse response = embed(batch.stream().map(EmbeddingStore.Pending::text).toList());
            if (response == null) return;
            List<Valid> valid = validate(batch, response);
            if (!valid.isEmpty()) {
                write.executeWithoutResult(st -> valid.forEach(v -> store.save(v.pending().postId(), v.pending().spaceId(),
                        response.modelId(), response.dimensions(), v.vector(), v.norm(), v.pending().hash())));
            }
            // el modelo cambió durante la pasada: lo guardado lleva su modelo real; la siguiente pasada vuelve a sondear
            if (!model.id().equals(response.modelId()) || model.dimensions() != response.dimensions()) return;
            if (batch.size() < size) return;
        }
    }

    /** Modelo y dimensiones actuales, o null si la IA de embeddings no está disponible (sin excepción). */
    private Model probe() {
        try {
            if (!ai.status().embedding()) return null;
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

    /** {@code embed} fuera de toda transacción; null si falla (sin excepción). */
    private EmbeddingResponse embed(List<String> texts) {
        try {
            EmbeddingResponse r = ai.embed(new EmbeddingRequest(texts, MAX_WAIT));
            if (r == null || r.modelId() == null || r.modelId().isBlank()) {
                log.warn("Respuesta de embeddings sin modelo: pasada terminada");
                return null;
            }
            return r;
        } catch (RuntimeException e) {
            log.info("Embeddings del foro fallidos, pasada terminada: {}", e.getClass().getName());
            return null;
        }
    }

    private record Valid(EmbeddingStore.Pending pending, float[] vector, double norm) { }

    /** Vectores coherentes con la respuesta y guardables; el resto se descarta con un aviso de recuento (sin datos). */
    private static List<Valid> validate(List<EmbeddingStore.Pending> batch, EmbeddingResponse r) {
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
