package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.Closed;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.State;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.scorm.ScormFixtures;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * El módulo SCORM como fuente de notas de actividades (spec §5): los estados por persona, la nota según los métodos y {@code max_points}
 * (se calcula al pedirla), hasta cuándo sigue abierta, los cierres para el barrido de certificados y una consulta por lote.
 */
class ScormGradeSourceTest extends ScormFixtures {

    @Autowired ScormGradeQueries source;
    @MockitoSpyBean JdbcTemplate jdbcSpy;

    final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    // ------------------------------------------------------------------ columnas

    @Test
    void columnsFollowCourseOrderWithTheCloseAsDueDateAndTheLiveRule() {
        String first = playableActivity("Primero", "una-12-sin-maestria");
        String draft = readyActivity("Borrador", "una-12-sin-maestria");
        setClose(first, now.plus(1, ChronoUnit.DAYS));
        tenantSql(j -> j.update("UPDATE scorm_activity SET max_points = 12.5 WHERE item_id = ?::uuid", first));

        List<ActivityColumn> cols = run(() -> source.columns(UUID.fromString(courseId), now));
        assertThat(source.kind()).isEqualTo(ItemKind.SCORM);
        assertThat(cols).extracting(ActivityColumn::itemId).containsExactly(UUID.fromString(first), UUID.fromString(draft));
        assertThat(cols).extracting(ActivityColumn::kind).containsOnly(ItemKind.SCORM);
        ActivityColumn c = cols.getFirst();
        assertThat(c.title()).isEqualTo("Primero");
        assertThat(c.maxPoints()).isEqualByComparingTo("12.5");
        assertThat(c.dueAt()).isEqualTo(now.plus(1, ChronoUnit.DAYS));
        assertThat(c.cutoffAt()).isEqualTo(c.dueAt());
        assertThat(c.marksVisible()).isTrue();
        assertThat(cols).extracting(ActivityColumn::live).containsExactly(true, false);
        assertThat(run(() -> source.columns(List.of(UUID.fromString(courseId)), now))).containsOnlyKeys(UUID.fromString(courseId));
        assertThat(run(() -> source.columns(List.of(), now))).isEmpty();
    }

    @Test
    void openUntilIsTheFutureClose() {
        String past = playableActivity("Cerrado", "una-12-sin-maestria");
        setClose(past, now.minus(1, ChronoUnit.HOURS));
        String future = playableActivity("Abierto", "una-12-sin-maestria");
        setClose(future, now.plus(1, ChronoUnit.DAYS));
        String undated = playableActivity("Sin fecha", "una-12-sin-maestria");

        Map<UUID, Instant> open = new HashMap<>();   // toMap no admite valores nulos
        run(() -> source.columns(UUID.fromString(courseId), now)).forEach(c -> open.put(c.itemId(), c.openUntil()));
        assertThat(open).containsEntry(UUID.fromString(past), null).containsEntry(UUID.fromString(future), now.plus(1, ChronoUnit.DAYS))
                .containsEntry(UUID.fromString(undated), null);
    }

    // ------------------------------------------------------------------ celdas

