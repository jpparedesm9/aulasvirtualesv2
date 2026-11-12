package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.assignment.CourseGrades;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Una sola consulta en lote (tareas × usuarios) y la regla de la nota agregada en Java con {@link BigDecimal}. */
@Component
class CourseGradeQueries implements CourseGrades {

    private record Cell(UUID userId, UUID itemId, BigDecimal maxPoints, OffsetDateTime dueAt, OffsetDateTime cutoffAt, boolean submitted,
                        BigDecimal points) { }

    private final JdbcClient jdbc;

    CourseGradeQueries(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Grade> grades(Collection<UUID> assignmentItemIds, Collection<UUID> userIds, Instant now) {
        Map<UUID, BigDecimal[]> earnedPossible = new HashMap<>();
        Map<UUID, int[]> pending = new HashMap<>();
        Map<UUID, Set<UUID>> missed = new HashMap<>();
        for (UUID u : userIds) {
            earnedPossible.put(u, new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
            pending.put(u, new int[2]);
            missed.put(u, new HashSet<>());
        }
        if (assignmentItemIds.isEmpty() || userIds.isEmpty()) return finish(earnedPossible, pending, missed);
        List<Cell> cells = jdbc.sql("""
                SELECT u.user_id, a.item_id, a.max_points, a.due_at, a.cutoff_at, s.id IS NOT NULL AS submitted, s.points
                  FROM assignment_activity a
                  CROSS JOIN unnest(CAST(:users AS uuid[])) AS u(user_id)
                  LEFT JOIN assignment_submission s ON s.item_id = a.item_id AND s.user_id = u.user_id
                 WHERE a.item_id = ANY(CAST(:items AS uuid[]))""")
                .param("users", userIds.toArray(UUID[]::new)).param("items", assignmentItemIds.toArray(UUID[]::new))
                .query((rs, n) -> new Cell(rs.getObject("user_id", UUID.class), rs.getObject("item_id", UUID.class),
                        rs.getBigDecimal("max_points"), rs.getObject("due_at", OffsetDateTime.class), rs.getObject("cutoff_at", OffsetDateTime.class),
                        rs.getBoolean("submitted"), rs.getBigDecimal("points")))
                .list();
        for (Cell c : cells) {
            BigDecimal[] ep = earnedPossible.get(c.userId());
            int[] p = pending.get(c.userId());
            if (c.points() != null) {                       // calificada (points y graded_at nacen juntos)
                ep[0] = ep[0].add(c.points());
                ep[1] = ep[1].add(c.maxPoints());
            } else if (c.submitted()) {
                p[0]++;
            } else if (closed(c, now)) {                    // sin entrega y ya no se puede entregar: cuenta cero
                ep[1] = ep[1].add(c.maxPoints());
                missed.get(c.userId()).add(c.itemId());
            } else {
                p[1]++;
            }
        }
        return finish(earnedPossible, pending, missed);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ClosedAssignment> closedBetween(Instant after, Instant upTo) {
        return jdbc.sql("""
                SELECT i.course_id, a.item_id
                  FROM assignment_activity a
                  JOIN course_item i ON i.id = a.item_id
                 WHERE COALESCE(a.cutoff_at, a.due_at) > :after AND COALESCE(a.cutoff_at, a.due_at) <= :upTo
                 ORDER BY i.course_id, a.item_id""")
                .param("after", Timestamp.from(after)).param("upTo", Timestamp.from(upTo))
                .query((rs, n) -> new ClosedAssignment(rs.getObject("course_id", UUID.class), rs.getObject("item_id", UUID.class)))
                .list();
    }

    /** El cierre es {@code cutoff_at} si existe y, si no, {@code due_at}; sin ninguna de las dos la tarea nunca se cierra. */
    private static boolean closed(Cell c, Instant now) {
        OffsetDateTime close = c.cutoffAt() != null ? c.cutoffAt() : c.dueAt();
        return close != null && close.toInstant().isBefore(now);
    }

    private static Map<UUID, Grade> finish(Map<UUID, BigDecimal[]> earnedPossible, Map<UUID, int[]> pending, Map<UUID, Set<UUID>> missed) {
        Map<UUID, Grade> out = new HashMap<>();
        earnedPossible.forEach((u, ep) -> out.put(u, new Grade(ep[0], ep[1], pending.get(u)[0], pending.get(u)[1], missed.get(u))));
        return out;
    }
}
