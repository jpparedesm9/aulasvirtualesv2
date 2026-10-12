package cloud.aulasvirtuales.lms.forum.internal;

import static cloud.aulasvirtuales.lms.forum.internal.TopicStore.instant;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Búsqueda de texto completo del foro sobre {@code forum_post.body_search} y {@code forum_topic.title_search} (GIN, configuración
 * {@code spanish}), RLS forzada; la transacción JPA lleva app.tenant_id a la conexión ({@link TenantContext}). La consulta del
 * usuario siempre va como parámetro de {@code websearch_to_tsquery}, que tolera cualquier entrada (nunca se concatena).
 *
 * <p>Dos clases de acierto, ordenados juntos por {@code rank DESC, id DESC}:
 * <ul>
 *   <li><b>mensaje</b> ({@code id} = el del mensaje): su cuerpo coincide o, si es la raíz, el título del tema; el mensaje nunca
 *       está oculto ni eliminado (para nadie: la búsqueda no es herramienta de moderación). Una respuesta solo coincide por su
 *       cuerpo, así el título de un tema con la raíz oculta no hace aparecer sus respuestas.</li>
 *   <li><b>título oculto</b> ({@code id} = el del tema, {@code postId} nulo): el título coincide pero la raíz está oculta o
 *       eliminada; solo para quien modera o es autor de la raíz (regla R8), y sin cuerpo ni extracto.</li>
 * </ul>
 */
@Component
class SearchStore {

    /**
     * Un acierto. {@code root*} describe el mensaje raíz del tema (decide si {@code title} se entrega); {@code snippet} es el
     * fragmento de {@code ts_headline} sin marcas (nulo en un acierto de título oculto).
     */
    record Hit(UUID id, float rank, UUID topicId, UUID postId, String category, String title, UUID authorId, Instant createdAt,
               UUID rootAuthorId, boolean rootHidden, boolean rootDeleted, String snippet) { }

    /** {@code ts_headline} sin selectores (texto plano; además descarta las etiquetas HTML del cuerpo) y con ventana corta. */
    private static final String HEADLINE_OPTIONS = "StartSel=\"\", StopSel=\"\", MaxWords=30, MinWords=12, MaxFragments=1";

    private static final String SQL = """
            WITH query AS (SELECT websearch_to_tsquery('spanish', :q) AS tsq),
            hits AS (
                SELECT p.id, t.id AS topic_id, p.id AS post_id, t.category, t.title, p.author_id, p.created_at,
                       r.author_id AS root_author_id, r.hidden_at IS NOT NULL AS root_hidden, r.deleted_at IS NOT NULL AS root_deleted,
                       ts_rank(p.body_search, query.tsq)
                         + CASE WHEN p.depth = 0 AND t.title_search @@ query.tsq THEN ts_rank(t.title_search, query.tsq)
                                ELSE 0::real END AS rank
                  FROM query, forum_topic t
                  JOIN forum_post p ON p.topic_id = t.id
                  JOIN forum_post r ON r.topic_id = t.id AND r.depth = 0
                 WHERE t.space_id = :space AND p.hidden_at IS NULL AND p.deleted_at IS NULL
                   AND (p.body_search @@ query.tsq OR (p.depth = 0 AND t.title_search @@ query.tsq)){POST_VISIBLE}
                UNION ALL
                SELECT t.id, t.id, NULL::uuid, t.category, t.title, t.author_id, t.created_at,
                       r.author_id, r.hidden_at IS NOT NULL, r.deleted_at IS NOT NULL, ts_rank(t.title_search, query.tsq)
                  FROM query, forum_topic t
                  JOIN forum_post r ON r.topic_id = t.id AND r.depth = 0
                 WHERE t.space_id = :space AND (r.hidden_at IS NOT NULL OR r.deleted_at IS NOT NULL)
                   AND t.title_search @@ query.tsq AND (:moderator OR r.author_id = :user){ROOT_VISIBLE}
            ),
            page AS (
                SELECT * FROM hits h WHERE {PAGE} ORDER BY h.rank DESC, h.id DESC LIMIT :limit
            )
            SELECT page.*, CASE WHEN page.post_id IS NULL THEN NULL
                                ELSE ts_headline('spanish', b.body, query.tsq, '{HEADLINE}') END AS snippet
              FROM page CROSS JOIN query
              LEFT JOIN forum_post b ON b.id = page.post_id
             ORDER BY page.rank DESC, page.id DESC""";

    /**
     * La consulta con el criterio de lectura de {@code scope} ({@link RespondFirstFilter}) en los dos tipos de acierto: con
     * restricción solo cuentan (y solo dan extracto) los mensajes visibles; el rango de cada acierto no depende de los demás.
     */
    private static String sql(RespondFirstFilter.Scope scope, boolean next) {
        return SQL.replace("{POST_VISIBLE}", scope.andPostVisible("p")).replace("{ROOT_VISIBLE}", scope.andPostVisible("r"))
                .replace("{PAGE}", next ? "(h.rank, h.id) < (CAST(:rank AS real), :cursorId)" : "TRUE")
                .replace("{HEADLINE}", HEADLINE_OPTIONS);
    }

    private final JdbcClient jdbc;

    SearchStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Una página de aciertos del espacio; {@code after} excluye hasta esa posición (keyset estricto sobre {@code (rank, id)}).
     * {@code moderator} y el viewer de {@code scope} deciden los aciertos de título oculto; {@code scope}, lo que se ve.
     */
    @Transactional(readOnly = true)
    List<Hit> page(UUID spaceId, String q, RespondFirstFilter.Scope scope, boolean moderator, ForumCursor.Search after, int limit) {
        JdbcClient.StatementSpec spec = scope.bind(jdbc.sql(sql(scope, after != null))
                .param("q", q).param("space", spaceId).param("moderator", moderator).param("user", scope.viewerId()).param("limit", limit));
        if (after != null) spec = spec.param("rank", after.rank()).param("cursorId", after.id());
        return spec.query(SearchStore::map).list();
    }

    private static Hit map(ResultSet rs, int n) throws SQLException {
        return new Hit(rs.getObject("id", UUID.class), rs.getFloat("rank"), rs.getObject("topic_id", UUID.class),
                rs.getObject("post_id", UUID.class), rs.getString("category"), rs.getString("title"),
                rs.getObject("author_id", UUID.class), instant(rs, "created_at"), rs.getObject("root_author_id", UUID.class),
                rs.getBoolean("root_hidden"), rs.getBoolean("root_deleted"), rs.getString("snippet"));
    }
}
