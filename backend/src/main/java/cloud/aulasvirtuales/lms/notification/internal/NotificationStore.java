package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Avisos de la campana (tabla notification, RLS forzada). Cada método es transaccional: es la transacción JPA la que lleva
 * app.tenant_id a la conexión, así que debe llamarse con el tenant del contexto ({@link TenantContext}).
 */
@Component
public class NotificationStore {

    /** Aviso por insertar; {@code emailRequested} marca que el modo del destinatario pide correo inmediato. */
    public record NewRow(UUID id, UUID userId, String type, UUID courseId, UUID actorId, List<String> params, String link, boolean emailRequested) { }

    public record Row(UUID id, String type, UUID courseId, UUID actorId, List<String> params, String link, Instant createdAt, Instant readAt) { }

    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() { };

    private final JdbcTemplate template;
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public NotificationStore(JdbcTemplate template, ObjectMapper json) {
        this.template = template;
        this.jdbc = JdbcClient.create(template);
        this.json = json;
    }

    /** Inserta todos los avisos en lote y en una transacción (comparten created_at). */
    @Transactional
    public void insertAll(List<NewRow> rows) {
        if (rows.isEmpty()) return;
        UUID tenantId = TenantContext.require();
        template.batchUpdate("""
                INSERT INTO notification (id, tenant_id, user_id, type, course_id, actor_id, params, link, email_requested_at)
                VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, CASE WHEN ? THEN now() END)""", rows, rows.size(), (ps, r) -> {
            ps.setObject(1, r.id());
            ps.setObject(2, tenantId);
            ps.setObject(3, r.userId());
            ps.setString(4, r.type());
            ps.setObject(5, r.courseId());
            ps.setObject(6, r.actorId());
            ps.setString(7, json.writeValueAsString(r.params()));
            ps.setString(8, r.link());
            ps.setBoolean(9, r.emailRequested());
        });
    }

    /** Del más nuevo al más antiguo; {@code after} excluye hasta ese aviso (keyset estricto sobre {@code (created_at, id)}). */
    @Transactional(readOnly = true)
    public List<Row> list(UUID userId, int limit, Cursor after, boolean unreadOnly) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, type, course_id, actor_id, params, link, created_at, read_at
                  FROM notification WHERE user_id = :user""");
        if (unreadOnly) sql.append(" AND read_at IS NULL");
        if (after != null) sql.append(" AND (created_at, id) < (:createdAt, :cursorId)");
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("user", userId).param("limit", limit);
        if (after != null) spec = spec.param("createdAt", OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC)).param("cursorId", after.id());
        return spec.query(this::map).list();
    }

    /** Cuenta los no leídos hasta {@code cap}: la subconsulta con LIMIT corta el recorrido del índice parcial. */
    @Transactional(readOnly = true)
    public int unreadCount(UUID userId, int cap) {
        return jdbc.sql("SELECT count(*) FROM (SELECT 1 FROM notification WHERE user_id = :user AND read_at IS NULL LIMIT :cap) unread")
                .param("user", userId).param("cap", cap).query(Integer.class).single();
    }

    /** Idempotente: conserva el primer read_at. {@code true} si el aviso es del usuario, aunque ya estuviera leído. */
    @Transactional
    public boolean markRead(UUID userId, UUID id) {
        return jdbc.sql("UPDATE notification SET read_at = COALESCE(read_at, now()) WHERE id = :id AND user_id = :user")
                .param("id", id).param("user", userId).update() > 0;
    }

    @Transactional
    public int markAllRead(UUID userId) {
        return jdbc.sql("UPDATE notification SET read_at = now() WHERE user_id = :user AND read_at IS NULL").param("user", userId).update();
    }

    /** Retención: borra los avisos de la institución del contexto anteriores a {@code cutoff}. */
    @Transactional
    public int deleteOlderThan(Instant cutoff) {
        return jdbc.sql("DELETE FROM notification WHERE created_at < :cutoff")
                .param("cutoff", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC)).update();
    }

    private Row map(ResultSet rs, int row) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getString("type"), rs.getObject("course_id", UUID.class), rs.getObject("actor_id", UUID.class),
                json.readValue(rs.getString("params"), STRINGS), rs.getString("link"), instant(rs, "created_at"), instant(rs, "read_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime at = rs.getObject(column, OffsetDateTime.class);
        return at == null ? null : at.toInstant();
    }
}
