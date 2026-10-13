package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.EmbeddingRequest;
import cloud.aulasvirtuales.lms.ai.EmbeddingResponse;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.AuthorView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Búsqueda por significado en un espacio del foro (spec §6). Mismas reglas de acceso, de entrada y de visibilidad que la búsqueda
 * por palabras ({@link ForumSearchService}, {@link SearchVisibility}); solo devuelve mensajes (nunca aciertos de «título oculto»).
 *
 * <p>Orden: autorización (404) y validación de {@code q} (422) en una transacción corta de lectura; después, <b>fuera de toda
 * transacción</b>, el estado de la IA y un único {@code embed} de la consulta; por último la consulta SQL en otra transacción de
 * lectura. El método público no es transaccional a propósito ({@link AiGateway#embed} lanza dentro de una). Cualquier fallo de la
 * IA (apagada, sin configurar, ocupada, error del proveedor o respuesta inservible) responde 200 con {@code UNAVAILABLE} y la lista
 * vacía, nunca un 5xx; la búsqueda por palabras sigue disponible. Los registros nunca llevan la consulta ni vectores.
 */
@Service
public class SemanticSearchService {

    private static final Logger log = LoggerFactory.getLogger(SemanticSearchService.class);

    public static final String OK = "OK";
    /** El espacio aún no tiene ningún vector del modelo actual (el indexado no ha pasado o el modelo cambió). */
    public static final String NOT_READY = "NOT_READY";
    /** La IA de embeddings no está activa o falló: lista vacía. */
    public static final String UNAVAILABLE = "UNAVAILABLE";

    /** Espera máxima por cupo del gateway: quien busca está esperando la respuesta. */
    static final Duration MAX_WAIT = Duration.ofSeconds(3);

    /** Los campos de {@link ForumSearchService.SearchHit} más el parecido de coseno redondeado a 3 decimales. */
    public record SemanticHit(UUID topicId, UUID postId, String topicTitle, String snippet, AuthorView author, Instant createdAt,
                              String category, double score) { }

    /** {@code status}: {@link #OK}, {@link #NOT_READY} o {@link #UNAVAILABLE}. Sin cursor: un único tramo de resultados. */
    public record SemanticPage(List<SemanticHit> items, String status) { }

    private record Query(String modelId, float[] vector, double norm) { }

    private record Authorized(ForumAccess.Ctx ctx, String q, RespondFirstFilter.Scope scope) { }

    private final ForumAccess access;
    private final RespondFirstFilter readFilter;
    private final EmbeddingStore store;
    private final ForumViews views;
    private final SemanticProperties props;
    private final AiGateway ai;
    private final TransactionTemplate read;

    SemanticSearchService(ForumAccess access, RespondFirstFilter readFilter, EmbeddingStore store, ForumViews views,
                          SemanticProperties props, AiGateway ai, PlatformTransactionManager txManager) {
        this.access = access;
        this.readFilter = readFilter;
        this.store = store;
        this.views = views;
        this.props = props;
        this.ai = ai;
        this.read = new TransactionTemplate(txManager);
        this.read.setReadOnly(true);
    }

    /** @param q 2..100 caracteres tras recortar, sin caracteres de control (si no ⇒ 422, tras autorizar) */
    public SemanticPage search(SpaceRef space, String q) {
        Authorized auth = read.execute(st -> {
            ForumAccess.Ctx ctx = access.requireView(space);
            String query = ForumSearchService.requireQuery(q);
            return new Authorized(ctx, query, readFilter.visibleTo(ctx));
        });
        Query query = embed(auth.q());
        if (query == null) return new SemanticPage(List.of(), UNAVAILABLE);

        return read.execute(st -> {
            UUID spaceId = auth.ctx().space().id();
            List<EmbeddingStore.Similar> rows = store.similar(spaceId, auth.scope(), query.modelId(), query.vector(), query.norm(),
                    props.maxCandidates(), props.minSimilarity(), props.limit());
            if (rows.isEmpty() && !store.hasVectors(spaceId, query.modelId(), query.vector().length)) {
                return new SemanticPage(List.of(), NOT_READY);
            }
            Map<UUID, AuthorView> authors = views.authors(rows.stream().map(EmbeddingStore.Similar::authorId).toList());
            List<SemanticHit> items = rows.stream().map(h -> new SemanticHit(h.topicId(), h.postId(),
                    ForumViews.canSeeContent(auth.ctx(), h.rootAuthorId(), h.rootHidden(), h.rootDeleted()) ? h.title() : null,
                    ForumViews.excerpt(h.bodyHead()), authors.get(h.authorId()), h.createdAt(), h.category(), round(h.score())))
                    .toList();
            return new SemanticPage(items, OK);
        });
    }

    /**
     * El vector de la consulta (una sola llamada a {@code embed}, fuera de transacción), o null si la IA de embeddings no está
     * activa, falla o responde algo inservible (sin modelo, otro número de vectores, dimensiones o valores no válidos, norma cero).
     */
    private Query embed(String q) {
        try {
            if (!ai.status().embedding()) return null;
            EmbeddingResponse r = ai.embed(new EmbeddingRequest(List.of(q), MAX_WAIT));
            if (r == null || r.modelId() == null || r.modelId().isBlank() || r.vectors() == null || r.vectors().size() != 1
                    || r.dimensions() <= 0) {
                log.info("Búsqueda semántica: respuesta de embeddings inservible");
                return null;
            }
            float[] v = SemanticIndexJobs.usable(r.vectors().getFirst(), r.dimensions());
            if (v == null) {
                log.info("Búsqueda semántica: vector de la consulta no válido");
                return null;
            }
            double sum = 0;
            for (float x : v) sum += (double) x * x;
            return new Query(r.modelId(), v, Math.sqrt(sum));
        } catch (DomainException e) {
            log.debug("Búsqueda semántica no disponible: {}", e.code());
            return null;
        } catch (RuntimeException e) {
            log.info("Búsqueda semántica no disponible: {}", e.getClass().getName());
            return null;
        }
    }

    /** Parecido redondeado a 3 decimales y acotado a [-1, 1] (el redondeo de {@code real} puede pasar de 1 por muy poco). */
    static double round(double score) {
        return Math.round(Math.clamp(score, -1.0, 1.0) * 1000) / 1000.0;
    }
}
