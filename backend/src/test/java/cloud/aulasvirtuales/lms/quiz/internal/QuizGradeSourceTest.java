package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.Closed;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.State;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * El cuestionario como fuente de notas de actividades (spec §9): los cuatro estados por persona con su excepción, la nota según el
 * método sobre {@code max_points}, cuándo ven las notas los estudiantes, hasta cuándo sigue abierto para alguien, los cierres para el
 * barrido de certificados y una consulta por lote.
 */
class QuizGradeSourceTest extends QuizFlowSupport {

    /** Solo después del cierre: la revisión sin nota al terminar el intento. */
    static final String MARKS_AFTER_CLOSE = """
            {"afterAttempt":{"marks":false,"correctness":false,"rightAnswer":false,"feedback":false},
             "afterClose":{"marks":true,"correctness":true,"rightAnswer":true,"feedback":true}}""";

    @Autowired QuizGradeQueries source;
    @MockitoSpyBean JdbcTemplate jdbcSpy;

    final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    UUID course;
    UUID ana;
    UUID beto;

    @BeforeEach
    void people() {
        course = UUID.fromString(courseId);
        ana = studentId;
        beto = UUID.fromString(api.createUser(admin, "beto"));
    }

    // ------------------------------------------------------------------ columnas

    @Test
    void columnsFollowCourseOrderWithTheCloseAsDueDateAndLiveRule() {
        UUID second = quiz(sectionAt(101, true), 0, "Segunda sección", true, null, "5.00");
        UUID first = quiz(sectionAt(100, true), 0, "Primero", true, now.plus(1, ChronoUnit.DAYS), "12.50");
        UUID draft = quiz(sectionAt(102, true), 0, "Borrador", false, null, "10.00");
        UUID hiddenSection = quiz(sectionAt(103, false), 0, "Sección oculta", true, null, "10.00");

        List<ActivityColumn> cols = run(() -> source.columns(course, now));
        assertThat(cols).extracting(ActivityColumn::itemId).containsExactly(first, second, draft, hiddenSection);
        assertThat(source.kind()).isEqualTo(ItemKind.QUIZ);
        assertThat(cols).extracting(ActivityColumn::kind).containsOnly(ItemKind.QUIZ);
        ActivityColumn c = cols.getFirst();
        assertThat(c.title()).isEqualTo("Primero");
        assertThat(c.maxPoints()).isEqualByComparingTo("12.5");
        assertThat(c.dueAt()).isEqualTo(now.plus(1, ChronoUnit.DAYS));
        assertThat(c.cutoffAt()).isEqualTo(c.dueAt());
        assertThat(cols.get(1).dueAt()).isNull();
        assertThat(cols).extracting(ActivityColumn::live).containsExactly(true, true, false, false);
        assertThat(run(() -> source.columns(List.of(course), now))).containsOnlyKeys(course);
    }

    @Test
    void marksAreVisibleAtOnceOrFromTheGeneralClose() {
        UUID atOnce = quiz("Al terminar", now.plus(1, ChronoUnit.DAYS));
        UUID afterClose = quiz("Al cierre", now.plus(1, ChronoUnit.DAYS));
        sql("UPDATE quiz_activity SET review = CAST(? AS jsonb) WHERE item_id = ?", MARKS_AFTER_CLOSE, afterClose);
        // una excepción con cierre posterior no la retrasa: la columna es de todos
        override(afterClose, ana, now.plus(3, ChronoUnit.DAYS));

        assertThat(marksVisible(now)).containsEntry(atOnce, true).containsEntry(afterClose, false);
        assertThat(marksVisible(now.plus(1, ChronoUnit.DAYS))).containsEntry(atOnce, true).containsEntry(afterClose, true);
    }

