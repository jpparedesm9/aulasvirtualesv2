package cloud.aulasvirtuales.lms.forum.internal;

import static cloud.aulasvirtuales.lms.forum.internal.TopicStore.instant;

import cloud.aulasvirtuales.lms.forum.internal.SpaceView.Kind;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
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
     * indexa y se descarta aquí para no releerla en cada pasada (el filtro fino de {@link SemanticText#of} sigue en Java). Los
     * mensajes apartados por el job (demasiado cortos para Java o en espera tras fallar) llegan como pares {@code (id, hash)}: se
     * saltan mientras su texto fuente conserve ese hash, así que un cambio de texto los libera solo.
     * Coste conocido y aceptado: en régimen estable la consulta aún calcula el hash de cada mensaje visible de la institución en
     * cada pasada (~25 ms por 5 000 mensajes); guardar el hash en {@code forum_post} sería la mejora posterior.
     */
    private static final String SELECT = """
            SELECT p.id, p.created_at, t.space_id, s.kind, p.depth, t.title, p.body
              FROM forum_post p
              JOIN forum_topic t ON t.id = p.topic_id
              JOIN forum_space s ON s.id = t.space_id
              LEFT JOIN forum_post_embedding e ON e.post_id = p.id
             WHERE p.tenant_id = :tenant AND p.hidden_at IS NULL AND p.deleted_at IS NULL
               AND (length(btrim(p.body, E' \\t\\n\\r\\f')) >= 3 OR (p.depth = 0 AND s.kind <> 'VIDEO'))
               AND (e.post_id IS NULL OR e.model_id <> :model OR e.dimensions <> :dims OR e.text_hash <> %1$s)
               AND NOT (p.id = ANY(CAST(:exclude AS uuid[])))
               AND NOT EXISTS (SELECT 1 FROM unnest(CAST(:sid AS uuid[]), CAST(:shash AS text[])) h(id, hex)
                                WHERE h.id = p.id AND decode(h.hex, 'hex') = %1$s)%2$s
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

    /**
     * Producto escalar del vector candidato {@code c.vector} con la consulta {@code :q}, en línea. Es la misma suma que
     * {@code forum_dot} (V22), escrita en la consulta porque esa función SQL no se puede «inlinear» (lleva una subconsulta) y
     * llamarla por fila cuesta ~5 veces más (ver {@code SemanticSearchPerformanceTest}). A diferencia de {@code forum_dot} no da
     * NULL con longitudes distintas, pero aquí nunca difieren: solo entran filas con {@code dimensions = :dims}
     * ({@code CHECK cardinality(vector) = dimensions}) y la consulta tiene exactamente {@code :dims} valores.
     */
    static final String DOT = "(SELECT sum(x::float8 * y::float8) FROM unnest(c.vector, CAST(:q AS real[])) AS u(x, y))";

    /**
     * Búsqueda por significado en un espacio. Candidatos: los {@code :candidates} mensajes más recientes del espacio con vector del
     * modelo y las dimensiones de la consulta que cumplen el predicado de visibilidad de la búsqueda por palabras
     * ({@link SearchVisibility#post}, sobre el mensaje y su tema: la fila del vector no se cree por sí sola, ni su
     * {@code space_id}). Parecido de coseno = {@link #DOT} / (norma × norma de la consulta); se filtra por {@code :min} y se
     * ordena por parecido y id. El título y la raíz se leen como en {@link SearchStore} (quien llama decide si el título se ve).
     */
    private static final String SIMILAR = """
            WITH candidates AS (
                SELECT e.post_id, e.vector, e.norm
                  FROM forum_post_embedding e
                  JOIN forum_post p ON p.id = e.post_id
                  JOIN forum_topic t ON t.id = p.topic_id
                 WHERE e.space_id = :space AND e.model_id = :model AND e.dimensions = :dims AND {POST_VISIBLE}
                 ORDER BY p.created_at DESC, p.id DESC
                 LIMIT :candidates
            ),
            scored AS (
                SELECT c.post_id, {DOT} / (c.norm * :qnorm) AS score FROM candidates c
            )
            SELECT s.score, p.id AS post_id, t.id AS topic_id, t.category, t.title, p.author_id, p.created_at,
                   r.author_id AS root_author_id, r.hidden_at IS NOT NULL AS root_hidden, r.deleted_at IS NOT NULL AS root_deleted,
                   left(p.body, {HEAD}) AS body_head
              FROM scored s
              JOIN forum_post p ON p.id = s.post_id
              JOIN forum_topic t ON t.id = p.topic_id
              JOIN forum_post r ON r.topic_id = t.id AND r.depth = 0
             WHERE s.score >= :min
             ORDER BY s.score DESC, p.id DESC
             LIMIT :limit""";

    /** Caracteres del cuerpo leídos para el extracto ({@link ForumViews#excerpt} colapsa espacios y corta a 200). */
    static final int BODY_HEAD = 1_000;

    /**
     * Un acierto de la búsqueda por significado: {@code score} es el parecido de coseno sin redondear; {@code root*} describe la
     * raíz del tema (decide si {@code title} se entrega); {@code bodyHead}, el principio del cuerpo para el extracto.
     */
    record Similar(UUID postId, double score, UUID topicId, String category, String title, UUID authorId, Instant createdAt,
                   UUID rootAuthorId, boolean rootHidden, boolean rootDeleted, String bodyHead) { }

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
     * dimensiones, los más recientes primero. Se saltan (en SQL) los de {@code exclude} (ya intentados en esta pasada) y los de
     * {@code skip} cuyo texto fuente conserva el hash anotado. Los que Java descarta por demasiado cortos se notifican a
     * {@code tooShort} (id y hash del texto fuente) para que quien llama los aparte.
     */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    List<Pending> pending(int limit, String modelId, int dimensions, Collection<UUID> exclude, Map<UUID, byte[]> skip,
                          BiConsumer<UUID, byte[]> tooShort) {
        List<Pending> out = new ArrayList<>();
        String excluded = exclude.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
        List<UUID> skipIds = new ArrayList<>(skip.keySet());
        String sid = skipIds.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
        String shash = skipIds.stream().map(id -> HexFormat.of().formatHex(skip.get(id))).collect(Collectors.joining(",", "{", "}"));
        int page = limit;   // en régimen normal Java no descarta nada: cada fila leída es un pendiente
        UUID lastId = null;
        OffsetDateTime lastAt = null;
        while (out.size() < limit) {
            JdbcClient.StatementSpec spec = jdbc.sql(pendingSql(lastId != null))
                    .param("tenant", TenantContext.require()).param("model", modelId).param("dims", dimensions)
                    .param("exclude", excluded).param("sid", sid).param("shash", shash).param("page", page);
            if (lastId != null) spec = spec.param("afterAt", lastAt).param("afterId", lastId);
            List<Candidate> rows = spec.query((rs, n) -> {
                UUID id = rs.getObject("id", UUID.class);
                UUID space = rs.getObject("space_id", UUID.class);
                String title = rs.getString("title");
                String body = rs.getString("body");
                boolean root = rs.getInt("depth") == 0;
                Kind kind = Kind.valueOf(rs.getString("kind"));
                byte[] hash = SemanticText.sourceHash(title, body, root, kind);
                Optional<Pending> p = SemanticText.of(title, body, root, kind).map(t -> new Pending(id, space, t, hash));
                if (p.isEmpty()) tooShort.accept(id, hash);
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
     * Hasta {@code limit} mensajes del espacio parecidos a {@code query} (vector del modelo {@code modelId}, sus dimensiones =
     * {@code query.length}, norma {@code queryNorm} &gt; 0) entre los {@code candidates} más recientes visibles para {@code scope};
     * ver {@link #SIMILAR}.
     */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    List<Similar> similar(UUID spaceId, RespondFirstFilter.Scope scope, String modelId, float[] query, double queryNorm, int candidates,
                          double minSimilarity, int limit) {
        String sql = SIMILAR.replace("{POST_VISIBLE}", SearchVisibility.post(scope, "p", "t")).replace("{DOT}", DOT)
                .replace("{HEAD}", Integer.toString(BODY_HEAD));
        return scope.bind(jdbc.sql(sql).param("space", spaceId).param("model", modelId).param("dims", query.length)
                        .param("q", literal(query)).param("qnorm", queryNorm).param("candidates", candidates)
                        .param("min", minSimilarity).param("limit", limit))
                .query((rs, n) -> new Similar(rs.getObject("post_id", UUID.class), rs.getDouble("score"),
                        rs.getObject("topic_id", UUID.class), rs.getString("category"), rs.getString("title"),
                        rs.getObject("author_id", UUID.class), instant(rs, "created_at"), rs.getObject("root_author_id", UUID.class),
                        rs.getBoolean("root_hidden"), rs.getBoolean("root_deleted"), rs.getString("body_head")))
                .list();
    }

    /** ¿Tiene el espacio algún vector del modelo y las dimensiones dados? (si no, la búsqueda por significado aún no está lista). */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    boolean hasVectors(UUID spaceId, String modelId, int dimensions) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM forum_post_embedding
                                WHERE space_id = :space AND model_id = :model AND dimensions = :dims)""")
                .param("space", spaceId).param("model", modelId).param("dims", dimensions).query(Boolean.class).single();
    }

    /**
     * Guarda (o reemplaza) el vector del mensaje si sigue visible y en {@code spaceId}; un mensaje oculto, eliminado o borrado
     * entre la lectura y el guardado no se guarda. {@code true} si se escribió la fila.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean save(UUID postId, UUID spaceId, String modelId, int dims, float[] vector, double norm, byte[] hash) {
        if (vector.length != dims || dims <= 0) throw new IllegalArgumentException("dimensiones incoherentes");
        return jdbc.sql(SAVE).param("post", postId).param("space", spaceId).param("model", modelId).param("dims", dims)
                .param("vector", literal(vector)).param("norm", (float) norm).param("hash", hash).update() == 1;
    }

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
