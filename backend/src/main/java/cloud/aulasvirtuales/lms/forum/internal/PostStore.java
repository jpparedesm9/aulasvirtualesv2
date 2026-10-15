package cloud.aulasvirtuales.lms.forum.internal;

import static cloud.aulasvirtuales.lms.forum.internal.TopicStore.instant;
import static cloud.aulasvirtuales.lms.forum.internal.TopicStore.odt;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mensajes de los temas (forum_post) y sus reacciones agregadas (forum_reaction), RLS forzada. Cada método es transaccional:
 * la transacción JPA lleva app.tenant_id a la conexión ({@link TenantContext}).
 */
@Component
class PostStore {

    /**
     * Mensaje tal cual está guardado; {@code hasReplies}: alguien le respondió (decide si aún se puede editar). {@code topicSeed}:
     * su tema es el tema semilla de una actividad.
     */
    record Row(UUID id, UUID topicId, UUID parentId, int depth, UUID authorId, String body, Instant editedAt, Instant deletedAt,
               Instant hiddenAt, Instant createdAt, boolean hasReplies, Instant acceptedAt, boolean topicSeed) {
        boolean hidden() { return hiddenAt != null; }
        boolean deleted() { return deletedAt != null; }

        /** Es la consigna de una actividad (la raíz del tema semilla): no se borra (sin ella la política queda inservible). */
        boolean seedRoot() { return topicSeed && depth == 0; }

        /** Es la respuesta aceptada de su tema; lo oculto o eliminado no cuenta como aceptado (no se revela a nadie). */
        boolean accepted() { return acceptedAt != null && !hidden() && !deleted(); }
    }

    /**
     * Columnas de un mensaje leídas con el criterio de {@link RespondFirstFilter.Scope}: con restricción, {@code parent_id} sale
     * nulo si el padre no es visible. {@code has_replies} cuenta cualquier respuesta: solo decide permisos sobre el mensaje propio.
     * {@code accepted_at} sale nulo si la actividad no admite respuestas aceptadas ({@link ActivityStore#acceptAnswersOn}).
     */
    private static String columns(RespondFirstFilter.Scope scope) {
        return """
                SELECT p.id, p.topic_id, %s AS parent_id, p.depth, p.author_id, p.body, p.edited_at, p.deleted_at, p.hidden_at, p.created_at,
                       EXISTS (SELECT 1 FROM forum_post c WHERE c.parent_id = p.id) AS has_replies,
                       CASE WHEN %s THEN p.accepted_at END AS accepted_at,
                       EXISTS (SELECT 1 FROM forum_topic st WHERE st.id = p.topic_id AND st.seed) AS topic_seed
                  FROM forum_post p""".formatted(scope.parentId("p"),
                ActivityStore.acceptAnswersOn("(SELECT aa_t.space_id FROM forum_topic aa_t WHERE aa_t.id = p.topic_id)"));
    }

    private static String select(RespondFirstFilter.Scope scope) {
        return columns(scope) + " WHERE p.topic_id = :topic" + scope.andPostVisible("p");
    }

    /** Cuerpo que queda en un mensaje eliminado que conserva respuestas (la vista lo entrega como nulo). */
    static final String TOMBSTONE_BODY = "[mensaje eliminado]";

    private final JdbcClient jdbc;

    PostStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional
    void insert(UUID id, UUID topicId, UUID parentId, int depth, UUID authorId, String body) {
        jdbc.sql("""
                INSERT INTO forum_post (id, tenant_id, topic_id, parent_id, depth, author_id, body)
                VALUES (:id, :tenant, :topic, :parent, :depth, :author, :body)""")
                .param("id", id).param("tenant", TenantContext.require()).param("topic", topicId).param("parent", parentId)
                .param("depth", depth).param("author", authorId).param("body", body).update();
    }

    /** El {@code created_at} con el que quedó guardado el mensaje (lo fija la base de datos al insertar). */
    Instant createdAt(UUID postId) {
        return jdbc.sql("SELECT created_at FROM forum_post WHERE id = :id").param("id", postId)
                .query((rs, n) -> instant(rs, "created_at")).single();
    }

    /** El mensaje si pertenece al tema dado y {@code scope} lo ve. */
    @Transactional(readOnly = true)
    Optional<Row> find(UUID topicId, UUID postId, RespondFirstFilter.Scope scope) {
        return scope.bind(jdbc.sql(select(scope) + " AND p.id = :id").param("topic", topicId).param("id", postId))
                .query(PostStore::map).optional();
    }

    /**
     * El mensaje si su tema pertenece al espacio dado y {@code scope} lo ve (un id de otro curso, u oculto, no se encuentra).
     * {@code keyShare}: lo protege de un borrado físico concurrente hasta el final de la transacción (reaccionar frente a borrar).
     */
    @Transactional
    Optional<Row> findInSpace(UUID spaceId, UUID postId, boolean keyShare, RespondFirstFilter.Scope scope) {
        return scope.bind(jdbc.sql(columns(scope) + " JOIN forum_topic t ON t.id = p.topic_id WHERE t.space_id = :space AND p.id = :id"
                        + scope.andPostVisible("p") + (keyShare ? " FOR KEY SHARE OF p" : ""))
                .param("space", spaceId).param("id", postId)).query(PostStore::map).optional();
    }

