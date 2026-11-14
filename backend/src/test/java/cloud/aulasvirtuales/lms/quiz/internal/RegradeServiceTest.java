package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.quiz.QuizGradeChanged;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Recalificar una pregunta (spec §8) con su versión actual: la vista previa exacta (sube, baja, sin cambios por calificación manual)
 * que no escribe nada, aplicar (notas, foto e historial, un evento por persona cuya nota cambió), la respuesta calificada a mano
 * intacta y el 409 cuando cambian las opciones.
 */
@RecordApplicationEvents
class RegradeServiceTest extends QuizFlowSupport {

    /** «Cuatro» (a) es la correcta; la docente se equivocó y la corrige a «Cinco» (b). */
    static final String KEY_A = """
            {"type":"choice","shuffle":false,"options":[{"id":"a","text":"Cuatro","fraction":1},{"id":"b","text":"Cinco","fraction":0},
             {"id":"c","text":"Seis","fraction":0}]}""";
    static final String KEY_B = """
            {"type":"choice","shuffle":false,"options":[{"id":"a","text":"Cuatro","fraction":0},{"id":"b","text":"Cinco","fraction":1},
             {"id":"c","text":"Seis","fraction":0}]}""";

    @Autowired ApplicationEvents events;

    String quizId;
    String choice;
    UUID betoId, carlaId, darioId;
    String alumnaAttempt, betoAttempt, carlaAttempt, darioAttempt;

    @BeforeEach
    void fourAttempts() {
        choice = question(courseId, "SINGLE_CHOICE", "Suma", KEY_A, null);
        String trueFalse = newQuestion(courseId, "TRUE_FALSE", "VF", null);
        quizId = newQuiz(courseId, "Parcial");
        structure(quizId, "[{\"questionId\":\"%s\",\"points\":2},{\"questionId\":\"%s\",\"points\":1}]".formatted(choice, trueFalse));
        publish(quizId);
        betoId = newStudent("beto");
        carlaId = newStudent("carla");
        darioId = newStudent("dario");
        alumnaAttempt = take(student, "Cuatro");
        betoAttempt = take(api.login("beto", "ClaveUser123"), "Cinco");
        carlaAttempt = take(api.login("carla", "ClaveUser123"), "Seis");
        darioAttempt = take(api.login("dario", "ClaveUser123"), "Cinco");
        // la docente califica a mano la de Darío
        var manual = api.put(teacher, results() + "/attempts/" + darioAttempt + "/questions/0/grade", "{\"points\":1,\"comment\":\"Casi\"}");
        assertThat(manual).as(TenantApi.body(manual)).hasStatusOk();
    }

    // ------------------------------------------------------------------ ayudas

    private String results() { return quiz(quizId) + "/results"; }

    private String take(String token, String option) {
        String id = startAttemptAs(token, quizId);
        answerAs(token, quizId, id, 0, "{\"type\":\"chosen\",\"optionIds\":[\"%s\"]}".formatted(optionKeyAs(token, quizId, id, 0, option)));
        submitAs(token, quizId, id);
        return id;
    }

    private void editChoice(String data) {
        var r = api.put(teacher, bank() + "/questions/" + choice, """
                {"type":"SINGLE_CHOICE","name":"Suma","textMd":"Enunciado de Suma","data":%s}""".formatted(data));
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
    }

    private MvcTestResult preview() {
        return api.post(teacher, results() + "/regrade/preview", "{\"questionId\":\"%s\"}".formatted(choice));
    }

    private MvcTestResult apply() { return api.post(teacher, results() + "/regrade", "{\"questionId\":\"%s\"}".formatted(choice)); }

    private String raw(String attemptId) {
        return tenantQuery(String.class, "SELECT raw_points::text FROM quiz_attempt WHERE id = ?::uuid", attemptId);
    }

    private String row(String attemptId) {
        return tenantQuery(String.class, """
                SELECT concat_ws('|', fraction, points, manual::text, comment,
                                 (CAST(snapshot -> 'data' -> 'options' -> 1 ->> 'fraction' AS numeric) = 1)::text)
                  FROM quiz_attempt_question WHERE attempt_id = ?::uuid AND position = 0""", attemptId);
    }

    /** Todo lo que recalificar podría tocar: fotos, correcciones, puntos de los intentos e historial. */
    private String fingerprint() {
        return tenantQuery(String.class, """
                SELECT md5(coalesce((SELECT string_agg(concat_ws('|', aq.id, aq.snapshot, aq.fraction, aq.points, aq.manual, aq.comment), ',' ORDER BY aq.id)
                                       FROM quiz_attempt_question aq), '')
                           || coalesce((SELECT string_agg(concat_ws('|', a.id, a.state, a.raw_points), ',' ORDER BY a.id) FROM quiz_attempt a), '')
                           || (SELECT count(*) FROM quiz_grade_history))""");
    }

    // ------------------------------------------------------------------ pruebas

