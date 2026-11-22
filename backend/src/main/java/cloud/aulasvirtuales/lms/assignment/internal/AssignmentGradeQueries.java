package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.grading.ActivityGradeSource;
import cloud.aulasvirtuales.lms.material.ItemKind;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: AssignmentGradeQueries
 *
 * Las tareas como fuente de notas de actividades ({@link ActivityGradeSource}, tipo {@code ASSIGNMENT}). Las celdas salen de una sola
 * consulta (tareas × usuarios); el estado se decide en Java. Cierre = {@code cutoff_at} y, si falta, {@code due_at}; sin ninguno de los
 * dos una tarea nunca es {@code MISSED} ni se cierra. Las notas de una tarea siempre son visibles ({@code marksVisible}) y una tarea nunca
 * está «abierta» para el cierre del calificador ({@code openUntil} nulo): conservan la regla de E1.
 */
@Component
class AssignmentGradeQueries implements ActivityGradeSource {

    /** Misma regla que {@code material.Publication.live}, aplicada a la sección y al ítem. */
    private static final String LIVE = """
            ((s.status = 'PUBLISHED' OR (s.status = 'SCHEDULED' AND s.publish_at <= :now))
             AND (i.status = 'PUBLISHED' OR (i.status = 'SCHEDULED' AND i.publish_at <= :now)))""";

    private record Row(UUID userId, UUID itemId, OffsetDateTime dueAt, OffsetDateTime cutoffAt, boolean submitted, BigDecimal points,
                       String feedback, OffsetDateTime gradedAt) { }

    private final JdbcClient jdbc;

    AssignmentGradeQueries(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Override
    public ItemKind kind() { return ItemKind.ASSIGNMENT; }

    @Override
    @Transactional(readOnly = true)
    public List<ActivityColumn> columns(UUID courseId, Instant now) {
        return columns(List.of(courseId), now).getOrDefault(courseId, List.of());
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, List<ActivityColumn>> columns(Collection<UUID> courseIds, Instant now) {
        Map<UUID, List<ActivityColumn>> out = new LinkedHashMap<>();
        if (courseIds.isEmpty()) return out;
        jdbc.sql("""
                SELECT i.course_id, i.id, i.title, a.max_points, a.due_at, a.cutoff_at, %s AS live, s.position AS section_position, i.position
                  FROM course_item i
                  JOIN course_section s ON s.id = i.section_id
                  JOIN assignment_activity a ON a.item_id = i.id
                 WHERE i.course_id = ANY(CAST(:courses AS uuid[]))
                 ORDER BY i.course_id, s.position, i.position, i.id""".formatted(LIVE))
                .param("courses", courseIds.toArray(UUID[]::new)).param("now", Timestamp.from(now))
                .query((java.sql.ResultSet rs) -> {
                    out.computeIfAbsent(rs.getObject("course_id", UUID.class), k -> new ArrayList<>())
                            .add(new ActivityColumn(rs.getObject("id", UUID.class), ItemKind.ASSIGNMENT, rs.getString("title"),
                                    rs.getBigDecimal("max_points"), instant(rs.getObject("due_at", OffsetDateTime.class)),
                                    instant(rs.getObject("cutoff_at", OffsetDateTime.class)), rs.getBoolean("live"), true, null,
                                    rs.getInt("section_position"), rs.getInt("position")));
                });
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now) {
        Map<UUID, Map<UUID, ActivityCell>> out = new LinkedHashMap<>();
        if (courseIds.isEmpty()) return out;
        jdbc.sql("""
                SELECT i.course_id, a.item_id, a.due_at, a.cutoff_at, sub.id IS NOT NULL AS submitted, sub.points, sub.feedback, sub.graded_at
                  FROM assignment_activity a
                  JOIN course_item i ON i.id = a.item_id
                  LEFT JOIN assignment_submission sub ON sub.item_id = a.item_id AND sub.user_id = :user
                 WHERE i.course_id = ANY(CAST(:courses AS uuid[]))""")
                .param("user", userId).param("courses", courseIds.toArray(UUID[]::new))
                .query((java.sql.ResultSet rs) -> {
                    Row r = new Row(userId, rs.getObject("item_id", UUID.class), rs.getObject("due_at", OffsetDateTime.class),
                            rs.getObject("cutoff_at", OffsetDateTime.class), rs.getBoolean("submitted"), rs.getBigDecimal("points"),
                            rs.getString("feedback"), rs.getObject("graded_at", OffsetDateTime.class));
                    out.computeIfAbsent(rs.getObject("course_id", UUID.class), k -> new HashMap<>()).put(r.itemId(), cell(r, now));
                });
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now) {
        Map<UUID, Map<UUID, ActivityCell>> out = new LinkedHashMap<>();
        for (UUID u : userIds) out.put(u, new HashMap<>());
        if (userIds.isEmpty()) return out;
        List<Row> rows = jdbc.sql("""
                SELECT u.user_id, a.item_id, a.due_at, a.cutoff_at, sub.id IS NOT NULL AS submitted, sub.points, sub.feedback, sub.graded_at
                  FROM assignment_activity a
                  JOIN course_item i ON i.id = a.item_id
                  CROSS JOIN unnest(CAST(:users AS uuid[])) AS u(user_id)
                  LEFT JOIN assignment_submission sub ON sub.item_id = a.item_id AND sub.user_id = u.user_id
                 WHERE i.course_id = :course""")
                .param("users", userIds.toArray(UUID[]::new)).param("course", courseId)
                .query((rs, n) -> new Row(rs.getObject("user_id", UUID.class), rs.getObject("item_id", UUID.class),
                        rs.getObject("due_at", OffsetDateTime.class), rs.getObject("cutoff_at", OffsetDateTime.class),
                        rs.getBoolean("submitted"), rs.getBigDecimal("points"), rs.getString("feedback"),
                        rs.getObject("graded_at", OffsetDateTime.class)))
                .list();
        for (Row r : rows) out.get(r.userId()).put(r.itemId(), cell(r, now));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Closed> closedBetween(Instant after, Instant upTo) {
        return jdbc.sql("""
                SELECT i.course_id, a.item_id, COALESCE(a.cutoff_at, a.due_at) AS closes_at
                  FROM assignment_activity a
                  JOIN course_item i ON i.id = a.item_id
                 WHERE COALESCE(a.cutoff_at, a.due_at) > :after AND COALESCE(a.cutoff_at, a.due_at) <= :upTo
                 ORDER BY i.course_id, a.item_id""")
                .param("after", Timestamp.from(after)).param("upTo", Timestamp.from(upTo))
                .query((rs, n) -> new Closed(rs.getObject("course_id", UUID.class), rs.getObject("item_id", UUID.class), null, false,
                        rs.getObject("closes_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    private static ActivityCell cell(Row r, Instant now) {
        if (r.points() != null) return new ActivityCell(State.GRADED, r.points(), r.feedback(), instant(r.gradedAt()));   // points y graded_at nacen juntos
        if (r.submitted()) return new ActivityCell(State.SUBMITTED, null, null, null);
        OffsetDateTime close = r.cutoffAt() != null ? r.cutoffAt() : r.dueAt();
        State state = close != null && close.toInstant().isBefore(now) ? State.MISSED : State.PENDING;
        return new ActivityCell(state, null, null, null);
    }

    private static Instant instant(OffsetDateTime t) { return t == null ? null : t.toInstant(); }
}