    /** Nuevo cuerpo del mensaje, marcado como editado. Por id: quien llama ya lo validó con una búsqueda acotada al espacio. */
    @Transactional
    void updateBody(UUID postId, String body) {
        jdbc.sql("UPDATE forum_post SET body = :body, edited_at = now() WHERE id = :id").param("body", body).param("id", postId).update();
    }

    /** Lápida: el mensaje queda eliminado, con cuerpo de relleno (el CHECK exige uno no vacío) y sin reacciones. */
    @Transactional
    void tombstone(UUID postId) {
        jdbc.sql("UPDATE forum_post SET deleted_at = now(), body = :body, accepted_at = NULL, accepted_by = NULL WHERE id = :id").param("body", TOMBSTONE_BODY)
                .param("id", postId).update();
        jdbc.sql("DELETE FROM forum_reaction WHERE post_id = :id").param("id", postId).update();
    }

    /** Quita la respuesta aceptada del tema (si la hay); {@code true} si había una. Quien llama tiene el bloqueo de la fila del tema. */
    @Transactional
    boolean clearAccepted(UUID topicId) {
        return jdbc.sql("UPDATE forum_post SET accepted_at = NULL, accepted_by = NULL WHERE topic_id = :topic AND accepted_at IS NOT NULL")
                .param("topic", topicId).update() > 0;
    }

    /** Marca el mensaje como la respuesta aceptada de su tema (quien llama ya quitó la anterior, con el tema bloqueado). */
    @Transactional
    void markAccepted(UUID postId, UUID userId) {
        jdbc.sql("UPDATE forum_post SET accepted_at = now(), accepted_by = :by WHERE id = :id").param("by", userId).param("id", postId).update();
    }

    /** Oculta el mensaje (no eliminado) si aún no lo estaba; {@code true} solo si este cambio lo ocultó (avisa una sola vez). Por id: quien llama ya lo validó con una búsqueda acotada al espacio. */
    @Transactional
    boolean hide(UUID postId, UUID moderatorId) {
        return jdbc.sql("UPDATE forum_post SET hidden_at = now(), hidden_by = :by WHERE id = :id AND hidden_at IS NULL AND deleted_at IS NULL")
                .param("by", moderatorId).param("id", postId).update() == 1;
    }

    /** ¿Hay algún mensaje oculto en el tema? Entonces su autor no puede borrar la raíz (se llevaría la evidencia en cascada). */
    @Transactional(readOnly = true)
    boolean anyHiddenInTopic(UUID topicId) {
        return Boolean.TRUE.equals(jdbc.sql("SELECT EXISTS (SELECT 1 FROM forum_post WHERE topic_id = :topic AND hidden_at IS NOT NULL)")
                .param("topic", topicId).query(Boolean.class).single());
    }

    /** Vuelve a mostrar el mensaje; sin efecto si no estaba oculto. Por id: quien llama ya lo validó con una búsqueda acotada al espacio. */
    @Transactional
    void unhide(UUID postId) {
        jdbc.sql("UPDATE forum_post SET hidden_at = NULL, hidden_by = NULL WHERE id = :id").param("id", postId).update();
    }

    /** Borrado físico de un mensaje sin respuestas; reacciones, reportes y adjuntos caen en cascada. Por id: quien llama ya lo validó con una búsqueda acotada al espacio. */
    @Transactional
    void delete(UUID postId) {
        jdbc.sql("DELETE FROM forum_post WHERE id = :id").param("id", postId).update();
    }

    /** Página de los mensajes que {@code scope} ve, en orden {@code (created_at, id)} ascendente; {@code after} excluye hasta ese mensaje. */
    @Transactional(readOnly = true)
    List<Row> page(UUID topicId, RespondFirstFilter.Scope scope, ForumCursor.Post after, int limit) {
        String sql = select(scope) + (after == null ? "" : " AND (p.created_at, p.id) > (:createdAt, :cursorId)")
                + " ORDER BY p.created_at, p.id LIMIT :limit";
        JdbcClient.StatementSpec spec = scope.bind(jdbc.sql(sql).param("topic", topicId).param("limit", limit));
        if (after != null) spec = spec.param("createdAt", odt(after.createdAt())).param("cursorId", after.id());
        return spec.query(PostStore::map).list();
    }

    /** El mensaje raíz del tema (nivel 0) si {@code scope} lo ve. */
    @Transactional(readOnly = true)
    Optional<Row> root(UUID topicId, RespondFirstFilter.Scope scope) {
        return scope.bind(jdbc.sql(select(scope) + " AND p.depth = 0 ORDER BY p.created_at, p.id LIMIT 1").param("topic", topicId))
                .query(PostStore::map).optional();
    }

