package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Escritura de {@code gradebook_cell} y su historial ({@code gradebook_cell_history}, solo crece). Una celda es de un ítem manual o
 * cualitativo ({@code item_id}) o de una tarea ({@code activity_item_id}, solo exoneración); su {@code ref} es ese id. Quien llama ya
 * está en la transacción que lleva app.tenant_id.
 */
@Component
class CellStore {

    /** A qué cuelga la celda: exactamente uno de los dos. */
    record Key(UUID itemId, UUID activityItemId) {
        UUID ref() { return itemId != null ? itemId : activityItemId; }
    }

    /** El valor de una celda; {@link #EMPTY} es una celda que no existe (pendiente, sin exonerar). */
    record Value(BigDecimal points, String label, boolean exempt, String reason) {
        static final Value EMPTY = new Value(null, null, false, null);

        boolean isEmpty() { return points == null && label == null && !exempt; }

        boolean sameAs(Value o) {
            boolean samePoints = points == null ? o.points == null : o.points != null && points.compareTo(o.points) == 0;
            return samePoints && Objects.equals(label, o.label) && exempt == o.exempt && Objects.equals(reason, o.reason);
        }
    }

    /** La fila guardada, con su versión. */
    record Row(UUID id, Value value, long version) { }

    record HistoryRow(UUID id, Instant at, String source, String reason, UUID actorId, JsonNode before, JsonNode after) { }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    CellStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** La celda de la persona bloqueada para escribirla, o vacío si aún no existe. */
    Optional<Row> lock(Key key, UUID userId) {
        String column = key.itemId() != null ? "item_id" : "activity_item_id";
        return jdbc.query("SELECT id, points, label, exempt, exempt_reason, version FROM gradebook_cell WHERE " + column + " = ? AND user_id = ? FOR UPDATE",
                (rs, n) -> new Row(rs.getObject(1, UUID.class), new Value(rs.getBigDecimal(2), rs.getString(3), rs.getBoolean(4), rs.getString(5)),
                        rs.getLong(6)), key.ref(), userId).stream().findFirst();
    }

    /** Crea la celda con la versión 1; {@code false} si otra escritura la creó entre tanto (la de ella manda). */
    boolean insert(UUID courseId, Key key, UUID userId, Value v, UUID actorId) {
        return jdbc.update("""
                INSERT INTO gradebook_cell (id, tenant_id, item_id, activity_item_id, course_id, user_id, points, label, exempt, exempt_reason,
                                            updated_by, updated_at, version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), 1) ON CONFLICT DO NOTHING""", UUID.randomUUID(), TenantContext.require(), key.itemId(),
                key.activityItemId(), courseId, userId, v.points(), v.label(), v.exempt(), v.reason(), actorId) == 1;
    }

    void update(UUID id, Value v, UUID actorId) {
        jdbc.update("""
                UPDATE gradebook_cell SET points = ?, label = ?, exempt = ?, exempt_reason = ?, updated_by = ?, updated_at = now(), version = version + 1
                 WHERE id = ?""", v.points(), v.label(), v.exempt(), v.reason(), actorId, id);
    }

    /** Una celda que queda vacía (sin nota ni exoneración) se borra: vuelve a ser pendiente, con versión 0. */
    void delete(UUID id) {
        jdbc.update("DELETE FROM gradebook_cell WHERE id = ?", id);
    }

    /** {@code source}: GRID o EXEMPT; antes y después como {@code {points, label, exempt, reason}}. */
    void addHistory(UUID courseId, UUID userId, UUID ref, Value before, Value after, String reason, UUID actorId, String source) {
        jdbc.update("""
                INSERT INTO gradebook_cell_history (id, tenant_id, course_id, user_id, ref, before, after, reason, actor_id, source, at)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), ?, ?, ?, clock_timestamp())""", UUID.randomUUID(), TenantContext.require(),
                courseId, userId, ref, asJson(before), asJson(after), reason, actorId, source);
    }

    /** El historial de una celda, lo más reciente primero. */
    List<HistoryRow> history(UUID courseId, UUID userId, UUID ref) {
        return jdbc.query("""
                SELECT id, at, source, reason, actor_id, before::text, after::text FROM gradebook_cell_history
                 WHERE course_id = ? AND user_id = ? AND ref = ? ORDER BY at DESC, id DESC""",
                (rs, n) -> new HistoryRow(rs.getObject(1, UUID.class), rs.getObject(2, OffsetDateTime.class).toInstant(), rs.getString(3), rs.getString(4),
                        rs.getObject(5, UUID.class), tree(rs.getString(6)), tree(rs.getString(7))), courseId, userId, ref);
    }

    private String asJson(Value v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("points", v.points());
        m.put("label", v.label());
        m.put("exempt", v.exempt());
        m.put("reason", v.reason());
        return json.writeValueAsString(m);
    }

    private JsonNode tree(String raw) { return raw == null ? null : json.readTree(raw); }
}
