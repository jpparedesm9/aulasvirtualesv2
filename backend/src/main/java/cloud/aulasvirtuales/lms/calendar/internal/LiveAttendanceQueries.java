package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.LiveAttendance;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Las sesiones celebradas del curso ({@link EventStore#heldOfCourse}) filtradas por la audiencia de cada persona con el mismo predicado
 * que el calendario ({@link EventAudience#includes}), y sus entradas leídas en una sola consulta por {@code event_meeting_join.event_id}.
 * Las entradas anteriores a este frente (sin {@code event_id}) no cuentan (spec frente C §4.2).
 */
@Component
class LiveAttendanceQueries implements LiveAttendance {
    private final EventStore events; private final EventAudience audience; private final JdbcClient jdbc;

    LiveAttendanceQueries(EventStore events, EventAudience audience, JdbcTemplate template) {
        this.events = events; this.audience = audience; this.jdbc = JdbcClient.create(template);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Attendance> attendance(UUID courseId, Collection<UUID> userIds) {
        Map<UUID, Attendance> out = new LinkedHashMap<>();
        List<EventStore.Row> held = userIds.isEmpty() ? List.of() : events.heldOfCourse(courseId);
        if (held.isEmpty()) {
            for (UUID u : userIds) out.put(u, new Attendance(0, 0));
            return out;
        }
        Map<UUID, Set<UUID>> joined = joins(held.stream().map(EventStore.Row::id).toList(), userIds);
        for (UUID u : userIds) {
            EventAudience.Viewer viewer = audience.viewer(u);
            Set<UUID> mine = joined.getOrDefault(u, Set.of());
            int count = 0, attended = 0;
            for (EventStore.Row e : held) {
                if (!audience.includes(e, viewer)) continue;
                count++;
                if (mine.contains(e.id())) attended++;
            }
            out.put(u, new Attendance(count, attended));
        }
        return out;
    }

    /** Por persona, los eventos a cuya reunión entró alguna vez (cualquier reunión del evento: puede haber cambiado de id). */
    private Map<UUID, Set<UUID>> joins(List<UUID> eventIds, Collection<UUID> userIds) {
        Map<UUID, Set<UUID>> out = new HashMap<>();
        jdbc.sql("SELECT DISTINCT event_id, user_id FROM event_meeting_join"
                        + " WHERE event_id = ANY(CAST(:events AS uuid[])) AND user_id = ANY(CAST(:users AS uuid[]))")
                .param("events", eventIds.toArray(UUID[]::new)).param("users", userIds.toArray(UUID[]::new))
                .query(rs -> { out.computeIfAbsent(rs.getObject("user_id", UUID.class), k -> new HashSet<>()).add(rs.getObject("event_id", UUID.class)); });
        return out;
    }
}
