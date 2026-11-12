package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.LiveAttendance;
import cloud.aulasvirtuales.lms.enrollment.Cohorts;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Las sesiones celebradas del curso ({@link EventStore#heldOfCourse}) que cuentan para cada persona, y sus entradas por
 * {@code event_meeting_join.event_id}. La audiencia de la asistencia NO es la del calendario ({@link EventAudience#includes} exige matrícula
 * vigente y curso visible): quien terminó o tiene suspendida la matrícula sigue siendo elegible para el certificado (spec frente C §4.4),
 * y quien llama ya pasa solo a los elegibles. Regla: con cohorte, sus miembros; con paralelo, sus miembros (sea cual sea el estado de la
 * matrícula); de todo el curso, todos los pedidos. Consultas fijas, no por sesión ni por persona: las sesiones, las cohortes y los
 * paralelos de todos los pedidos (cada una solo si alguna sesión la necesita) y las entradas. Las entradas anteriores a este frente
 * (sin {@code event_id}) no cuentan (§4.2).
 */
@Component
class LiveAttendanceQueries implements LiveAttendance {
    private final EventStore events; private final Cohorts cohorts; private final CourseGroups courseGroups; private final JdbcClient jdbc;

    LiveAttendanceQueries(EventStore events, Cohorts cohorts, CourseGroups courseGroups, JdbcTemplate template) {
        this.events = events; this.cohorts = cohorts; this.courseGroups = courseGroups; this.jdbc = JdbcClient.create(template);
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
        Map<UUID, Set<UUID>> cohortsOf = held.stream().anyMatch(e -> e.cohortId() != null) ? cohorts.cohortIdsByUser(userIds) : Map.of();
        Map<UUID, Set<UUID>> groupsOf = held.stream().anyMatch(e -> e.groupId() != null) ? groupIds(courseId, userIds) : Map.of();
        Map<UUID, Set<UUID>> joined = joins(held.stream().map(EventStore.Row::id).toList(), userIds);
        for (UUID u : userIds) {
            Set<UUID> myCohorts = cohortsOf.getOrDefault(u, Set.of()), myGroups = groupsOf.getOrDefault(u, Set.of());
            Set<UUID> mine = joined.getOrDefault(u, Set.of());
            int count = 0, attended = 0;
            for (EventStore.Row e : held) {
                if (e.cohortId() != null && !myCohorts.contains(e.cohortId())) continue;
                if (e.groupId() != null && !myGroups.contains(e.groupId())) continue;
                count++;
                if (mine.contains(e.id())) attended++;
            }
            out.put(u, new Attendance(count, attended));
        }
        return out;
    }

    /** Paralelos de cada persona en el curso por pertenencia ({@link CourseGroups#groupsByUser} no mira la matrícula). */
    private Map<UUID, Set<UUID>> groupIds(UUID courseId, Collection<UUID> userIds) {
        return courseGroups.groupsByUser(courseId, userIds).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, en -> en.getValue().stream().map(GroupRef::id).collect(Collectors.toSet())));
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
