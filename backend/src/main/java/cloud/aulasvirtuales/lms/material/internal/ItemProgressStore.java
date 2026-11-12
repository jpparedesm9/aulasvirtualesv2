package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** SQL de {@code item_progress}. La RLS aísla por institución; {@code tenant_id} sale de {@link TenantContext}. */
@Repository
class ItemProgressStore {

    record Row(int watchedSeconds, int lastPosition, Integer durationSeconds, Instant completedAt, String completedBy, Instant lastBeatAt) { }

    private final JdbcClient jdbc;

    ItemProgressStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional
    void ensure(UUID userId, UUID itemId, UUID courseId) {
        jdbc.sql("""
                INSERT INTO item_progress (tenant_id, user_id, item_id, course_id) VALUES (:tenant, :user, :item, :course)
                ON CONFLICT (tenant_id, user_id, item_id) DO NOTHING""")
                .param("tenant", TenantContext.require()).param("user", userId).param("item", itemId).param("course", courseId).update();
    }

    /** Lee la fila bloqueándola hasta el fin de la transacción: dos latidos simultáneos no pisan el acumulado. */
    @Transactional
    Optional<Row> lock(UUID userId, UUID itemId) {
        return jdbc.sql("SELECT * FROM item_progress WHERE user_id = :user AND item_id = :item FOR UPDATE")
                .param("user", userId).param("item", itemId).query(ItemProgressStore::map).optional();
    }

    @Transactional(readOnly = true)
    Optional<Row> find(UUID userId, UUID itemId) {
        return jdbc.sql("SELECT * FROM item_progress WHERE user_id = :user AND item_id = :item")
                .param("user", userId).param("item", itemId).query(ItemProgressStore::map).optional();
    }

    @Transactional
    void save(UUID userId, UUID itemId, int watched, int position, Integer duration, Instant completedAt, String completedBy, Instant beatAt) {
        jdbc.sql("""
                UPDATE item_progress SET watched_seconds = :watched, last_position = :position,
                       duration_seconds = COALESCE(duration_seconds, :duration),
                       completed_at = COALESCE(completed_at, :completedAt), completed_by = COALESCE(completed_by, :completedBy),
                       last_beat_at = :beat, updated_at = now()
                 WHERE user_id = :user AND item_id = :item""")
                .param("watched", watched).param("position", position).param("duration", duration)
                .param("completedAt", completedAt == null ? null : Timestamp.from(completedAt)).param("completedBy", completedBy)
                .param("beat", beatAt == null ? null : Timestamp.from(beatAt)).param("user", userId).param("item", itemId).update();
    }

    @Transactional
    /**
     * Marca el ítem como completado si aún no lo estaba; ¿hubo transición? Un ya completado no cambia (ni su fecha ni quién lo completó).
     * Dos llamadas simultáneas: la segunda espera el bloqueo de la fila, vuelve a evaluar la condición y no cambia nada.
     */
    boolean markCompleted(UUID userId, UUID itemId, Instant at, String by) {
        return jdbc.sql("""
                UPDATE item_progress SET completed_at = :at, completed_by = :by, updated_at = now()
                 WHERE user_id = :user AND item_id = :item AND completed_at IS NULL""")
                .param("at", Timestamp.from(at)).param("by", by).param("user", userId).param("item", itemId).update() > 0;
    }

    @Transactional
    void clearCompleted(UUID userId, UUID itemId) {
        // watched_seconds vuelve a 0: si no, el siguiente latido recompletaría el ítem al instante
        jdbc.sql("UPDATE item_progress SET completed_at = NULL, completed_by = NULL, watched_seconds = 0, updated_at = now() WHERE user_id = :user AND item_id = :item")
                .param("user", userId).param("item", itemId).update();
    }

    /** Ítems completados por usuario en el curso: {@code userId → ids de ítem}. */
    @Transactional(readOnly = true)
    Map<UUID, Set<UUID>> completedByUser(UUID courseId, Collection<UUID> userIds) {
        Map<UUID, Set<UUID>> out = new HashMap<>();
        if (userIds.isEmpty()) return out;
        jdbc.sql("SELECT user_id, item_id FROM item_progress WHERE course_id = :course AND completed_at IS NOT NULL AND user_id IN (:users)")
                .param("course", courseId).param("users", userIds)
                .query(rs -> { out.computeIfAbsent(rs.getObject("user_id", UUID.class), k -> new HashSet<>()).add(rs.getObject("item_id", UUID.class)); });
        return out;
    }

    /** Filas de un usuario en el curso: {@code itemId → fila}. */
    @Transactional(readOnly = true)
    Map<UUID, Row> byItem(UUID courseId, UUID userId) {
        Map<UUID, Row> out = new HashMap<>();
        jdbc.sql("SELECT * FROM item_progress WHERE course_id = :course AND user_id = :user")
                .param("course", courseId).param("user", userId)
                .query((rs, n) -> { out.put(rs.getObject("item_id", UUID.class), map(rs, n)); return null; }).list();
        return out;
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        Timestamp done = rs.getTimestamp("completed_at");
        Timestamp beat = rs.getTimestamp("last_beat_at");
        int duration = rs.getInt("duration_seconds");
        Integer durationOrNull = rs.wasNull() ? null : duration;
        return new Row(rs.getInt("watched_seconds"), rs.getInt("last_position"), durationOrNull,
                done == null ? null : done.toInstant(), rs.getString("completed_by"), beat == null ? null : beat.toInstant());
    }
}
