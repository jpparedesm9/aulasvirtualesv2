package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.LiveSql;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.Attempt;
import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Los cuestionarios como fuente de notas de actividades ({@link ActivityGradeSource}, tipo {@code QUIZ}; spec §9). Cada lote es una
 * sola consulta (cuestionarios × personas × sus intentos reales); el estado y la nota se deciden en Java:
 * <ul>
 *   <li>{@code SUBMITTED}: algún intento enviado espera calificación manual;</li>
 *   <li>{@code GRADED}: hay intentos calificados y ninguno por calificar; la nota sale de {@link AttemptGrades} con el método y el
 *       {@code max_points} actuales (cambiarlos reescala);</li>
 *   <li>{@code MISSED}: sin intentos enviados y ya cerrado para la persona (su excepción o el cierre general), sin intento en curso
 *       (la tarea periódica lo enviará); sin cierre nunca es {@code MISSED};</li>
 *   <li>{@code PENDING}: el resto.</li>
 * </ul>
 * Los intentos de vista previa no cuentan nunca. La columna vence ({@code dueAt}/{@code cutoffAt}) en {@code close_at}; sus notas se ven
 * al terminar el intento o desde el cierre general ({@code marksVisible}); sigue abierta ({@code openUntil}) hasta el más tardío entre el
 * cierre general, los cierres de excepción y las horas límite de los intentos en curso de estudiantes matriculados, si alguno es futuro.
 */
@Component
class QuizGradeQueries implements ActivityGradeSource {

    /**
     * Por cuestionario, persona e intento real (o una fila sin intento): lo que decide la celda. {@code graded_at}: la última
     * calificación del intento (el envío o una calificación manual posterior).
     */
    private static final String CELL_COLUMNS = """
            SELECT i.course_id, q.item_id, q.close_at, q.grade_method, q.max_points, o.close_at AS override_close, a.number, a.state,
                   a.raw_points, a.raw_max,
                   GREATEST(a.submitted_at, (SELECT max(aq.graded_at) FROM quiz_attempt_question aq WHERE aq.attempt_id = a.id)) AS graded_at""";

    private record Row(UUID userId, UUID courseId, UUID itemId, Instant closeAt, String method, BigDecimal maxPoints, Instant overrideClose,
                       Integer number, String state, BigDecimal rawPoints, BigDecimal rawMax, Instant gradedAt) { }

    private final JdbcClient jdbc;
    private final Enrollments enrollments;

    QuizGradeQueries(JdbcTemplate template, Enrollments enrollments) {
        this.jdbc = JdbcClient.create(template);
        this.enrollments = enrollments;
    }

