package cloud.aulasvirtuales.lms.scorm.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.State;
import cloud.aulasvirtuales.lms.grading.ActivityGrades;
import cloud.aulasvirtuales.lms.scorm.ScormFixtures;
import cloud.aulasvirtuales.lms.scorm.ScormGradeChanged;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * El informe del personal de una actividad SCORM (spec §8): la tabla de personas por paralelo y estado, el detalle por intento y
 * módulo, la misma nota que el calificador, el CSV y borrar los intentos de una persona.
 */
@RecordApplicationEvents
class ScormResultsControllerTest extends ScormFixtures {

    @Autowired ApplicationEvents events;
    @Autowired ActivityGrades activityGrades;

    private static final String DONE_85 = "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"85\"}";

    // ------------------------------------------------------------------ ayudas

    private String results(String item) { return scorm(item) + "/results"; }

    /** Lanza como {@code token} y guarda un primer {@code commit}; devuelve el id del intento. */
    private String play(String token, String item, String changes, boolean terminate) {
        var r = launched(token, item);
        String attempt = TenantApi.json(r, "$.attemptId");
        var c = commit(token, item, attempt, TenantApi.json(r, "$.startScoId"), 1, changes, terminate);
        assertThat(c).as(TenantApi.body(c)).hasStatusOk();
        return attempt;
    }