    /**
     * Página de comentarios de nivel 1 que {@code scope} ve, del más nuevo al más viejo: orden {@code (created_at, id)}
     * descendente; {@code after} excluye hasta ese comentario (los siguientes son estrictamente más viejos).
     */
    @Transactional(readOnly = true)
    List<Row> pageNewestFirst(UUID topicId, RespondFirstFilter.Scope scope, ForumCursor.Post after, int limit) {
        String sql = select(scope) + " AND p.depth = 1" + (after == null ? "" : " AND (p.created_at, p.id) < (:createdAt, :cursorId)")
                + " ORDER BY p.created_at DESC, p.id DESC LIMIT :limit";
        JdbcClient.StatementSpec spec = scope.bind(jdbc.sql(sql).param("topic", topicId).param("limit", limit));
        if (after != null) spec = spec.param("createdAt", odt(after.createdAt())).param("cursorId", after.id());
        return spec.query(PostStore::map).list();
    }

    /** Respuestas de nivel 2 de los comentarios dados que {@code scope} ve, de la más vieja a la más nueva (se leen en orden de conversación). */
    @Transactional(readOnly = true)
    List<Row> childrenOf(UUID topicId, RespondFirstFilter.Scope scope, Collection<UUID> parentIds) {
        if (parentIds.isEmpty()) return List.of();
        return scope.bind(jdbc.sql(select(scope) + " AND p.depth = 2 AND p.parent_id IN (:parents) ORDER BY p.created_at, p.id")
                        .param("topic", topicId).param("parents", parentIds))
                .query(PostStore::map).list();
    }

    /**
     * Quiénes comentaron por último en cada tema (hasta {@code max} por tema, sin repetir, el más reciente primero; a igual
     * fecha, por id de autor): autores de respuestas vivas (ni ocultas ni eliminadas, con cuenta) que {@code scope} ve. El
     * recorte lo hace la consulta (una fila por autor y tema dentro del tope), no Java. Sin entrada si nadie comentó.
     */
    @Transactional(readOnly = true)
    Map<UUID, List<UUID>> lastParticipants(Collection<UUID> topicIds, RespondFirstFilter.Scope scope, int max) {
        Map<UUID, List<UUID>> out = new HashMap<>();
        if (topicIds.isEmpty()) return out;
        scope.bind(jdbc.sql("""
                SELECT topic_id, author_id FROM (
                    SELECT topic_id, author_id, last_at,
                           row_number() OVER (PARTITION BY topic_id ORDER BY last_at DESC, author_id) AS rank
                      FROM (SELECT p.topic_id, p.author_id, max(p.created_at) AS last_at
                              FROM forum_post p
                             WHERE p.topic_id IN (:ids) AND p.depth > 0 AND p.author_id IS NOT NULL
                               AND p.hidden_at IS NULL AND p.deleted_at IS NULL""" + scope.andPostVisible("p") + """

                             GROUP BY p.topic_id, p.author_id) a) x
                 WHERE rank <= :max
                 ORDER BY topic_id, rank""").param("ids", topicIds).param("max", max))
                .query(rs -> { out.computeIfAbsent(rs.getObject("topic_id", UUID.class), k -> new ArrayList<>()).add(rs.getObject("author_id", UUID.class)); });
        return out;
    }

    /**
     * Recuento de reacciones por mensaje y tipo ({@code LIKE}, {@code HELPED}, {@code CELEBRATE}) que {@code scope} ve (con
     * restricción, solo las propias); sin entrada si no tiene.
     */
    @Transactional(readOnly = true)
    Map<UUID, Map<String, Integer>> reactionCounts(Collection<UUID> postIds, RespondFirstFilter.Scope scope) {
        Map<UUID, Map<String, Integer>> out = new HashMap<>();
        if (postIds.isEmpty()) return out;
        scope.bind(jdbc.sql("SELECT r.post_id, r.kind, count(*) AS n FROM forum_reaction r WHERE r.post_id IN (:ids)"
                        + scope.andReactionVisible("r") + " GROUP BY r.post_id, r.kind")
                .param("ids", postIds))
                .query(rs -> {
                    out.computeIfAbsent(rs.getObject("post_id", UUID.class), k -> new HashMap<>()).put(rs.getString("kind"), rs.getInt("n"));
                });
        return out;
    }

    /** La reacción del usuario en cada mensaje que la tenga. */
    @Transactional(readOnly = true)
    Map<UUID, String> myReactions(Collection<UUID> postIds, UUID userId) {
        Map<UUID, String> out = new HashMap<>();
        if (postIds.isEmpty()) return out;
        jdbc.sql("SELECT post_id, kind FROM forum_reaction WHERE post_id IN (:ids) AND user_id = :user")
                .param("ids", postIds).param("user", userId)
                .query(rs -> { out.put(rs.getObject("post_id", UUID.class), rs.getString("kind")); });
        return out;
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getObject("topic_id", UUID.class), rs.getObject("parent_id", UUID.class),
                rs.getInt("depth"), rs.getObject("author_id", UUID.class), rs.getString("body"), instant(rs, "edited_at"),
                instant(rs, "deleted_at"), instant(rs, "hidden_at"), instant(rs, "created_at"), rs.getBoolean("has_replies"), instant(rs, "accepted_at"),
                rs.getBoolean("topic_seed"));
    }
}
