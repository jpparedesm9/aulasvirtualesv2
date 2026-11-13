package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Escritura del cierre: estado de la categoría, fotos ({@code gradebook_snapshot}, en el formato de {@link GradebookReadStore}) y filas
 * {@code CLOSE}/{@code REOPEN} del historial de celdas. Quien llama ya está en la transacción que lleva app.tenant_id y tiene la raíz del
 * libro bloqueada.
 */
@Component
class ClosingStore {

    /** Una foto ya en JSON. */
    record SnapshotRow(UUID userId, String cells, String totals) { }

    /** Una fila del historial: {@code before}/{@code after} ya en JSON (o nulos). */
    record HistoryRow(UUID userId, UUID ref, String before, String after) { }

    private final JdbcTemplate jdbc;

    ClosingStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    void markClosed(UUID categoryId, UUID actorId) {
        jdbc.update("UPDATE gradebook_category SET status = 'CLOSED', closed_at = now(), closed_by = ?, version = version + 1 WHERE id = ?", actorId,
                categoryId);
    }

    void markOpen(UUID categoryId) {
        jdbc.update("UPDATE gradebook_category SET status = 'OPEN', closed_at = NULL, closed_by = NULL, version = version + 1 WHERE id = ?", categoryId);
    }

    /** Las personas con foto de la categoría. */
    List<UUID> snapshotUsers(UUID categoryId) {
        return jdbc.queryForList("SELECT DISTINCT user_id FROM gradebook_snapshot WHERE category_id = ?", UUID.class, categoryId);
    }

    void deleteSnapshots(UUID categoryId) {
        jdbc.update("DELETE FROM gradebook_snapshot WHERE category_id = ?", categoryId);
    }

    void insertSnapshots(UUID categoryId, List<SnapshotRow> rows) {
        if (rows.isEmpty()) return;
        UUID tenant = TenantContext.require();
        jdbc.batchUpdate("""
                INSERT INTO gradebook_snapshot (id, tenant_id, category_id, user_id, cells, totals)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb))""", rows, 500, (ps, r) -> {
            ps.setObject(1, UUID.randomUUID());
            ps.setObject(2, tenant);
            ps.setObject(3, categoryId);
            ps.setObject(4, r.userId());
            ps.setString(5, r.cells());
            ps.setString(6, r.totals());
        });
    }

    /** {@code source}: CLOSE o REOPEN; {@code reason}: el motivo de la reapertura (nulo al cerrar). */
    void addHistory(UUID courseId, List<HistoryRow> rows, String reason, UUID actorId, String source) {
        if (rows.isEmpty()) return;
        UUID tenant = TenantContext.require();
        jdbc.batchUpdate("""
                INSERT INTO gradebook_cell_history (id, tenant_id, course_id, user_id, ref, before, after, reason, actor_id, source, at)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), ?, ?, ?, clock_timestamp())""", rows, 500, (ps, r) -> {
            ps.setObject(1, UUID.randomUUID());
            ps.setObject(2, tenant);
            ps.setObject(3, courseId);
            ps.setObject(4, r.userId());
            ps.setObject(5, r.ref());
            ps.setString(6, r.before());
            ps.setString(7, r.after());
            ps.setString(8, reason);
            ps.setObject(9, actorId);
            ps.setString(10, source);
        });
    }
}