    @Test
    void openUntilIsTheLatestFutureCloseOrDeadlineOfSomeone() {
        UUID closed = quiz("Cerrado", now.minus(1, ChronoUnit.HOURS));
        UUID byException = quiz("Excepción futura", now.minus(1, ChronoUnit.HOURS));
        override(byException, ana, now.plus(2, ChronoUnit.DAYS));
        override(byException, beto, now.minus(10, ChronoUnit.MINUTES));
        UUID byAttempt = quiz("Intento en curso", null);
        attempt(byAttempt, ana, 1, "IN_PROGRESS", false, null, null, now.plus(30, ChronoUnit.MINUTES));
        UUID future = quiz("Abierto", now.plus(1, ChronoUnit.DAYS));
        attempt(future, ana, 1, "IN_PROGRESS", false, null, null, now.plus(1, ChronoUnit.HOURS));
        UUID undated = quiz("Sin fecha", null);
        attempt(undated, ana, 1, "IN_PROGRESS", true, null, null, now.plus(1, ChronoUnit.HOURS));   // vista previa: no cuenta
        attempt(undated, beto, 1, "IN_PROGRESS", false, null, null, null);                         // sin hora límite: no bloquea

        Map<UUID, Instant> open = new HashMap<>();   // toMap no admite valores nulos
        run(() -> source.columns(course, now)).forEach(c -> open.put(c.itemId(), c.openUntil()));
        assertThat(open).containsEntry(closed, null).containsEntry(byException, now.plus(2, ChronoUnit.DAYS))
                .containsEntry(byAttempt, now.plus(30, ChronoUnit.MINUTES)).containsEntry(future, now.plus(1, ChronoUnit.DAYS))
                .containsEntry(undated, null);
    }

    // ------------------------------------------------------------------ celdas

    @Test
    void cellsDeriveTheFourStatesFromOneBatchQuery() {
        UUID graded = quiz("Calificado", null);
        sql("UPDATE quiz_activity SET max_attempts = NULL WHERE item_id = ?", graded);
        attempt(graded, ana, 1, "GRADED", false, "1", "4", null);
        attempt(graded, ana, 2, "GRADED", false, "3", "4", null);
        attempt(graded, ana, 3, "IN_PROGRESS", false, null, null, now.plus(1, ChronoUnit.HOURS));
        UUID essay = quiz("Con ensayo", null);
        attempt(essay, ana, 1, "GRADED", false, "4", "4", null);
        attempt(essay, ana, 2, "NEEDS_GRADING", false, "1", "4", null);
        UUID open = quiz("Abierto", now.plus(1, ChronoUnit.DAYS));
        attempt(open, ana, 1, "IN_PROGRESS", false, null, null, now.plus(1, ChronoUnit.HOURS));
        UUID closed = quiz("Cerrado", now.minus(1, ChronoUnit.HOURS));
        attempt(closed, ana, 1, "GRADED", true, "4", "4", null);          // la vista previa no cuenta
        UUID undated = quiz("Sin fecha", null);
        attempt(graded, beto, 1, "GRADED", false, "2", "4", null);

        Mockito.clearInvocations(jdbcSpy);
        Map<UUID, Map<UUID, ActivityCell>> cells = run(() -> source.cells(course, List.of(ana, beto), now));
        assertThat(statements()).as("una sola consulta para todo el lote").isEqualTo(1);

        assertThat(cells).containsOnlyKeys(ana, beto);
        assertThat(cells.get(ana)).containsOnlyKeys(graded, essay, open, closed, undated);
        ActivityCell g = cells.get(ana).get(graded);
        assertThat(g.state()).isEqualTo(State.GRADED);
        assertThat(g.points()).isEqualByComparingTo("7.5");                 // la mejor (HIGHEST) de 10; el intento en curso no cuenta
        assertThat(g.gradedAt()).isNotNull();
        assertThat(g.feedback()).isNull();
        ActivityCell s = cells.get(ana).get(essay);
        assertThat(s.state()).isEqualTo(State.SUBMITTED);
        assertThat(s.points()).isNull();
        assertThat(s.gradedAt()).isNull();
        assertThat(cells.get(ana).get(open).state()).isEqualTo(State.PENDING);
        assertThat(cells.get(ana).get(closed).state()).isEqualTo(State.MISSED);
        assertThat(cells.get(ana).get(undated).state()).isEqualTo(State.PENDING);  // sin cierre nunca es MISSED
        assertThat(cells.get(beto).get(graded).points()).isEqualByComparingTo("5");
        assertThat(cells.get(beto).get(essay).state()).isEqualTo(State.PENDING);
        assertThat(cells.get(beto).get(closed).state()).isEqualTo(State.MISSED);

        // el método y el máximo se leen al calcular: cambiarlos reescala sin tocar los intentos
        sql("UPDATE quiz_activity SET grade_method = 'AVERAGE', max_points = 20 WHERE item_id = ?", graded);
        assertThat(run(() -> source.cells(course, List.of(ana), now)).get(ana).get(graded).points()).isEqualByComparingTo("10");
        assertThat(run(() -> source.cells(course, List.of(), now))).isEmpty();
    }