    @Test
    void previewIsExactAndWritesNothing() {
        editChoice(KEY_B);
        String before = fingerprint();
        var r = preview();
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        assertThat(TenantApi.<Integer>json(r, "$.changed")).isEqualTo(2);
        assertThat(TenantApi.<Integer>json(r, "$.up")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(r, "$.down")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(r, "$.unchangedManual")).isEqualTo(1);
        assertThat(TenantApi.body(r)).doesNotContain("incompatible");
        assertThat(fingerprint()).isEqualTo(before);
    }

    @Test
    void applyChangesGradesSnapshotAndHistory() {
        editChoice(KEY_B);
        events.clear();
        var r = apply();
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        assertThat(TenantApi.<Integer>json(r, "$.changed")).isEqualTo(2);

        assertThat(raw(alumnaAttempt)).isEqualTo("0.0000");
        assertThat(raw(betoAttempt)).isEqualTo("2.0000");
        assertThat(raw(carlaAttempt)).isEqualTo("0.0000");
        assertThat(row(betoAttempt)).isEqualTo("1.0000000|2.0000|false|true");
        assertThat(row(carlaAttempt)).isEqualTo("0.0000000|0.0000|false|true");      // sin cambio de nota, pero con la clave nueva
        assertThat(tenantQuery(Integer.class, "SELECT count(*) FROM quiz_grade_history WHERE source = 'REGRADE' AND actor_id = ?", teacherId))
                .isEqualTo(2);
        assertThat(tenantQuery(String.class, """
                SELECT concat_ws('|', before ->> 'points', after ->> 'points') FROM quiz_grade_history
                 WHERE source = 'REGRADE' AND attempt_id = ?::uuid""", UUID.fromString(betoAttempt))).isEqualTo("0.0000|2.0000");
        assertThat(events.stream(QuizGradeChanged.class).map(QuizGradeChanged::userId)).containsExactlyInAnyOrder(studentId, betoId);
        // el informe ya muestra la nota nueva y la persona recibe el aviso
        assertThat(TenantApi.<java.util.List<Number>>json(api.get(teacher, results() + "/attempts"),
                "$.items[?(@.attemptId=='" + betoAttempt + "')].grade").getFirst().doubleValue()).isCloseTo(6.6666667, within(1e-6));
        assertThat(TenantApi.<java.util.List<String>>json(api.get(api.login("beto", "ClaveUser123"), "/api/tenant/notifications"),
                "$.items[?(@.type=='quiz.graded')].link")).hasSize(1);

        // recalificar otra vez no cambia nada
        events.clear();
        var again = apply();
        assertThat(TenantApi.<Integer>json(again, "$.changed")).isZero();
        assertThat(events.stream(QuizGradeChanged.class)).isEmpty();
    }

    @Test
    void theManuallyGradedAnswerIsUntouched() {
        String before = row(darioAttempt);
        assertThat(before).isEqualTo("0.5000000|1.0000|true|Casi|false");
        editChoice(KEY_B);
        assertThat(apply()).hasStatusOk();
        assertThat(row(darioAttempt)).isEqualTo(before);
        assertThat(raw(darioAttempt)).isEqualTo("1.0000");
        assertThat(tenantQuery(Integer.class, "SELECT count(*) FROM quiz_grade_history WHERE attempt_id = ?::uuid AND source = 'REGRADE'",
                UUID.fromString(darioAttempt))).isZero();
    }

    @Test
    void changedOptionsAre409() {
        editChoice("""
                {"type":"choice","shuffle":false,"options":[{"id":"a","text":"Cuatro","fraction":0},{"id":"b","text":"Cinco","fraction":1},
                 {"id":"c","text":"Seis","fraction":0},{"id":"d","text":"Siete","fraction":0}]}""");
        String before = fingerprint();
        var p = preview();
        assertThat(p).as(TenantApi.body(p)).hasStatusOk();
        assertThat(TenantApi.<String>json(p, "$.incompatible.reason")).isEqualTo("optionsChanged");
        var r = apply();
        assertThat(r).as(TenantApi.body(r)).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("QUIZ_REGRADE_INCOMPATIBLE");
        assertThat(TenantApi.<String>json(r, "$.reason")).isEqualTo("optionsChanged");
        assertThat(fingerprint()).isEqualTo(before);
    }

    @Test
    void regradeNeedsCourseUpdate() {
        UUID assistantId = UUID.fromString(api.createUser(admin, "ayudante"));
        enrol(courseId, assistantId, "assistant");
        String assistant = api.login("ayudante", "ClaveUser123");
        assertThat(api.get(assistant, results() + "/attempts")).hasStatusOk();
        assertThat(api.post(assistant, results() + "/regrade/preview", "{\"questionId\":\"%s\"}".formatted(choice))).hasStatus(403);
        assertThat(api.post(assistant, results() + "/regrade", "{\"questionId\":\"%s\"}".formatted(choice))).hasStatus(403);
        assertThat(api.post(teacher, results() + "/regrade/preview", "{\"questionId\":\"%s\"}".formatted(UUID.randomUUID()))).hasStatus(404);
        assertInvalid(api.post(teacher, results() + "/regrade/preview", "{}"), "questionId", "required");
    }
}