    @Test
    void eachState() {
        UUID ana = studentId;
        UUID beto = newStudent("beto");
        String graded = playableActivity("Calificado", "una-12-sin-maestria");
        String pending = playableActivity("Abierto", "una-12-sin-maestria");
        setClose(pending, now.plus(1, ChronoUnit.DAYS));
        String missed = playableActivity("Cerrado", "una-12-sin-maestria");
        setClose(missed, now.minus(1, ChronoUnit.HOURS));
        play(student, graded, "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"85\"}");

        Map<UUID, Map<UUID, ActivityCell>> cells = run(() -> source.cells(UUID.fromString(courseId), List.of(ana, beto), now));
        assertThat(cells).containsOnlyKeys(ana, beto);
        assertThat(cells.get(ana)).containsOnlyKeys(UUID.fromString(graded), UUID.fromString(pending), UUID.fromString(missed));
        ActivityCell g = cells.get(ana).get(UUID.fromString(graded));
        assertThat(g.state()).isEqualTo(State.GRADED);
        assertThat(g.points()).isEqualByComparingTo("8.5");
        assertThat(g.feedback()).isNull();
        Instant last = tenantQuery(java.sql.Timestamp.class, "SELECT max(last_activity_at) FROM scorm_attempt WHERE item_id = ?::uuid", graded).toInstant();
        assertThat(g.gradedAt()).isEqualTo(last);
        assertThat(cells.get(ana).get(UUID.fromString(pending)).state()).isEqualTo(State.PENDING);
        assertThat(cells.get(ana).get(UUID.fromString(missed)).state()).isEqualTo(State.MISSED);
        assertThat(cells.get(ana).get(UUID.fromString(missed)).points()).isNull();
        assertThat(cells.get(beto).get(UUID.fromString(graded)).state()).isEqualTo(State.PENDING);
        assertThat(cells.get(beto).get(UUID.fromString(missed)).state()).isEqualTo(State.MISSED);

        // un intento sin nota (módulo empezado, sin puntaje) tras el cierre tampoco es nota
        String half = playableActivity("A medias", "una-12-sin-maestria");
        play(student, half, "{\"cmi.core.lesson_status\":\"incomplete\"}");
        setClose(half, now.minus(1, ChronoUnit.MINUTES));
        assertThat(run(() -> source.cells(UUID.fromString(courseId), List.of(ana), now)).get(ana).get(UUID.fromString(half)).state())
                .isEqualTo(State.MISSED);
        assertThat(run(() -> source.cells(UUID.fromString(courseId), List.of(), now))).isEmpty();
    }

    @Test
    void noCloseNeverMissed() {
        String undated = playableActivity("Sin fecha", "una-12-sin-maestria");
        String started = playableActivity("Empezado", "una-12-sin-maestria");
        play(student, started, "{\"cmi.core.lesson_status\":\"incomplete\"}");
        Instant farFuture = now.plus(3650, ChronoUnit.DAYS);

        Map<UUID, ActivityCell> mine = run(() -> source.cells(UUID.fromString(courseId), List.of(studentId), farFuture)).get(studentId);
        assertThat(mine.get(UUID.fromString(undated)).state()).isEqualTo(State.PENDING);
        assertThat(mine.get(UUID.fromString(started)).state()).isEqualTo(State.PENDING);
    }

    @Test
    void gradeFollowsMaxPointsAndMethods() {
        String item = playableActivity("Dos intentos", "una-12-sin-maestria");
        tenantSql(j -> j.update("UPDATE scorm_activity SET max_attempts = NULL WHERE item_id = ?::uuid", item));
        play(student, item, "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"40\"}");
        var again = launch(student, item, true);
        assertThat(again).as(TenantApi.body(again)).hasStatusOk();
        committed(student, item, TenantApi.json(again, "$.attemptId"), TenantApi.json(again, "$.startScoId"), 1,
                "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"80\"}");

        assertThat(grade(item)).isEqualByComparingTo("8");                  // HIGHEST de 0,4 y 0,8 sobre 10
        // el método y el máximo se leen al calcular: cambiarlos reescala sin tocar los intentos
        tenantSql(j -> j.update("UPDATE scorm_activity SET attempt_method = 'AVERAGE', max_points = 20 WHERE item_id = ?::uuid", item));
        assertThat(grade(item)).isEqualByComparingTo("12");                 // 0,6 × 20
        tenantSql(j -> j.update("UPDATE scorm_activity SET attempt_method = 'FIRST' WHERE item_id = ?::uuid", item));
        assertThat(grade(item)).isEqualByComparingTo("8");                  // 0,4 × 20
        tenantSql(j -> j.update("UPDATE scorm_activity SET attempt_method = 'LAST', score_method = 'COMPLETED_SCOS' WHERE item_id = ?::uuid", item));
        assertThat(grade(item)).isEqualByComparingTo("20");                 // el único módulo completado
    }