    @Test
    void anExceptionDelaysMissedForThatPerson() {
        UUID closed = quiz("Cerrado", now.minus(1, ChronoUnit.HOURS));
        override(closed, ana, now.plus(1, ChronoUnit.DAYS));
        UUID open = quiz("Abierto", now.plus(1, ChronoUnit.DAYS));
        override(open, beto, now.minus(1, ChronoUnit.HOURS));              // a Beto se le cerró antes
        UUID untouched = quiz("Sin cambio de cierre", now.minus(1, ChronoUnit.HOURS));
        sql("INSERT INTO quiz_override(id, tenant_id, item_id, user_id, max_attempts) VALUES (?, ?, ?, ?, 3)",
                UUID.randomUUID(), t.tenantId(), untouched, ana);           // hereda el cierre general

        Map<UUID, Map<UUID, ActivityCell>> cells = run(() -> source.cells(course, List.of(ana, beto), now));
        assertThat(cells.get(ana).get(closed).state()).isEqualTo(State.PENDING);
        assertThat(cells.get(beto).get(closed).state()).isEqualTo(State.MISSED);
        assertThat(cells.get(ana).get(open).state()).isEqualTo(State.PENDING);
        assertThat(cells.get(beto).get(open).state()).isEqualTo(State.MISSED);
        assertThat(cells.get(ana).get(untouched).state()).isEqualTo(State.MISSED);
        // al llegar su propio cierre, también para ella
        assertThat(run(() -> source.cells(course, List.of(ana), now.plus(2, ChronoUnit.DAYS))).get(ana).get(closed).state())
                .isEqualTo(State.MISSED);
    }

    @Test
    void cellsOfOnePersonAcrossCoursesInOneQuery() {
        UUID other = UUID.fromString(course("CUE2", "Cuestionarios 2"));
        UUID here = quiz("Aquí", null);
        attempt(here, ana, 1, "GRADED", false, "3", "3", null);
        UUID sectionThere = sectionAt(other, 100, false);
        UUID there = quiz(other, sectionThere, 0, "Allá", false, now.minus(1, ChronoUnit.HOURS), "10.00");

        Mockito.clearInvocations(jdbcSpy);
        Map<UUID, Map<UUID, ActivityCell>> mine = run(() -> source.cellsOf(ana, List.of(course, other), now));
        assertThat(statements()).isEqualTo(1);
        assertThat(mine.get(course).get(here).points()).isEqualByComparingTo("10");
        assertThat(mine.get(other).get(there).state()).isEqualTo(State.MISSED);
        assertThat(run(() -> source.cellsOf(ana, List.of(), now))).isEmpty();
    }

    // ------------------------------------------------------------------ cierres para el barrido de certificados

