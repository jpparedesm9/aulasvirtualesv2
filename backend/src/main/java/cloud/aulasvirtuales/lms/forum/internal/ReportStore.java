package cloud.aulasvirtuales.lms.forum.internal;

import static cloud.aulasvirtuales.lms.forum.internal.TopicStore.instant;
import static cloud.aulasvirtuales.lms.forum.internal.TopicStore.odt;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reportes de mensajes (forum_report, RLS forzada): uno por usuario y mensaje. Todas las lecturas se acotan al espacio del
 * curso a través del mensaje y su tema, así un id de otro curso no se encuentra. Cada método es transaccional: la transacción
 * JPA lleva app.tenant_id a la conexión ({@link TenantContext}).
 */
@Component
class ReportStore {

    /** Reporte pendiente tal como lo ve la cola: el motivo, quién reporta y el mensaje con su tema. */
    record Pending(UUID id, String reason, Instant createdAt, UUID reporterId, UUID postId, UUID postAuthorId, String postBody,
                   boolean postHidden, boolean postDeleted, Instant postCreatedAt, UUID topicId, String topicTitle) { }

    /** Un reporte del espacio, resuelto o no, con el mensaje y el tema a los que apunta. */
    record Target(UUID id, UUID postId, UUID topicId, boolean resolved) { }

    private final JdbcClient jdbc;

    ReportStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Reporta el mensaje; si el usuario ya lo había reportado no hace nada (se conserva el primer motivo). */
    @Transactional
    void insert(UUID postId, UUID reporterId, String reason) {
        jdbc.sql("""
                INSERT INTO forum_report (id, tenant_id, post_id, reporter_id, reason) VALUES (:id, :tenant, :post, :reporter, :reason)
                ON CONFLICT (post_id, reporter_id) DO NOTHING""")
                .param("id", UUID.randomUUID()).param("tenant", TenantContext.require()).param("post", postId)
                .param("reporter", reporterId).param("reason", reason).update();
    }

    /** Página de reportes pendientes del espacio por {@code (created_at, id)}; {@code after} excluye hasta ese reporte. */
    @Transactional(readOnly = true)
    List<Pending> pending(UUID spaceId, ForumCursor.Report after, int limit) {
        String sql = """
                SELECT r.id, r.reason, r.created_at, r.reporter_id, p.id AS post_id, p.author_id AS post_author_id, p.body,
                       p.hidden_at IS NOT NULL AS post_hidden, p.deleted_at IS NOT NULL AS post_deleted, p.created_at AS post_created_at,
                       t.id AS topic_id, t.title
                  FROM forum_report r
                  JOIN forum_post p ON p.id = r.post_id
                  JOIN forum_topic t ON t.id = p.topic_id
                 WHERE t.space_id = :space AND r.resolved_at IS NULL"""
                + (after == null ? "" : " AND (r.created_at, r.id) > (:createdAt, :cursorId)")
                + " ORDER BY r.created_at, r.id LIMIT :limit";
        JdbcClient.StatementSpec spec = jdbc.sql(sql).param("space", spaceId).param("limit", limit);
        if (after != null) spec = spec.param("createdAt", odt(after.createdAt())).param("cursorId", after.id());
        return spec.query(ReportStore::map).list();
    }

    /** El reporte si su mensaje pertenece al espacio dado. */
    @Transactional(readOnly = true)
    Optional<Target> find(UUID spaceId, UUID reportId) {
        return jdbc.sql("""
                SELECT r.id, r.post_id, p.topic_id, r.resolved_at IS NOT NULL AS resolved
                  FROM forum_report r
                  JOIN forum_post p ON p.id = r.post_id
                  JOIN forum_topic t ON t.id = p.topic_id
                 WHERE t.space_id = :space AND r.id = :id""")
                .param("space", spaceId).param("id", reportId)
                .query((rs, n) -> new Target(rs.getObject("id", UUID.class), rs.getObject("post_id", UUID.class),
                        rs.getObject("topic_id", UUID.class), rs.getBoolean("resolved")))
                .optional();
    }

    /** Resuelve el reporte si sigue pendiente; {@code false} si otro moderador ya lo resolvió. Por id: quien llama ya lo validó con una búsqueda acotada al espacio. */
    @Transactional
    boolean resolve(UUID reportId, UUID moderatorId, String resolution) {
        return jdbc.sql("UPDATE forum_report SET resolved_at = now(), resolved_by = :by, resolution = :resolution WHERE id = :id AND resolved_at IS NULL")
                .param("by", moderatorId).param("resolution", resolution).param("id", reportId).update() == 1;
    }

    /** Resuelve todos los reportes pendientes de un mensaje (al ocultarlo, la decisión vale para todos). */
    @Transactional
    void resolvePendingOfPost(UUID postId, UUID moderatorId, String resolution) {
        jdbc.sql("UPDATE forum_report SET resolved_at = now(), resolved_by = :by, resolution = :resolution WHERE post_id = :post AND resolved_at IS NULL")
                .param("by", moderatorId).param("resolution", resolution).param("post", postId).update();
    }

    /** Borra los reportes resueltos antes de {@code before} (los pendientes nunca se borran); devuelve cuántos. */
    @Transactional
    int deleteResolvedBefore(Instant before) {
        return jdbc.sql("DELETE FROM forum_report WHERE resolved_at IS NOT NULL AND resolved_at < :before")
                .param("before", odt(before)).update();
    }

    private static Pending map(ResultSet rs, int n) throws SQLException {
        return new Pending(rs.getObject("id", UUID.class), rs.getString("reason"), instant(rs, "created_at"),
                rs.getObject("reporter_id", UUID.class), rs.getObject("post_id", UUID.class), rs.getObject("post_author_id", UUID.class),
                rs.getString("body"), rs.getBoolean("post_hidden"), rs.getBoolean("post_deleted"), instant(rs, "post_created_at"),
                rs.getObject("topic_id", UUID.class), rs.getString("title"));
    }
}