    @Test
    void aBatchIsOneQuery() {
        UUID beto = newStudent("beto");
        String a = playableActivity("Uno", "una-12-sin-maestria");
        String b = playableActivity("Dos", "una-12-sin-maestria");
        play(student, a, "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"90\"}");
        play(student, b, "{\"cmi.core.lesson_status\":\"incomplete\"}");
        UUID other = UUID.fromString(course("SCO2", "SCORM 2"));
        UUID course = UUID.fromString(courseId);

        Mockito.clearInvocations(jdbcSpy);
        Map<UUID, Map<UUID, ActivityCell>> cells = run(() -> source.cells(course, List.of(studentId, beto), now));
        assertThat(statements()).as("una sola consulta para todo el lote (actividades × personas × intentos × registros)").isEqualTo(1);
        assertThat(cells.get(studentId).get(UUID.fromString(a)).points()).isEqualByComparingTo("9");
        assertThat(cells.get(beto).get(UUID.fromString(a)).state()).isEqualTo(State.PENDING);

        Mockito.clearInvocations(jdbcSpy);
        Map<UUID, Map<UUID, ActivityCell>> mine = run(() -> source.cellsOf(studentId, List.of(course, other), now));
        assertThat(statements()).isEqualTo(1);
        assertThat(mine).containsOnlyKeys(course);
        assertThat(mine.get(course).get(UUID.fromString(a)).points()).isEqualByComparingTo("9");
        assertThat(mine.get(course).get(UUID.fromString(b)).state()).isEqualTo(State.PENDING);
        assertThat(run(() -> source.cellsOf(studentId, List.of(), now))).isEmpty();
    }

    // ------------------------------------------------------------------ cierres para el barrido de certificados

    @Test
    void closedBetweenIsEveryone() {
        String soon = playableActivity("Pronto", "una-12-sin-maestria");
        setClose(soon, now.plus(1, ChronoUnit.HOURS));
        String later = playableActivity("Después", "una-12-sin-maestria");
        setClose(later, now.plus(5, ChronoUnit.DAYS));
        String undated = playableActivity("Sin fecha", "una-12-sin-maestria");
        UUID course = UUID.fromString(courseId);

        assertThat(run(() -> source.closedBetween(now, now.plus(1, ChronoUnit.DAYS))))
                .containsExactly(new Closed(course, UUID.fromString(soon), null, true, now.plus(1, ChronoUnit.HOURS)));
        // (after, upTo]: el extremo inferior queda fuera, el superior dentro
        assertThat(run(() -> source.closedBetween(now.plus(1, ChronoUnit.HOURS), now.plus(5, ChronoUnit.DAYS))))
                .containsExactly(new Closed(course, UUID.fromString(later), null, true, now.plus(5, ChronoUnit.DAYS)));
        assertThat(undated).isNotNull();
    }

    // ------------------------------------------------------------------ ayudas

    private <T> T run(Supplier<T> work) { return TenantContext.runAs(t.tenantId(), work::get); }

    private long statements() {
        // cada sentencia pasa por query(PreparedStatementCreator, PreparedStatementSetter, ResultSetExtractor)
        return Mockito.mockingDetails(jdbcSpy).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("query") && i.getMethod().getParameterCount() == 3).count();
    }

    private java.math.BigDecimal grade(String item) {
        ActivityCell c = run(() -> source.cells(UUID.fromString(courseId), List.of(studentId), now)).get(studentId).get(UUID.fromString(item));
        assertThat(c.state()).isEqualTo(State.GRADED);
        return c.points();
    }

    private void setClose(String item, Instant at) {
        tenantSql(j -> j.update("UPDATE scorm_activity SET close_at = ? WHERE item_id = ?::uuid", Timestamp.from(at), item));
    }

    /** Lanza y guarda un primer {@code commit} como {@code token}. */
    private void play(String token, String item, String changes) {
        var r = launched(token, item);
        committed(token, item, TenantApi.json(r, "$.attemptId"), TenantApi.json(r, "$.startScoId"), 1, changes);
    }
}