    private String createGroup(String name) {
        var r = api.post(admin, "/api/tenant/courses/" + courseId + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private void addToGroup(String group, UUID... userIds) {
        String ids = String.join("\",\"", Arrays.stream(userIds).map(UUID::toString).toList());
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/groups/" + group + "/members", "{\"userIds\":[\"" + ids + "\"]}"))
                .hasStatusOk();
    }

    private static void assertCode(MvcTestResult r, int status, String code) {
        assertThat(r).as(TenantApi.body(r)).hasStatus(status);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo(code);
    }

    private boolean completed(String itemId) {
        List<Boolean> done = TenantApi.json(api.get(student, "/api/tenant/courses/" + courseId + "/progress"),
                "$.items[?(@.itemId=='" + itemId + "')].completed");
        return !done.isEmpty() && done.getFirst();
    }

    private long gradeEvents(String item) {
        return events.stream(ScormGradeChanged.class).filter(e -> e.itemId().toString().equals(item)).count();
    }

    // ------------------------------------------------------------------ pruebas

    @Test
    void restrictedTeacherSeesOnlyTheirGroups() {
        String groupA = createGroup("A");
        String groupB = createGroup("B");
        UUID betoId = newStudent("beto");
        UUID profeAId = UUID.fromString(api.createUser(admin, "profea"));
        enrol(courseId, profeAId, "assistant");
        addToGroup(groupA, studentId, profeAId);
        addToGroup(groupB, betoId);
        assertThat(api.put(admin, "/api/tenant/courses/" + courseId + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        String profeA = api.login("profea", "ClaveUser123");
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        play(student, item, DONE_85, false);
        play(api.login("beto", "ClaveUser123"), item, "{\"cmi.core.lesson_status\":\"incomplete\"}", false);

        var mine = api.get(profeA, results(item) + "/people");
        assertThat(mine).as(TenantApi.body(mine)).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(mine, "$.items[*].userId")).containsExactly(studentId.toString());
        assertThat(TenantApi.<List<String>>json(mine, "$.items[0].groups")).containsExactly("A");
        assertThat(TenantApi.<List<String>>json(api.get(profeA, results(item) + "/people?group=" + groupB), "$.items[*].userId")).isEmpty();
        assertThat(TenantApi.<List<String>>json(api.get(teacher, results(item) + "/people"), "$.items[*].userId"))
                .containsExactlyInAnyOrder(studentId.toString(), betoId.toString());
        assertThat(TenantApi.<List<String>>json(api.get(teacher, results(item) + "/people?group=" + groupB), "$.items[*].userId"))
                .containsExactly(betoId.toString());
        assertThat(TenantApi.<List<String>>json(api.get(teacher, results(item) + "/people?group=none"), "$.items[*].userId")).isEmpty();

        // la persona de otro paralelo «no existe»: ni su detalle ni el CSV
        assertThat(api.get(profeA, results(item) + "/people/" + studentId)).hasStatusOk();
        assertCode(api.get(profeA, results(item) + "/people/" + betoId), 404, "NOT_FOUND");
        String csv = TenantApi.body(api.get(profeA, results(item) + "/export.csv"));
        assertThat(csv).contains("Usuario alumna").doesNotContain("Usuario beto");
        // una persona sin matrícula, y una actividad que no es del curso, tampoco existen
        UUID stranger = UUID.fromString(api.createUser(admin, "extrana"));
        assertCode(api.get(teacher, results(item) + "/people/" + stranger), 404, "NOT_FOUND");
        assertCode(api.get(teacher, results(UUID.randomUUID().toString()) + "/people"), 404, "NOT_FOUND");
    }

    @Test
    void statesNotStartedInProgressFinished() {
        UUID beto = newStudent("beto");
        UUID cami = newStudent("cami");
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        play(student, item, DONE_85 .replace("}", ",\"cmi.core.session_time\":\"0000:02:00.00\"}"), true);
        play(api.login("beto", "ClaveUser123"), item, "{\"cmi.core.lesson_status\":\"incomplete\",\"cmi.core.session_time\":\"0000:01:30.00\"}", false);

        var all = api.get(teacher, results(item) + "/people");
        assertThat(all).as(TenantApi.body(all)).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(all, "$.items[*].name")).containsExactly("Usuario alumna", "Usuario beto", "Usuario cami");
        assertThat(TenantApi.<List<String>>json(all, "$.items[*].state")).containsExactly("FINISHED", "IN_PROGRESS", "NOT_STARTED");
        assertThat(TenantApi.<List<Integer>>json(all, "$.items[*].attempts")).containsExactly(1, 1, 0);
        assertThat(TenantApi.<Number>json(all, "$.items[0].grade").doubleValue()).isEqualTo(8.5);
        assertThat(TenantApi.<String>json(all, "$.items[0].email")).endsWith("@" + t.host().split("\\.")[0] + ".test");
        assertThat(TenantApi.<List<Integer>>json(all, "$.items[*].totalSeconds")).as("el tiempo pendiente también cuenta")
                .containsExactly(120, 90, 0);
        assertThat(TenantApi.<Object>json(all, "$.items[1].grade")).isNull();
        assertThat(TenantApi.<String>json(all, "$.items[0].lastActivityAt")).isNotNull();
        assertThat(TenantApi.<Object>json(all, "$.items[2].lastActivityAt")).isNull();
        assertThat(TenantApi.<Object>json(all, "$.nextCursor")).isNull();

        assertThat(TenantApi.<List<String>>json(api.get(teacher, results(item) + "/people?state=FINISHED"), "$.items[*].userId"))
                .containsExactly(studentId.toString());
        assertThat(TenantApi.<List<String>>json(api.get(teacher, results(item) + "/people?state=IN_PROGRESS"), "$.items[*].userId"))
                .containsExactly(beto.toString());
        assertThat(TenantApi.<List<String>>json(api.get(teacher, results(item) + "/people?state=NOT_STARTED"), "$.items[*].userId"))
                .containsExactly(cami.toString());
        assertInvalid(api.get(teacher, results(item) + "/people?state=GRADED"), "state", "invalid");
        assertInvalid(api.get(teacher, results(item) + "/people?cursor=basura"), "cursor", "invalid");

        // paginado por cursor: de a una persona, sin repetir ni saltar
        var first = api.get(teacher, results(item) + "/people?limit=1");
        assertThat(TenantApi.<List<String>>json(first, "$.items[*].userId")).containsExactly(studentId.toString());
        String cursor = TenantApi.json(first, "$.nextCursor");
        var second = api.get(teacher, results(item) + "/people?limit=1&cursor=" + cursor);
        assertThat(TenantApi.<List<String>>json(second, "$.items[*].userId")).containsExactly(beto.toString());
        var third = api.get(teacher, results(item) + "/people?limit=1&cursor=" + TenantApi.json(second, "$.nextCursor"));
        assertThat(TenantApi.<List<String>>json(third, "$.items[*].userId")).containsExactly(cami.toString());
        assertThat(TenantApi.<Object>json(third, "$.nextCursor")).isNull();
    }

    @Test
    void reportGradeEqualsGradebookCell() {
        String item = playableActivity("Actividad", "varios-12-anidado");
        configure(item, "{\"maxAttempts\":2,\"maxPoints\":20,\"scoreMethod\":\"HIGHEST\",\"attemptMethod\":\"AVERAGE\"}");
        var r = launched(student, item);
        String a1 = TenantApi.json(r, "$.attemptId");
        committed(student, item, a1, currentSco(item, "I1"), 1, "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"60\"}");
        committed(student, item, a1, currentSco(item, "I2"), 1, "{\"cmi.core.lesson_status\":\"passed\",\"cmi.core.score.raw\":\"90\"}");
        var again = launch(student, item, true);
        assertThat(again).as(TenantApi.body(again)).hasStatusOk();
        String a2 = TenantApi.json(again, "$.attemptId");
        committed(student, item, a2, currentSco(item, "I1"), 1, "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"30\"}");

        ActivityCell cell = TenantContext.runAs(t.tenantId(),
                () -> activityGrades.cells(UUID.fromString(courseId), List.of(studentId), Instant.now()).get(studentId).get(UUID.fromString(item)));
        assertThat(cell.state()).isEqualTo(State.GRADED);
        assertThat(cell.points()).isNotNull();
        var people = api.get(teacher, results(item) + "/people");
        assertThat(TenantApi.<Number>json(people, "$.items[0].grade").doubleValue()).isEqualTo(cell.points().doubleValue());
        assertThat(cell.points().doubleValue()).as("(0,9×20 + 0,3×20) / 2 entre intentos, HIGHEST dentro del intento").isEqualTo(12.0);
        // la tabla y el detalle coinciden con /me
        var mine = me(student, item);
        assertThat(TenantApi.<Number>json(mine, "$.grade").doubleValue()).isEqualTo(12.0);
        var detail = api.get(teacher, results(item) + "/people/" + studentId);
        assertThat(TenantApi.<Number>json(detail, "$.attempts[0].grade").doubleValue()).isEqualTo(18.0);
        assertThat(TenantApi.<Number>json(detail, "$.attempts[1].grade").doubleValue()).isEqualTo(6.0);
    }

    @Test
    void personDetailPerAttemptAndSco() {
        String item = playableActivity("Anidado", "varios-12-anidado");
        configure(item, "{\"maxAttempts\":2}");
        var r = launched(student, item);
        String a1 = TenantApi.json(r, "$.attemptId");
        committed(student, item, a1, currentSco(item, "I1"), 1,
                "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"80\",\"cmi.core.session_time\":\"0000:00:30.00\"}");
        assertThat(commit(student, item, a1, currentSco(item, "I1"), 2, "{}", true)).hasStatusOk();
        var finishing = commit(student, item, a1, currentSco(item, "I2"), 1, "{\"cmi.core.lesson_status\":\"passed\"}", false);
        assertThat(finishing).as(TenantApi.body(finishing)).hasStatusOk();
        var second = launch(student, item, true);
        assertThat(second).as(TenantApi.body(second)).hasStatusOk();
        String a2 = TenantApi.json(second, "$.attemptId");
        committed(student, item, a2, currentSco(item, "I1"), 1, "{\"cmi.core.lesson_status\":\"incomplete\",\"cmi.core.session_time\":\"0000:00:45.00\"}");

        var detail = api.get(teacher, results(item) + "/people/" + studentId);
        assertThat(detail).as(TenantApi.body(detail)).hasStatusOk();
        assertThat(TenantApi.<List<Integer>>json(detail, "$.attempts[*].number")).containsExactly(1, 2);
        assertThat(TenantApi.<List<String>>json(detail, "$.attempts[*].packageVersion")).containsExactly("1.2", "1.2");
        assertThat(TenantApi.<List<Boolean>>json(detail, "$.attempts[*].finished")).containsExactly(true, false);
        assertThat(TenantApi.<String>json(detail, "$.attempts[0].startedAt")).isNotNull();
        assertThat(TenantApi.<String>json(detail, "$.attempts[0].lastActivityAt")).isNotNull();
        assertThat(TenantApi.<Number>json(detail, "$.attempts[0].grade").doubleValue()).isEqualTo(8.0);
        assertThat(TenantApi.<Object>json(detail, "$.attempts[1].grade")).as("sin puntaje y sin terminar, sin nota").isNull();
        assertThat(TenantApi.<List<String>>json(detail, "$.attempts[0].scos[*].title")).containsExactly("Tema A", "Tema B");
        assertThat(TenantApi.<List<String>>json(detail, "$.attempts[0].scos[*].status")).containsExactly("COMPLETED", "PASSED");
        assertThat(TenantApi.<Number>json(detail, "$.attempts[0].scos[0].score").doubleValue()).isEqualTo(0.8);
        assertThat(TenantApi.<Object>json(detail, "$.attempts[0].scos[1].score")).isNull();
        assertThat(TenantApi.<List<Integer>>json(detail, "$.attempts[0].scos[*].totalSeconds")).containsExactly(30, 0);
        assertThat(TenantApi.<List<String>>json(detail, "$.attempts[1].scos[*].status")).containsExactly("IN_PROGRESS", "NOT_STARTED");
        assertThat(TenantApi.<List<Integer>>json(detail, "$.attempts[1].scos[*].totalSeconds")).as("la sesión pendiente cuenta")
                .containsExactly(45, 0);
        var people = api.get(teacher, results(item) + "/people");
        assertThat(TenantApi.<Integer>json(people, "$.items[0].totalSeconds")).isEqualTo(75);
        assertThat(TenantApi.<Integer>json(people, "$.items[0].attempts")).isEqualTo(2);
        // una persona matriculada sin intentos: lista vacía
        UUID nobody = newStudent("nadie");
        assertThat(TenantApi.<List<Object>>json(api.get(teacher, results(item) + "/people/" + nobody), "$.attempts")).isEmpty();
    }

    @Test
    void csvHasBomSemicolonDecimalCommaAndFormulaGuard() {
        String group = createGroup("A");
        addToGroup(group, studentId);
        newStudent("beto");
        tenantSql(j -> j.update("UPDATE app_user SET display_name = '=HYPERLINK(\"x\")' WHERE id = ?::uuid", studentId.toString()));
        String item = playableActivity("Introducción a Ñandú", "una-12-sin-maestria");
        play(student, item, DONE_85.replace("}", ",\"cmi.core.session_time\":\"0000:01:30.00\"}"), true);

        var r = api.get(teacher, results(item) + "/export.csv");
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getContentType()).startsWith("text/csv").containsIgnoringCase("UTF-8");
        assertThat(r.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION)).matches("attachment; filename=\"scorm-introduccion-a-nandu-\\d{8}\\.csv\"");
        assertThat(r.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        byte[] bytes = r.getResponse().getContentAsByteArray();
        assertThat(Arrays.copyOf(bytes, 3)).containsExactly((byte) 0xEF, (byte) 0xBB, (byte) 0xBF);
        String[] lines = new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8).split("\r\n");
        assertThat(lines[0]).isEqualTo("Nombre;Correo;Paralelo;Estado;Intentos;Nota;Tiempo total (min);Última actividad");
        String host = t.host().split("\\.")[0];
        // «=HYPERLINK("x")» queda como texto ('), con las comillas dobles duplicadas por el entrecomillado
        assertThat(lines[1]).startsWith("\"'=HYPERLINK(\"\"x\"\")\";alumna@" + host + ".test;A;Terminado;1;\"8,50\";\"1,50\";");
        assertThat(lines[1]).matches(".*;\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}");
        assertThat(lines[2]).isEqualTo("Usuario beto;beto@" + host + ".test;;Sin empezar;0;;\"0,00\";");
        assertThat(lines).hasSize(3);
        assertThat(TenantApi.body(api.get(teacher, results(item) + "/export.csv?group=none"))).contains("Usuario beto").doesNotContain("HYPERLINK");
        assertThat(api.get(teacher, results(item) + "/export.csv?group=xx")).hasStatus(422);
    }

    @Test
    void deleteAttemptsNeedsCourseUpdate() {
        UUID profeId = UUID.fromString(api.createUser(admin, "solocalifica"));
        enrol(courseId, profeId, "assistant");
        String grader = api.login("soloca" + "lifica", "ClaveUser123");
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        play(student, item, DONE_85, false);

        assertThat(api.get(grader, results(item) + "/people")).as("califica: ve el informe").hasStatusOk();
        assertCode(api.delete(grader, results(item) + "/people/" + studentId + "/attempts"), 403, "FORBIDDEN");
        assertThat(rows("SELECT count(*) FROM scorm_attempt WHERE item_id = ?::uuid", item)).isEqualTo(1);

        var ok = api.delete(teacher, results(item) + "/people/" + studentId + "/attempts");
        assertThat(ok).as(TenantApi.body(ok)).hasStatusOk();
        assertThat(TenantApi.<Integer>json(ok, "$.deleted")).isEqualTo(1);
        assertThat(rows("SELECT count(*) FROM scorm_attempt WHERE item_id = ?::uuid", item)).isZero();
        assertThat(rows("SELECT count(*) FROM scorm_track")).as("los registros caen con los intentos").isZero();
        assertThat(TenantApi.<Integer>json(api.delete(teacher, results(item) + "/people/" + studentId + "/attempts"), "$.deleted")).isZero();

        // quien no se ve (sin matrícula) o una actividad ajena: 404
        UUID stranger = UUID.fromString(api.createUser(admin, "extrana"));
        assertCode(api.delete(teacher, results(item) + "/people/" + stranger + "/attempts"), 404, "NOT_FOUND");
        assertCode(api.delete(teacher, results(UUID.randomUUID().toString()) + "/people/" + studentId + "/attempts"), 404, "NOT_FOUND");
    }

    @Test
    void deleteAttemptsPublishesGradeChangedAndKeepsItemCompletion() {
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        play(student, item, DONE_85, false);
        assertThat(completed(item)).isTrue();
        long before = gradeEvents(item);

        assertThat(api.delete(teacher, results(item) + "/people/" + studentId + "/attempts")).hasStatusOk();
        assertThat(gradeEvents(item)).as("la nota pasó de 8,50 a sin nota").isEqualTo(before + 1);
        assertThat(completed(item)).as("borrar intentos no deshace el completado").isTrue();
        var people = api.get(teacher, results(item) + "/people");
        assertThat(TenantApi.<String>json(people, "$.items[0].state")).isEqualTo("NOT_STARTED");
        assertThat(TenantApi.<Object>json(people, "$.items[0].grade")).isNull();

        // sin intentos que borrar, la nota no cambia y no se avisa
        assertThat(api.delete(teacher, results(item) + "/people/" + studentId + "/attempts")).hasStatusOk();
        assertThat(gradeEvents(item)).isEqualTo(before + 1);
    }

    @Test
    void deletingFreesANewAttempt() {
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        String old = play(student, item, DONE_85, false);
        assertCode(launch(student, item, true), 409, "SCORM_NO_ATTEMPTS_LEFT");

        assertThat(api.delete(teacher, results(item) + "/people/" + studentId + "/attempts")).hasStatusOk();
        var fresh = launched(student, item);
        assertThat(TenantApi.<String>json(fresh, "$.mode")).isEqualTo("NORMAL");
        assertThat(TenantApi.<Integer>json(fresh, "$.attemptNumber")).isEqualTo(1);
        assertThat(TenantApi.<String>json(fresh, "$.attemptId")).isNotEqualTo(old);
        assertThat(TenantApi.<Integer>json(me(student, item), "$.attemptsUsed")).isEqualTo(1);
    }

    @Test
    void studentGets403() {
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        play(student, item, DONE_85, false);
        for (String token : List.of(student, outsider)) {
            assertCode(api.get(token, results(item) + "/people"), 403, "FORBIDDEN");
            assertCode(api.get(token, results(item) + "/people/" + studentId), 403, "FORBIDDEN");
            assertThat(api.get(token, results(item) + "/export.csv")).hasStatus(403);
            assertCode(api.delete(token, results(item) + "/people/" + studentId + "/attempts"), 403, "FORBIDDEN");
        }
        assertThat(rows("SELECT count(*) FROM scorm_attempt WHERE item_id = ?::uuid", item)).isEqualTo(1);
    }

    @Test
    void readOnlyCourseCannotDelete() {
        String item = playableActivity("Actividad", "una-12-sin-maestria");
        play(student, item, DONE_85, false);
        closeCoursePeriod();

        assertCode(api.delete(teacher, results(item) + "/people/" + studentId + "/attempts"), 409, "COURSE_READ_ONLY");
        assertThat(rows("SELECT count(*) FROM scorm_attempt WHERE item_id = ?::uuid", item)).isEqualTo(1);
        assertThat(api.get(teacher, results(item) + "/people")).as("leer sigue permitido").hasStatusOk();
    }
}
