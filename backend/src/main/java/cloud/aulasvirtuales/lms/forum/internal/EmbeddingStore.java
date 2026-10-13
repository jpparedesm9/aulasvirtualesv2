package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.forum.internal.SpaceView.Kind;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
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
     * Un mensaje que necesita (re)indexado: su texto ya calculado ({@link SemanticText#of}) y el hash de su texto fuente
     * ({@link SemanticText#sourceHash}), que es el que se guardará aunque el mensaje cambie entre la lectura y el guardado (así la
     * siguiente pasada lo reindexa).
     */
    record Pending(UUID postId, UUID spaceId, String text, byte[] hash) { }

    /** Hash del texto fuente calculado en SQL; idéntico a {@link SemanticText#sourceHash} (lo fija una prueba). */
    static final String SOURCE_HASH =
            "sha256(convert_to(CASE WHEN p.depth = 0 AND s.kind <> 'VIDEO' THEN t.title ELSE '' END || E'\\n\\n' || p.body, 'UTF8'))";

    /**
     * Mensajes visibles de la institución (índice {@code forum_post_visible_recent_idx}) que necesitan indexado: sin fila, con fila
     * de otro modelo u otras dimensiones, o cuyo texto fuente ya no tiene el hash guardado. La comparación del hash es SQL: en
     * régimen estable ninguna fila llega a Java. Una respuesta de menos de 3 caracteres sin espacios en los extremos nunca se
     * indexa y se descarta aquí para no releerla en cada pasada (el filtro fino de {@link SemanticText#of} sigue en Java).
     */
    private static final String SELECT = """
            SELECT p.id, p.created_at, t.space_id, s.kind, p.depth, t.title, p.body
              FROM forum_post p
              JOIN forum_topic t ON t.id = p.topic_id
              JOIN forum_space s ON s.id = t.space_id
              LEFT JOIN forum_post_embedding e ON e.post_id = p.id
             WHERE p.tenant_id = :tenant AND p.hidden_at IS NULL AND p.deleted_at IS NULL
               AND (length(btrim(p.body, E' \\t\\n\\r\\f')) >= 3 OR (p.depth = 0 AND s.kind <> 'VIDEO'))
               AND (e.post_id IS NULL OR e.model_id <> :model OR e.dimensions <> :dims OR e.text_hash <> %s)
               AND NOT (p.id = ANY(CAST(:exclude AS uuid[])))%s
             ORDER BY p.created_at DESC, p.id DESC
             LIMIT :page""";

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

    private record Candidate(UUID id, OffsetDateTime createdAt, Optional<Pending> pending) { }

    private final JdbcClient jdbc;
    private final AtomicLong candidatesRead = new AtomicLong();

    EmbeddingStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** La consulta de {@link #pending} (con o sin cursor); visible para el {@code EXPLAIN} de las pruebas. */
    static String pendingSql(boolean after) { return SELECT.formatted(SOURCE_HASH, after ? AFTER : ""); }

    /** Filas de mensajes (con título y cuerpo) leídas por {@link #pending} desde el arranque; para medir el coste en pruebas. */
    long candidatesRead() { return candidatesRead.get(); }

    /**
     * Hasta {@code limit} mensajes visibles que necesitan (re)indexado para el modelo {@code modelId} de {@code dimensions}
     * dimensiones, los más recientes primero. Se saltan los de {@code exclude} (ya intentados en esta pasada), los de
     * {@code backoff} cuyo texto fuente conserva el hash anotado (en espera tras fallar) y los de texto demasiado corto.
     */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    List<Pending> pending(int limit, String modelId, int dimensions, Collection<UUID> exclude, Map<UUID, byte[]> backoff) {
        List<Pending> out = new ArrayList<>();
        String excluded = exclude.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
        int page = limit;   // en régimen normal Java no descarta nada: cada fila leída es un pendiente
        UUID lastId = null;
        OffsetDateTime lastAt = null;
        while (out.size() < limit) {
            JdbcClient.StatementSpec spec = jdbc.sql(pendingSql(lastId != null))
                    .param("tenant", TenantContext.require()).param("model", modelId).param("dims", dimensions)
                    .param("exclude", excluded).param("page", page);
            if (lastId != null) spec = spec.param("afterAt", lastAt).param("afterId", lastId);
            List<Candidate> rows = spec.query((rs, n) -> {
                UUID id = rs.getObject("id", UUID.class);
                UUID space = rs.getObject("space_id", UUID.class);
                String title = rs.getString("title");
                String body = rs.getString("body");
                boolean root = rs.getInt("depth") == 0;
                Kind kind = Kind.valueOf(rs.getString("kind"));
                byte[] hash = SemanticText.sourceHash(title, body, root, kind);
                byte[] waiting = backoff.get(id);
                Optional<Pending> p = waiting != null && Arrays.equals(waiting, hash) ? Optional.empty()
                        : SemanticText.of(title, body, root, kind).map(t -> new Pending(id, space, t, hash));
                return new Candidate(id, rs.getObject("created_at", OffsetDateTime.class), p);
            }).list();
            candidatesRead.addAndGet(rows.size());
            for (Candidate c : rows) {
                if (out.size() == limit) return out;
                c.pending().ifPresent(out::add);
            }
            if (rows.size() < page) return out;
            lastId = rows.get(rows.size() - 1).id();
            lastAt = rows.get(rows.size() - 1).createdAt();
        }
        return out;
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
