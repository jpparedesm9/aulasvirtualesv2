package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Respuestas de asistencia ({@code GOING} / {@code NOT_GOING}) por usuario y ocurrencia. La RLS acota al tenant actual. */
@Component
public class AttendanceStore {
    /** Totales de un evento y la respuesta de quien consulta ({@code null} si no respondió). */
    public record Summary(int going, int notGoing, String mine) {
        public static final Summary NONE = new Summary(0, 0, null);
    }
    public record Response(UUID userId, String status, Instant respondedAt) { }
    private record Aggregate(UUID eventId, Summary summary) { }

    private final JdbcClient jdbc;
    public AttendanceStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Crea o cambia la respuesta de {@code userId} en cada evento. */
    @Transactional
    public void upsert(Collection<UUID> eventIds, UUID userId, String status, Instant at) {
        for (UUID eventId : eventIds) {
            jdbc.sql("""
                    INSERT INTO event_attendance (tenant_id, event_id, user_id, status, responded_at)
                    VALUES (:tenant, :event, :user, :status, :at)
                    ON CONFLICT (event_id, user_id) DO UPDATE SET status = EXCLUDED.status, responded_at = EXCLUDED.responded_at""")
                    .param("tenant", TenantContext.require()).param("event", eventId).param("user", userId).param("status", status)
                    .param("at", at.atOffset(ZoneOffset.UTC)).update();
        }
    }

    /** Retira la respuesta de {@code userId} en esos eventos; devuelve cuántas había. */
    @Transactional
    public int delete(Collection<UUID> eventIds, UUID userId) {
        if (eventIds.isEmpty()) return 0;
        return jdbc.sql("DELETE FROM event_attendance WHERE user_id = :user AND event_id IN (:events)")
                .param("user", userId).param("events", List.copyOf(eventIds)).update();
    }

    /**
     * Totales y respuesta de {@code me} de cada evento en UNA consulta (las listas del calendario no hacen una por evento). Un evento
     * sin respuestas no aparece: usar {@link Summary#NONE}. Sin ids no se consulta.
     */
    @Transactional(readOnly = true)
    public Map<UUID, Summary> summaries(Collection<UUID> eventIds, UUID me) {
        if (eventIds.isEmpty()) return Map.of();
        return jdbc.sql("""
                SELECT event_id,
                       count(*) FILTER (WHERE status = 'GOING')     AS going,
                       count(*) FILTER (WHERE status = 'NOT_GOING') AS not_going,
                       max(status) FILTER (WHERE user_id = :me)     AS mine
                  FROM event_attendance
                 WHERE event_id IN (:events)
                 GROUP BY event_id""")
                .param("me", me).param("events", List.copyOf(eventIds))
                .query((rs, i) -> new Aggregate(rs.getObject("event_id", UUID.class),
                        new Summary(rs.getInt("going"), rs.getInt("not_going"), rs.getString("mine"))))
                .list().stream().collect(Collectors.toMap(Aggregate::eventId, Aggregate::summary));
    }

    /** Las respuestas de un evento, de la más antigua a la más reciente. */
    @Transactional(readOnly = true)
    public List<Response> responses(UUID eventId) {
        return jdbc.sql("SELECT user_id, status, responded_at FROM event_attendance WHERE event_id = :e ORDER BY responded_at, user_id")
                .param("e", eventId).query(AttendanceStore::response).list();
    }

    private static Response response(ResultSet rs, int i) throws SQLException {
        return new Response(rs.getObject("user_id", UUID.class), rs.getString("status"), rs.getObject("responded_at", OffsetDateTime.class).toInstant());
    }
}
