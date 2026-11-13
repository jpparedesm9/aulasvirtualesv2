package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.assignment.CourseGrades;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Los cierres de tareas de una ventana, en una consulta. */
@Component
class CourseGradeQueries implements CourseGrades {

    private final JdbcClient jdbc;

    CourseGradeQueries(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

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
}
