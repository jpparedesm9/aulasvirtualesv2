package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Temas del muro (forum_topic) con su mensaje raíz y la marca de lectura del usuario (forum_read), RLS forzada. Cada método
 * es transaccional: la transacción JPA lleva app.tenant_id a la conexión ({@link TenantContext}).
 */
@Component
class TopicStore {

    /**
     * Tema tal como lo lee un usuario. {@code unread} ya aplica la regla: sin fila de lectura o actividad posterior a ella, y la
     * última actividad no es suya. {@code root*} describe el mensaje raíz; {@code rootBodyHead} son sus primeros caracteres.
     */
    record Row(UUID id, String category, String title, UUID authorId, Instant pinnedAt, Instant closedAt, Instant lastActivityAt,
               UUID lastActivityBy, int replyCount, Instant createdAt, boolean unread, UUID rootId, UUID rootAuthorId,
               boolean rootHidden, boolean rootDeleted, String rootBodyHead) { }

    /** Caracteres del cuerpo raíz que se leen para el extracto (el extracto final es más corto). */
    static final int BODY_HEAD = 400;

    private static final String SELECT = """
            SELECT t.id, t.category, t.title, t.author_id, t.pinned_at, t.closed_at, t.last_activity_at, t.last_activity_by,
                   t.reply_count, t.created_at,
                   ((r.last_read_at IS NULL OR t.last_activity_at > r.last_read_at)
                     AND t.last_activity_by IS DISTINCT FROM :user) AS unread,
                   p.id AS root_id, p.author_id AS root_author_id, p.hidden_at IS NOT NULL AS root_hidden,
                   p.deleted_at IS NOT NULL AS root_deleted, left(p.body, %d) AS root_body_head
              FROM forum_topic t
              JOIN forum_post p ON p.topic_id = t.id AND p.depth = 0
              LEFT JOIN forum_read r ON r.topic_id = t.id AND r.user_id = :user
             WHERE t.space_id = :space""".formatted(BODY_HEAD);

    private final JdbcClient jdbc;

    TopicStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Tema nuevo; su autor es también quien hizo la última actividad (no lo ve como no leído). */
    @Transactional
    void insert(UUID id, UUID spaceId, String category, String title, UUID authorId) {
        insert(id, spaceId, category, title, authorId, false);
    }

    /** Como {@link #insert(UUID, UUID, String, String, UUID)}; {@code seed} marca el tema sembrado por una actividad. */
    @Transactional
    void insert(UUID id, UUID spaceId, String category, String title, UUID authorId, boolean seed) {
        jdbc.sql("""
                INSERT INTO forum_topic (id, tenant_id, space_id, category, author_id, title, last_activity_by, seed)
                VALUES (:id, :tenant, :space, :category, :author, :title, :author, :seed)""")
                .param("id", id).param("tenant", TenantContext.require()).param("space", spaceId).param("category", category)
                .param("author", authorId).param("title", title).param("seed", seed).update();
    }

