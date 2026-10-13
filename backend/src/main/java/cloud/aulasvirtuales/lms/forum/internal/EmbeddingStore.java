package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.forum.internal.SpaceView.Kind;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Vectores de los mensajes del foro para la búsqueda semántica ({@code forum_post_embedding}, RLS forzada). Cada método exige una
 * transacción del llamador ({@link Propagation#MANDATORY}): la transacción JPA lleva app.tenant_id a la conexión
 * ({@link TenantContext}) y quien llama decide dónde empieza y acaba, para no llamar nunca a la IA con una abierta.
 */
@Component
class EmbeddingStore {

    /**
     * Un mensaje que necesita (re)indexado: su texto ya calculado ({@link SemanticText}) y el hash de ese texto, que es el que se
     * guardará aunque el mensaje cambie entre la lectura y el guardado (así la siguiente pasada lo reindexa).
     */
    record Pending(UUID postId, UUID spaceId, String text, byte[] hash) { }

    private static final String SELECT = """
            SELECT p.id, p.created_at, t.space_id, s.kind, p.depth, t.title, p.body, e.text_hash
              FROM forum_post p
              JOIN forum_topic t ON t.id = p.topic_id
              JOIN forum_space s ON s.id = t.space_id
              LEFT JOIN forum_post_embedding e ON e.post_id = p.id
             WHERE p.hidden_at IS NULL AND p.deleted_at IS NULL
               AND %s
               AND NOT (p.id = ANY(CAST(:exclude AS uuid[])))%s
             ORDER BY p.created_at DESC, p.id DESC
             LIMIT :page""";

    /** Sin fila, o con fila de otro modelo u otras dimensiones: necesita indexado seguro (salvo texto demasiado corto). */
    private static final String STALE = "(e.post_id IS NULL OR e.model_id <> :model OR e.dimensions <> :dims)";

    /**
     * Fila del modelo actual cuyo texto pudo cambiar: el cuerpo solo cambia al editar (que fija {@code edited_at}) y el título
     * del tema solo cuenta en la raíz fuera de los vídeos. El hash se compara en Java contra el guardado (sin comparar fechas:
     * una edición concurrente con el guardado nunca se pierde).
     */
    private static final String MAYBE_CHANGED = """
            e.model_id = :model AND e.dimensions = :dims
                   AND (p.edited_at IS NOT NULL OR (p.depth = 0 AND s.kind <> 'VIDEO'))""";

    private static final String AFTER = "\n   AND (p.created_at, p.id) < (CAST(:afterAt AS timestamptz), CAST(:afterId AS uuid))";

    private static final String SAVE = """
            INSERT INTO forum_post_embedding (post_id, tenant_id, space_id, model_id, dimensions, vector, norm, text_hash, embedded_at)
            SELECT p.id, p.tenant_id, t.space_id, :model, :dims, CAST(:vector AS real[]), :norm, :hash, now()
              FROM forum_post p
              JOIN forum_topic t ON t.id = p.topic_id
             WHERE p.id = :post AND t.space_id = :space AND p.hidden_at IS NULL AND p.deleted_at IS NULL
            ON CONFLICT (post_id) DO UPDATE
               SET space_id = EXCLUDED.space_id, model_id = EXCLUDED.model_id, dimensions = EXCLUDED.dimensions,
                   vector = EXCLUDED.vector, norm = EXCLUDED.norm, text_hash = EXCLUDED.text_hash, embedded_at = EXCLUDED.embedded_at""";

    private static final int MIN_PAGE = 200;

    private final JdbcClient jdbc;

    EmbeddingStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Hasta {@code limit} mensajes visibles (no ocultos ni eliminados) que necesitan (re)indexado para el modelo {@code modelId}
     * de {@code dimensions} dimensiones: primero los que no tienen fila o la tienen de otro modelo, después los que tienen fila del
     * modelo actual con otro hash; en cada grupo, los más recientes primero. Se saltan los de {@code exclude} (ya intentados en
     * esta pasada) y los de texto demasiado corto.
     */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    List<Pending> pending(int limit, String modelId, int dimensions, Collection<UUID> exclude) {
        List<Pending> out = new ArrayList<>();
        String excluded = exclude.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
        scan(out, limit, STALE, false, modelId, dimensions, excluded);
        if (out.size() < limit) scan(out, limit, MAYBE_CHANGED, true, modelId, dimensions, excluded);
        return out;
    }

    private record Candidate(UUID id, OffsetDateTime createdAt, Optional<Pending> pending) { }

    /** Recorre el grupo por páginas (cursor por {@code created_at, id}) hasta reunir {@code limit} o agotarlo. */
    private void scan(List<Pending> out, int limit, String where, boolean compareHash, String modelId, int dimensions, String excluded) {
        int page = Math.max(limit, MIN_PAGE);
        Candidate last = null;
        while (out.size() < limit) {
            JdbcClient.StatementSpec spec = jdbc.sql(SELECT.formatted(where, last == null ? "" : AFTER))
                    .param("model", modelId).param("dims", dimensions).param("exclude", excluded).param("page", page);
            if (last != null) spec = spec.param("afterAt", last.createdAt()).param("afterId", last.id());
            List<Candidate> rows = spec.query((rs, n) -> {
                UUID id = rs.getObject("id", UUID.class);
                UUID space = rs.getObject("space_id", UUID.class);
                Optional<String> text = SemanticText.of(rs.getString("title"), rs.getString("body"), rs.getInt("depth") == 0,
                        Kind.valueOf(rs.getString("kind")));
                byte[] stored = rs.getBytes("text_hash");
                Optional<Pending> p = text.map(t -> new Pending(id, space, t, SemanticText.hash(t)))
                        .filter(c -> !compareHash || !Arrays.equals(c.hash(), stored));
                return new Candidate(id, rs.getObject("created_at", OffsetDateTime.class), p);
            }).list();
            for (Candidate c : rows) {
                if (out.size() == limit) return;
                c.pending().ifPresent(out::add);
            }
            if (rows.size() < page) return;
            last = rows.get(rows.size() - 1);
        }
    }

    /**
     * Guarda (o reemplaza) el vector del mensaje si sigue visible y en {@code spaceId}; un mensaje oculto, eliminado o borrado
     * entre la lectura y el guardado no se guarda. {@code true} si se escribió la fila.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean save(UUID postId, UUID spaceId, String modelId, int dims, float[] vector, double norm, byte[] hash) {
        if (vector.length != dims || dims <= 0) throw new IllegalArgumentException("dimensiones incoherentes");
        StringBuilder literal = new StringBuilder(dims * 12).append('{');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) literal.append(',');
            literal.append(Float.toString(vector[i]));
        }
        literal.append('}');
        return jdbc.sql(SAVE).param("post", postId).param("space", spaceId).param("model", modelId).param("dims", dims)
                .param("vector", literal.toString()).param("norm", (float) norm).param("hash", hash).update() == 1;
    }
}