    @Override
    public ItemKind kind() { return ItemKind.QUIZ; }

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
        record Col(UUID courseId, UUID itemId, String title, BigDecimal maxPoints, Instant close, boolean live, boolean marksVisible,
                   boolean openForSomeone, int sectionPosition, int position) { }
        List<Col> cols = jdbc.sql("""
                SELECT i.course_id, i.id, i.title, q.max_points, q.close_at, %s AS live, s.position AS section_position, i.position,
                       COALESCE(CAST(q.review -> 'afterAttempt' ->> 'marks' AS boolean), true) AS marks_at_once,
                       EXISTS (SELECT 1 FROM quiz_override o WHERE o.item_id = q.item_id AND o.close_at > :now)
                       OR EXISTS (SELECT 1 FROM quiz_attempt a WHERE a.item_id = q.item_id AND a.state = 'IN_PROGRESS' AND NOT a.preview
                                     AND a.deadline_at > :now) AS open_for_someone
                  FROM course_item i
                  JOIN course_section s ON s.id = i.section_id
                  JOIN quiz_activity q ON q.item_id = i.id
                 WHERE i.course_id = ANY(CAST(:courses AS uuid[]))
                 ORDER BY i.course_id, s.position, i.position, i.id""".formatted(LiveSql.LIVE))
                .param("courses", courseIds.toArray(UUID[]::new)).param("now", Timestamp.from(now))
                .query((rs, n) -> {
                    Instant close = instant(rs, "close_at");
                    boolean marksVisible = rs.getBoolean("marks_at_once") || (close != null && !now.isBefore(close));
                    return new Col(rs.getObject("course_id", UUID.class), rs.getObject("id", UUID.class), rs.getString("title"),
                            rs.getBigDecimal("max_points"), close, rs.getBoolean("live"), marksVisible, rs.getBoolean("open_for_someone"),
                            rs.getInt("section_position"), rs.getInt("position"));
                })
                .list();
        Map<UUID, Instant> personal = personalCloses(cols.stream().filter(Col::openForSomeone).map(Col::itemId).toList(), now);
        for (Col c : cols) {
            out.computeIfAbsent(c.courseId(), k -> new ArrayList<>())
                    .add(new ActivityColumn(c.itemId(), ItemKind.QUIZ, c.title(), c.maxPoints(), c.close(), c.close(), c.live(),
                            c.marksVisible(), openUntil(now, c.close(), personal.get(c.itemId())), c.sectionPosition(), c.position()));
        }
        return out;
    }

    /**
     * Por cuestionario, el más tardío de los cierres de excepción y las horas límite de intentos en curso todavía futuros de los
     * estudiantes con matrícula vigente: una excepción o un intento de quien ya no está matriculado no mantiene abierto el cuestionario
     * (ni frena el cierre de un bloque). Solo se consulta para los cuestionarios que tienen alguno futuro.
     */
    private Map<UUID, Instant> personalCloses(List<UUID> itemIds, Instant now) {
        Map<UUID, Instant> out = new HashMap<>();
        if (itemIds.isEmpty()) return out;
        record Personal(UUID courseId, UUID itemId, UUID userId, Instant at) { }
        List<Personal> rows = jdbc.sql("""
                SELECT i.course_id, o.item_id, o.user_id, o.close_at AS at
                  FROM quiz_override o JOIN course_item i ON i.id = o.item_id
                 WHERE o.item_id = ANY(CAST(:items AS uuid[])) AND o.close_at > :now
                UNION ALL
                SELECT a.course_id, a.item_id, a.user_id, a.deadline_at
                  FROM quiz_attempt a
                 WHERE a.item_id = ANY(CAST(:items AS uuid[])) AND a.state = 'IN_PROGRESS' AND NOT a.preview AND a.deadline_at > :now""")
                .param("items", itemIds.toArray(UUID[]::new)).param("now", Timestamp.from(now))
                .query((rs, n) -> new Personal(rs.getObject("course_id", UUID.class), rs.getObject("item_id", UUID.class),
                        rs.getObject("user_id", UUID.class), instant(rs, "at")))
                .list();
        Map<UUID, Set<UUID>> enrolled = new HashMap<>();
        for (Personal p : rows) {
            Set<UUID> students = enrolled.computeIfAbsent(p.courseId(), c -> new HashSet<>(enrollments.enrolledStudentIds(c)));
            if (students.contains(p.userId())) out.merge(p.itemId(), p.at(), (a, b) -> a.isAfter(b) ? a : b);
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now) {
        Map<UUID, Map<UUID, ActivityCell>> out = new LinkedHashMap<>();
        for (UUID u : userIds) out.put(u, new HashMap<>());
        if (userIds.isEmpty()) return out;
        List<Row> rows = jdbc.sql(CELL_COLUMNS + ", u.user_id" + """

                  FROM quiz_activity q
                  JOIN course_item i ON i.id = q.item_id
                 CROSS JOIN unnest(CAST(:users AS uuid[])) AS u(user_id)
                  LEFT JOIN quiz_override o ON o.item_id = q.item_id AND o.user_id = u.user_id
                  LEFT JOIN quiz_attempt a ON a.item_id = q.item_id AND a.user_id = u.user_id AND NOT a.preview
                 WHERE i.course_id = :course""")
                .param("users", userIds.toArray(UUID[]::new)).param("course", courseId)
                .query(QuizGradeQueries::row).list();
        group(rows).forEach((key, group) -> out.get(key.userId()).put(key.itemId(), cell(group, now)));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now) {
        Map<UUID, Map<UUID, ActivityCell>> out = new LinkedHashMap<>();
        if (courseIds.isEmpty()) return out;
        List<Row> rows = jdbc.sql(CELL_COLUMNS + ", CAST(:user AS uuid) AS user_id" + """

                  FROM quiz_activity q
                  JOIN course_item i ON i.id = q.item_id
                  LEFT JOIN quiz_override o ON o.item_id = q.item_id AND o.user_id = :user
                  LEFT JOIN quiz_attempt a ON a.item_id = q.item_id AND a.user_id = :user AND NOT a.preview
                 WHERE i.course_id = ANY(CAST(:courses AS uuid[]))""")
                .param("user", userId).param("courses", courseIds.toArray(UUID[]::new))
                .query(QuizGradeQueries::row).list();
        group(rows).forEach((key, group) -> out.computeIfAbsent(group.getFirst().courseId(), k -> new HashMap<>())
                .put(key.itemId(), cell(group, now)));
        return out;
    }

    /** El cierre general (revisa a todos: su nota acaba de volverse visible) y uno por persona por cada excepción con cierre propio. */
    @Override
    @Transactional(readOnly = true)
    public List<Closed> closedBetween(Instant after, Instant upTo) {
        return jdbc.sql("""
                SELECT i.course_id, q.item_id, CAST(NULL AS uuid) AS user_id, q.close_at AS closes_at
                  FROM quiz_activity q JOIN course_item i ON i.id = q.item_id
                 WHERE q.close_at > :after AND q.close_at <= :upTo
                UNION ALL
                SELECT i.course_id, o.item_id, o.user_id, o.close_at
                  FROM quiz_override o JOIN course_item i ON i.id = o.item_id
                 WHERE o.close_at > :after AND o.close_at <= :upTo
                 ORDER BY course_id, item_id, user_id NULLS FIRST""")
                .param("after", Timestamp.from(after)).param("upTo", Timestamp.from(upTo))
                .query((rs, n) -> {
                    UUID user = rs.getObject("user_id", UUID.class);
                    return new Closed(rs.getObject("course_id", UUID.class), rs.getObject("item_id", UUID.class), user, user == null,
                            instant(rs, "closes_at"));
                })
                .list();
    }

    // ------------------------------------------------------------------ reglas

    /** El más tardío de los cierres y horas límite, si todavía no llegó; si no, nadie lo tiene abierto. */
    private static Instant openUntil(Instant now, Instant... candidates) {
        return Stream.of(candidates).filter(c -> c != null && c.isAfter(now)).max(Instant::compareTo).orElse(null);
    }

    private record Key(UUID userId, UUID itemId) { }

    /** Las filas de cada (persona, cuestionario), en el orden en que llegan. */
    private static Map<Key, List<Row>> group(List<Row> rows) {
        Map<Key, List<Row>> out = new LinkedHashMap<>();
        for (Row r : rows) out.computeIfAbsent(new Key(r.userId(), r.itemId()), k -> new ArrayList<>()).add(r);
        return out;
    }

    /** La celda de una persona en un cuestionario a partir de sus filas (una por intento real, o una sin intento). */
    private static ActivityCell cell(List<Row> rows, Instant now) {
        Row first = rows.getFirst();
        boolean inProgress = false;
        boolean toGrade = false;
        List<AttemptGrades.Attempt> graded = new ArrayList<>();
        Instant gradedAt = null;
        for (Row r : rows) {
            if (r.state() == null) continue;
            switch (r.state()) {
                case Attempt.IN_PROGRESS -> inProgress = true;
                case Attempt.GRADED -> {
                    graded.add(new AttemptGrades.Attempt(r.number(), r.rawPoints(), r.rawMax()));
                    if (r.gradedAt() != null && (gradedAt == null || r.gradedAt().isAfter(gradedAt))) gradedAt = r.gradedAt();
                }
                default -> toGrade = true;      // NEEDS_GRADING (o SUBMITTED, efímero): enviado y sin calificar
            }
        }
        if (toGrade) return new ActivityCell(State.SUBMITTED, null, null, null);
        if (!graded.isEmpty()) {
            BigDecimal points = AttemptGrades.grade(AttemptGrades.Method.valueOf(first.method()), graded, first.maxPoints()).orElseThrow();
            return new ActivityCell(State.GRADED, points, null, gradedAt);
        }
        Instant close = first.overrideClose() != null ? first.overrideClose() : first.closeAt();
        boolean closed = close != null && !now.isBefore(close);
        return new ActivityCell(closed && !inProgress ? State.MISSED : State.PENDING, null, null, null);
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject("user_id", UUID.class), rs.getObject("course_id", UUID.class), rs.getObject("item_id", UUID.class),
                instant(rs, "close_at"), rs.getString("grade_method"), rs.getBigDecimal("max_points"), instant(rs, "override_close"),
                rs.getObject("number", Integer.class), rs.getString("state"), rs.getBigDecimal("raw_points"), rs.getBigDecimal("raw_max"),
                instant(rs, "graded_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime v = rs.getObject(column, OffsetDateTime.class);
        return v == null ? null : v.toInstant();
    }
}
