package cloud.aulasvirtuales.lms.media.internal.videoservice;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Vectores de los chunks del conocimiento de los vídeos ({@code media_video_chunk_embedding}, RLS forzada), calcado de
 * {@code EmbeddingStore} del foro. Cada método exige una transacción del llamador ({@link Propagation#MANDATORY}): la transacción lleva
 * app.tenant_id a la conexión ({@link TenantContext}) y quien llama decide dónde empieza y acaba, para no llamar nunca a la IA con una
 * abierta. El módulo {@code media} no conoce cursos ni ítems: la búsqueda recibe los vídeos visibles ya resueltos por quien llama.
 */
@Component
public class VideoChunkEmbeddingStore {

    /** Un chunk que necesita (re)indexado: su texto y el {@code text_hash} leído, que es el que se guarda con el vector. */
    public record Pending(UUID chunkId, UUID tenantId, UUID videoId, String text, byte[] hash) { }

    /**
     * Un acierto de la búsqueda: {@code chunkId} es el id del chunk en el servicio ({@code <videoId>:a<arev>:…}); {@code snippet}, los
     * primeros {@value #SNIPPET} caracteres del texto; {@code score}, el parecido de coseno real en [-1, 1]:
     * {@code forum_dot(vector, q) / (norma guardada × norma de la consulta)} (el spec §3.9 divide solo por la norma guardada; el orden es el mismo).
     */
    public record Hit(UUID videoId, String chunkId, String kind, Integer chapter, double startSec, double endSec, String snippet, double score) { }

    /** Tope de vectores leídos por búsqueda (spec §3.9: candidatos ≤ 2 000). */
    public static final int MAX_CANDIDATES = 2_000;

    /** Caracteres del extracto de cada acierto. */
    public static final int SNIPPET = 300;

    /**
     * Chunks de la institución (con texto no vacío: nunca se embebe un blanco) sin vector, con vector de otro modelo u otras dimensiones, o cuyo texto ya no tiene el hash guardado.
     * {@code tenant_id} explícito (no solo RLS). Se saltan los ya intentados en la pasada ({@code :exclude}) y los apartados por el job
     * mientras su texto conserve el hash anotado (pares {@code (id, hash)}): un cambio de texto los libera solo.
     */
    private static final String PENDING = """
            SELECT c.id, c.tenant_id, c.video_id, c.text, c.text_hash
              FROM media_video_chunk c
              LEFT JOIN media_video_chunk_embedding e ON e.chunk_id = c.id
             WHERE c.tenant_id = :tenant AND btrim(c.text, E' \\t\\n\\r\\f') <> ''
               AND (e.chunk_id IS NULL OR e.model_id <> :model OR e.dimensions <> :dims OR e.text_hash <> c.text_hash)
               AND NOT (c.id = ANY(CAST(:exclude AS uuid[])))
               AND NOT EXISTS (SELECT 1 FROM unnest(CAST(:sid AS uuid[]), CAST(:shash AS text[])) h(id, hex)
                                WHERE h.id = c.id AND decode(h.hex, 'hex') = c.text_hash)
             ORDER BY c.video_id, c.start_sec, c.id
             LIMIT :limit""";

    /** Solo si el chunk sigue existiendo en ese vídeo e institución (un vídeo borrado o una ingesta nueva entretanto no se guardan). */
    private static final String SAVE = """
            INSERT INTO media_video_chunk_embedding (chunk_id, tenant_id, video_id, model_id, dimensions, vector, norm, text_hash, embedded_at)
            SELECT c.id, c.tenant_id, c.video_id, :model, :dims, CAST(:vector AS real[]), :norm, :hash, now()
              FROM media_video_chunk c
             WHERE c.id = :chunk AND c.video_id = :video AND c.tenant_id = :tenant
            ON CONFLICT (chunk_id) DO UPDATE
               SET model_id = EXCLUDED.model_id, dimensions = EXCLUDED.dimensions, vector = EXCLUDED.vector, norm = EXCLUDED.norm,
                   text_hash = EXCLUDED.text_hash, embedded_at = EXCLUDED.embedded_at""";

    /**
     * Candidatos: hasta {@value #MAX_CANDIDATES} vectores vigentes (hash igual al del chunk) del modelo y las dimensiones de la consulta
     * en los vídeos dados; parecido = {@code forum_dot(vector, :q) / (norm × norma de la consulta)}; orden por parecido y id.
     */
    private static final String SEARCH = """
            WITH candidates AS (
                SELECT e.chunk_id, e.vector, e.norm
                  FROM media_video_chunk_embedding e
                  JOIN media_video_chunk c ON c.id = e.chunk_id AND c.text_hash = e.text_hash
                 WHERE e.tenant_id = :tenant AND e.video_id = ANY(CAST(:videos AS uuid[])) AND e.model_id = :model AND e.dimensions = :dims
                 ORDER BY e.video_id, c.start_sec, e.chunk_id
                 LIMIT :candidates
            )
            SELECT c.video_id, c.chunk_id, c.kind, c.chapter, c.start_sec, c.end_sec, left(c.text, :snippet) AS snippet,
                   forum_dot(k.vector, CAST(:q AS real[])) / (k.norm * :qnorm) AS score
              FROM candidates k
              JOIN media_video_chunk c ON c.id = k.chunk_id
             ORDER BY score DESC, c.id
             LIMIT :limit""";

    private final JdbcClient jdbc;

    public VideoChunkEmbeddingStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Hasta {@code limit} chunks pendientes de la institución del contexto para el modelo {@code modelId} de {@code dims} dimensiones. */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<Pending> pending(String modelId, int dims, int limit) { return pending(modelId, dims, limit, List.of(), Map.of()); }

    /** Como {@link #pending(String, int, int)}, saltando los de {@code exclude} y los de {@code skip} cuyo texto conserva el hash anotado. */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<Pending> pending(String modelId, int dims, int limit, Collection<UUID> exclude, Map<UUID, byte[]> skip) {
        List<UUID> skipIds = List.copyOf(skip.keySet());
        return jdbc.sql(PENDING).param("tenant", TenantContext.require()).param("model", modelId).param("dims", dims)
                .param("exclude", uuids(exclude)).param("sid", uuids(skipIds))
                .param("shash", skipIds.stream().map(id -> HexFormat.of().formatHex(skip.get(id))).collect(Collectors.joining(",", "{", "}")))
                .param("limit", limit)
                .query((rs, n) -> new Pending(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class),
                        rs.getObject("video_id", UUID.class), rs.getString("text"), rs.getBytes("text_hash")))
                .list();
    }

    /** Guarda (o reemplaza) el vector del chunk si sigue existiendo; {@code true} si se escribió la fila. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean save(UUID chunkId, UUID tenantId, UUID videoId, String modelId, int dims, float[] vector, float norm, byte[] hash) {
        if (vector.length != dims || dims <= 0) throw new IllegalArgumentException("dimensiones incoherentes");
        return jdbc.sql(SAVE).param("chunk", chunkId).param("tenant", tenantId).param("video", videoId).param("model", modelId)
                .param("dims", dims).param("vector", literal(vector)).param("norm", norm).param("hash", hash).update() == 1;
    }

    /**
     * Hasta {@code limit} chunks de {@code visibleVideoIds} parecidos a {@code query} (vector del modelo {@code modelId}; sus dimensiones
     * = {@code query.length}); ver {@link #SEARCH}. Sin vídeos visibles, o con una consulta de norma cero, no hay resultados.
     */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<Hit> search(Collection<UUID> visibleVideoIds, String modelId, float[] query, int limit) {
        if (visibleVideoIds.isEmpty() || query.length == 0 || limit <= 0) return List.of();
        double sum = 0;
        for (float x : query) sum += (double) x * x;
        double qnorm = Math.sqrt(sum);
        if (!(qnorm > 0) || !Double.isFinite(qnorm)) return List.of();
        return jdbc.sql(SEARCH).param("tenant", TenantContext.require()).param("videos", uuids(visibleVideoIds)).param("model", modelId).param("dims", query.length)
                .param("candidates", MAX_CANDIDATES).param("snippet", SNIPPET).param("q", literal(query)).param("qnorm", qnorm)
                .param("limit", limit)
                .query((rs, n) -> new Hit(rs.getObject("video_id", UUID.class), rs.getString("chunk_id"), rs.getString("kind"),
                        rs.getObject("chapter", Integer.class), rs.getDouble("start_sec"), rs.getDouble("end_sec"), rs.getString("snippet"),
                        rs.getDouble("score")))
                .list();
    }

    /** ¿Hay algún vector del modelo y las dimensiones dados en esos vídeos? (si no, la búsqueda aún no está lista). */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public boolean hasVectors(Collection<UUID> videoIds, String modelId, int dims) {
        if (videoIds.isEmpty()) return false;
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM media_video_chunk_embedding
                                WHERE tenant_id = :tenant AND video_id = ANY(CAST(:videos AS uuid[]))
                                  AND model_id = :model AND dimensions = :dims)""")
                .param("tenant", TenantContext.require()).param("videos", uuids(videoIds)).param("model", modelId).param("dims", dims).query(Boolean.class).single();
    }

    /** ¿Hay algún vector, del modelo que sea, en esos vídeos? (antes de embeber la consulta: sin ninguno no se gasta embedding). */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public boolean hasAnyVectors(Collection<UUID> videoIds) {
        if (videoIds.isEmpty()) return false;
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM media_video_chunk_embedding
                                WHERE tenant_id = :tenant AND video_id = ANY(CAST(:videos AS uuid[])))""")
                .param("tenant", TenantContext.require()).param("videos", uuids(videoIds)).query(Boolean.class).single();
    }

    private static String uuids(Collection<UUID> ids) { return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}")); }

    /** Literal de {@code real[]} ({@code {1.0,-2.5E-4,…}}), pasado siempre como parámetro. */
    private static String literal(float[] vector) {
        StringBuilder literal = new StringBuilder(vector.length * 12).append('{');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) literal.append(',');
            literal.append(Float.toString(vector[i]));
        }
        return literal.append('}').toString();
    }
}