    /**
     * Bloqueo asesor de la transacción por {@code (espacio, autor)}: serializa «contar mis temas + insertar uno» para que dos
     * peticiones simultáneas del mismo autor no se salten el tope. Se libera al terminar la transacción.
     */
    @Transactional
    void lockAuthor(UUID spaceId, UUID authorId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('forum-topic:' || :space || ':' || :author, 0))")
                .param("space", spaceId.toString()).param("author", authorId.toString()).query().singleRow();
    }

    /** Temas vivos del autor en el espacio, sin contar el tema semilla (la consigna no es un tema del estudiante). */
    @Transactional(readOnly = true)
    long countOwnNonSeed(UUID spaceId, UUID authorId) {
        return jdbc.sql("""
                SELECT count(*) FROM forum_topic t JOIN forum_post p ON p.topic_id = t.id AND p.depth = 0
                 WHERE t.space_id = :space AND t.author_id = :author AND NOT t.seed AND p.deleted_at IS NULL""")
                .param("space", spaceId).param("author", authorId).query(Long.class).single();
    }

    /** Cambia el título del tema. Por id: quien llama ya lo validó con una búsqueda acotada al espacio. */
    @Transactional
    void rename(UUID topicId, String title) {
        jdbc.sql("UPDATE forum_topic SET title = :title WHERE id = :id").param("title", title).param("id", topicId).update();
    }

    /**
     * Una página del muro en orden {@code pinned_at DESC NULLS LAST, last_activity_at DESC, id DESC}; {@code after} excluye hasta
     * ese tema (keyset estricto). {@code category} nula = todas.
     */
    @Transactional(readOnly = true)
    List<Row> page(UUID spaceId, UUID userId, String category, ForumCursor.Topic after, int limit) {
        StringBuilder sql = new StringBuilder(SELECT);
        if (category != null) sql.append(" AND t.category = :category");
        if (after != null && after.pinned()) {
            sql.append(" AND (t.pinned_at IS NULL OR t.pinned_at < :pinnedAt"
                    + " OR (t.pinned_at = :pinnedAt AND (t.last_activity_at, t.id) < (:lastActivityAt, :cursorId)))");
        } else if (after != null) {
            sql.append(" AND t.pinned_at IS NULL AND (t.last_activity_at, t.id) < (:lastActivityAt, :cursorId)");
        }
        sql.append(" ORDER BY t.pinned_at DESC NULLS LAST, t.last_activity_at DESC, t.id DESC LIMIT :limit");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("space", spaceId).param("user", userId).param("limit", limit);
        if (category != null) spec = spec.param("category", category);
        if (after != null) {
            spec = spec.param("lastActivityAt", odt(after.lastActivityAt())).param("cursorId", after.id());
            if (after.pinned()) spec = spec.param("pinnedAt", odt(after.pinnedAt()));
        }
        return spec.query(TopicStore::map).list();
    }

    /** El tema si pertenece al espacio dado (un id de otro curso o institución no se encuentra). */
    @Transactional(readOnly = true)
    Optional<Row> find(UUID spaceId, UUID topicId, UUID userId) {
        return jdbc.sql(SELECT + " AND t.id = :id").param("space", spaceId).param("user", userId).param("id", topicId)
                .query(TopicStore::map).optional();
    }

    /** Como {@link #find} pero bloquea la fila del tema hasta el final de la transacción (responder frente a cerrar). */
    @Transactional
    Optional<Row> findForUpdate(UUID spaceId, UUID topicId, UUID userId) {
        return jdbc.sql(SELECT + " AND t.id = :id FOR UPDATE OF t").param("space", spaceId).param("user", userId).param("id", topicId)
                .query(TopicStore::map).optional();
    }

    /** Una respuesta nueva: suma una respuesta y registra quién y cuándo hizo la última actividad (que nunca retrocede). */
    @Transactional
    void touchReply(UUID topicId, UUID userId) {
        jdbc.sql("UPDATE forum_topic SET reply_count = reply_count + 1, last_activity_at = GREATEST(last_activity_at, clock_timestamp()), last_activity_by = :user WHERE id = :id")
                .param("user", userId).param("id", topicId).update();
    }

    /**
     * UPSERT de la marca de lectura del usuario a la última actividad que realmente vio ({@code seen}), nunca hacia atrás: una
     * respuesta confirmada mientras abría el tema sigue sin leer.
     */
    @Transactional
    void markRead(UUID topicId, UUID userId, Instant seen) {
        jdbc.sql("""
                INSERT INTO forum_read (topic_id, user_id, tenant_id, last_read_at) VALUES (:topic, :user, :tenant, :seen)
                ON CONFLICT (topic_id, user_id) DO UPDATE SET last_read_at = GREATEST(forum_read.last_read_at, EXCLUDED.last_read_at)""")
                .param("topic", topicId).param("user", userId).param("tenant", TenantContext.require()).param("seen", odt(seen)).update();
    }

    /** Quita una respuesta física del recuento del tema (la última actividad se conserva: fue un hecho). */
    @Transactional
    void decrementReplyCount(UUID topicId) {
        jdbc.sql("UPDATE forum_topic SET reply_count = GREATEST(reply_count - 1, 0) WHERE id = :id").param("id", topicId).update();
    }

    /** Fija (conservando la fecha de un fijado anterior) o desfija el tema. Por id: quien llama ya lo validó con una búsqueda acotada al espacio. */
    @Transactional
    void setPinned(UUID topicId, boolean pinned) {
        jdbc.sql("UPDATE forum_topic SET pinned_at = CASE WHEN :pinned THEN coalesce(pinned_at, now()) END WHERE id = :id")
                .param("pinned", pinned).param("id", topicId).update();
    }

    /** Cierra el tema si estaba abierto; {@code true} solo si este cambio lo cerró (avisa una sola vez). Por id: quien llama ya lo validó con una búsqueda acotada al espacio. */
    @Transactional
    boolean close(UUID topicId, UUID moderatorId) {
        return jdbc.sql("UPDATE forum_topic SET closed_at = now(), closed_by = :by WHERE id = :id AND closed_at IS NULL")
                .param("by", moderatorId).param("id", topicId).update() == 1;
    }

    /** Vuelve a abrir el tema a las respuestas; sin efecto si no estaba cerrado. Por id: quien llama ya lo validó con una búsqueda acotada al espacio. */
    @Transactional
    void open(UUID topicId) {
        jdbc.sql("UPDATE forum_topic SET closed_at = NULL, closed_by = NULL WHERE id = :id").param("id", topicId).update();
    }

    /** Borra el tema; sus mensajes, reacciones, reportes, adjuntos y marcas de lectura caen en cascada. Por id: quien llama ya lo validó con una búsqueda acotada al espacio. */
    @Transactional
    void delete(UUID topicId) {
        jdbc.sql("DELETE FROM forum_topic WHERE id = :id").param("id", topicId).update();
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getString("category"), rs.getString("title"),
                rs.getObject("author_id", UUID.class), instant(rs, "pinned_at"), instant(rs, "closed_at"),
                instant(rs, "last_activity_at"), rs.getObject("last_activity_by", UUID.class), rs.getInt("reply_count"),
                instant(rs, "created_at"), rs.getBoolean("unread"), rs.getObject("root_id", UUID.class),
                rs.getObject("root_author_id", UUID.class), rs.getBoolean("root_hidden"), rs.getBoolean("root_deleted"),
                rs.getString("root_body_head"));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime at = rs.getObject(column, OffsetDateTime.class);
        return at == null ? null : at.toInstant();
    }

    static OffsetDateTime odt(Instant at) { return OffsetDateTime.ofInstant(at, ZoneOffset.UTC); }
}
