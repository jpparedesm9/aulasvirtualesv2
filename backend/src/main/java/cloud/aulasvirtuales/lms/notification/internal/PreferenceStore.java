package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Excepciones de cada usuario al modo por defecto (tabla notification_preference, RLS forzada): por tipo o por curso, exactamente
 * uno de los dos. Como {@link NotificationStore}, requiere el tenant del contexto.
 */
@Component
public class PreferenceStore {

    /** {@code type} y {@code courseId}: exactamente uno es no nulo. */
    public record Pref(UUID userId, String type, UUID courseId, NotificationMode mode) { }

    private static final String COLUMNS = "SELECT user_id, type, course_id, mode FROM notification_preference";

    private final JdbcClient jdbc;

    public PreferenceStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** Las preferencias de esos usuarios para el tipo y para el curso, en una consulta ({@code courseId} puede ser {@code null}). */
    @Transactional(readOnly = true)
    public List<Pref> find(Collection<UUID> userIds, String type, UUID courseId) {
        if (userIds.isEmpty()) return List.of();
        String scope = courseId == null ? "type = :type" : "(type = :type OR course_id = :course)";
        JdbcClient.StatementSpec spec = jdbc.sql(COLUMNS + " WHERE user_id IN (:users) AND " + scope).param("users", userIds).param("type", type);
        if (courseId != null) spec = spec.param("course", courseId);
        return spec.query((rs, i) -> map(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4))).list();
    }

    @Transactional(readOnly = true)
    public List<Pref> listForUser(UUID userId) {
        return jdbc.sql(COLUMNS + " WHERE user_id = :user").param("user", userId)
                .query((rs, i) -> map(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4))).list();
    }

    /** El ON CONFLICT repite el predicado del índice único parcial para que Postgres lo infiera; dos llamadas a la vez no chocan. */
    @Transactional
    public void setType(UUID userId, String type, NotificationMode mode) {
        jdbc.sql("""
                INSERT INTO notification_preference (id, tenant_id, user_id, type, mode)
                VALUES (:id, :tenant, :user, :type, :mode)
                ON CONFLICT (user_id, type) WHERE type IS NOT NULL DO UPDATE SET mode = excluded.mode, updated_at = now()""")
                .param("id", UUID.randomUUID()).param("tenant", TenantContext.require()).param("user", userId).param("type", type)
                .param("mode", mode.name()).update();
    }

    @Transactional
    public void setCourse(UUID userId, UUID courseId, NotificationMode mode) {
        jdbc.sql("""
                INSERT INTO notification_preference (id, tenant_id, user_id, course_id, mode)
                VALUES (:id, :tenant, :user, :course, :mode)
                ON CONFLICT (user_id, course_id) WHERE course_id IS NOT NULL DO UPDATE SET mode = excluded.mode, updated_at = now()""")
                .param("id", UUID.randomUUID()).param("tenant", TenantContext.require()).param("user", userId).param("course", courseId)
                .param("mode", mode.name()).update();
    }

    @Transactional
    public void clearType(UUID userId, String type) {
        jdbc.sql("DELETE FROM notification_preference WHERE user_id = :user AND type = :type").param("user", userId).param("type", type).update();
    }

    @Transactional
    public void clearCourse(UUID userId, UUID courseId) {
        jdbc.sql("DELETE FROM notification_preference WHERE user_id = :user AND course_id = :course").param("user", userId).param("course", courseId).update();
    }

    private static Pref map(UUID userId, String type, UUID courseId, String mode) {
        return new Pref(userId, type, courseId, NotificationMode.valueOf(mode));
    }
}