    @Test
    void closedBetweenGivesTheGeneralCloseForEveryoneAndOnePerException() {
        UUID quiz = quiz("Parcial", now.plus(1, ChronoUnit.HOURS));
        override(quiz, ana, now.plus(3, ChronoUnit.HOURS));
        override(quiz, beto, now.plus(10, ChronoUnit.DAYS));               // fuera del tramo
        UUID later = quiz("Final", now.plus(5, ChronoUnit.DAYS));

        List<Closed> closings = run(() -> source.closedBetween(now, now.plus(1, ChronoUnit.DAYS)));
        assertThat(closings).containsExactlyInAnyOrder(
                new Closed(course, quiz, null, true, now.plus(1, ChronoUnit.HOURS)),
                new Closed(course, quiz, ana, false, now.plus(3, ChronoUnit.HOURS)));
        // (after, upTo]: el extremo inferior queda fuera, el superior dentro
        assertThat(run(() -> source.closedBetween(now.plus(1, ChronoUnit.HOURS), now.plus(5, ChronoUnit.DAYS))))
                .extracting(Closed::itemId, Closed::userId).containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(quiz, ana), org.assertj.core.groups.Tuple.tuple(later, null));
    }

    // ------------------------------------------------------------------ ayudas

    private <T> T run(Supplier<T> work) { return TenantContext.runAs(t.tenantId(), work::get); }

    private long statements() {
        // cada sentencia pasa por query(PreparedStatementCreator, PreparedStatementSetter, ResultSetExtractor)
        return Mockito.mockingDetails(jdbcSpy).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("query") && i.getMethod().getParameterCount() == 3).count();
    }

    private Map<UUID, Boolean> marksVisible(Instant at) {
        return run(() -> source.columns(course, at)).stream().collect(Collectors.toMap(ActivityColumn::itemId, ActivityColumn::marksVisible));
    }

    /** Sección del curso con esa posición, publicada o en borrador. */
    private UUID sectionAt(int position, boolean published) { return sectionAt(course, position, published); }

    private UUID sectionAt(UUID courseId, int position, boolean published) {
        UUID id = UUID.randomUUID();
        sql("INSERT INTO course_section(id, tenant_id, course_id, title, position, status, publish_at) VALUES (?, ?, ?, 'Unidad', ?, ?, ?)",
                id, t.tenantId(), courseId, position, published ? "PUBLISHED" : "DRAFT", published ? Timestamp.from(now) : null);
        return id;
    }

    /** Cuestionario publicado (y su sección) en una sección propia, de 10 puntos, con ese cierre. */
    private UUID quiz(String title, Instant closeAt) {
        return quiz(sectionAt(nextSection(), true), 0, title, true, closeAt, "10.00");
    }

    private UUID quiz(UUID section, int position, String title, boolean published, Instant closeAt, String maxPoints) {
        return quiz(course, section, position, title, published, closeAt, maxPoints);
    }

    private UUID quiz(UUID courseId, UUID section, int position, String title, boolean published, Instant closeAt, String maxPoints) {
        UUID item = UUID.randomUUID();
        sql("""
                INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, status, publish_at)
                VALUES (?, ?, ?, ?, 'QUIZ', ?, ?, ?, ?)""", item, t.tenantId(), courseId, section, title, position,
                published ? "PUBLISHED" : "DRAFT", published ? Timestamp.from(now) : null);
        sql("INSERT INTO quiz_activity(item_id, tenant_id, close_at, max_points) VALUES (?, ?, ?, ?)", item, t.tenantId(),
                closeAt == null ? null : Timestamp.from(closeAt), new BigDecimal(maxPoints));
        return item;
    }

    private int sections = 200;

    private int nextSection() { return sections++; }

    private void override(UUID item, UUID user, Instant closeAt) {
        sql("INSERT INTO quiz_override(id, tenant_id, item_id, user_id, close_at) VALUES (?, ?, ?, ?, ?)", UUID.randomUUID(), t.tenantId(),
                item, user, Timestamp.from(closeAt));
    }

    private void attempt(UUID item, UUID user, int number, String state, boolean preview, String rawPoints, String rawMax, Instant deadline) {
        boolean done = !"IN_PROGRESS".equals(state);
        sql("""
                INSERT INTO quiz_attempt(id, tenant_id, item_id, course_id, user_id, number, state, preview, started_at, deadline_at,
                                         submitted_at, raw_points, raw_max)
                VALUES (?, ?, ?, (SELECT course_id FROM course_item WHERE id = ?), ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                UUID.randomUUID(), t.tenantId(), item, item, user, number, state, preview, Timestamp.from(now.minus(2, ChronoUnit.HOURS)),
                deadline == null ? null : Timestamp.from(deadline), done ? Timestamp.from(now.minus(1, ChronoUnit.HOURS)) : null,
                rawPoints == null ? null : new BigDecimal(rawPoints), rawMax == null ? null : new BigDecimal(rawMax));
    }

    private void sql(String statement, Object... args) { tenantSql(j -> j.update(statement, args)); }
}
