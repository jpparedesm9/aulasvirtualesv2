package cloud.aulasvirtuales.lms.quiz.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.quiz.QuizAttemptSubmitted;
import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.quiz.QuizGradeChanged;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * El intento del estudiante (spec §7): las comprobaciones al empezar y en qué orden, retomar, la vista sin la clave mientras está en
 * curso, el autoguardado por secuencia, la hora límite, el envío idempotente, la revisión según las opciones y la vista previa.
 */
@RecordApplicationEvents
class AttemptControllerTest extends QuizFlowSupport {

    /** Opción múltiple: «Cuatro» vale todo; cada opción con su retroalimentación. */
    static final String CHOICE = """
            {"type":"choice","shuffle":true,"options":[{"id":"a","text":"Cuatro","fraction":1,"feedbackMd":"Bien hecho"},
             {"id":"b","text":"Cinco","fraction":0,"feedbackMd":"Revisa la suma"}]}""";

    @Autowired ApplicationEvents events;

    String quizId;
    String choice;
    String trueFalse;

    @BeforeEach
    void publishedQuiz() {
        choice = question(courseId, "SINGLE_CHOICE", "Suma", CHOICE, null);
        trueFalse = newQuestion(courseId, "TRUE_FALSE", "VF", null);
        quizId = newQuiz(courseId, "Parcial");
        structure(quizId, "[{\"questionId\":\"%s\",\"points\":2},{\"questionId\":\"%s\",\"points\":1}]".formatted(choice, trueFalse));
        publish(quizId);
    }

    // ------------------------------------------------------------------ ayudas

    private String base() { return quiz(quizId); }

    private String attempts() { return base() + "/attempts"; }

    private MvcTestResult start(String token, String password) {
        return api.post(token, attempts(), password == null ? "{}" : "{\"password\":\"" + password + "\"}");
    }

    private String started(String token) {
        var r = start(token, null);
        assertThat(r).as(TenantApi.body(r)).hasStatus(201);
        return TenantApi.json(r, "$.attemptId");
    }

    private MvcTestResult view(String token, String attemptId) { return api.get(token, attempts() + "/" + attemptId); }

    private MvcTestResult answer(String token, String attemptId, int position, String response, int seq) {
        return api.put(token, attempts() + "/" + attemptId + "/answers/" + position,
                "{\"response\":%s,\"seq\":%d}".formatted(response, seq));
    }

    private MvcTestResult submit(String token, String attemptId) { return api.post(token, attempts() + "/" + attemptId + "/submit", "{}"); }

    private void configure(String json) {
        var r = api.patch(teacher, base(), json);
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
    }

    /** La clave opaca del intento de la opción con ese texto en la pregunta 0 (la opción múltiple). */
    private String key(String token, String attemptId, String text) {
        List<String> keys = TenantApi.json(view(token, attemptId), "$.questions[0].options[?(@.text=='" + text + "')].id");
        assertThat(keys).hasSize(1);
        return keys.getFirst();
    }

    private static String chosen(String id) { return "{\"type\":\"chosen\",\"optionIds\":[\"" + id + "\"]}"; }

    private static void assertCode(MvcTestResult r, int status, String code) {
        assertThat(r).as(TenantApi.body(r)).hasStatus(status);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo(code);
    }

    private String state(String attemptId) {
        return tenantQuery(String.class, "SELECT state FROM quiz_attempt WHERE id = ?::uuid", attemptId);
    }

    private void expire(String attemptId) {
        tenantSql(j -> j.update("UPDATE quiz_attempt SET deadline_at = now() - interval '1 minute' WHERE id = ?::uuid", attemptId));
    }

    private boolean completed(String token) {
        List<Boolean> done = TenantApi.json(api.get(token, "/api/tenant/courses/" + courseId + "/progress"),
                "$.items[?(@.itemId=='" + quizId + "')].completed");
        return !done.isEmpty() && done.getFirst();
    }

    // ------------------------------------------------------------------ empezar

    @Test
    void startChecksInOrder() {
        // 1. matrícula de estudiante vigente: quien no está matriculado no rinde
        assertCode(start(outsider, null), 403, "FORBIDDEN");

        // 2. el ítem visible: un borrador no existe para el estudiante (aunque tampoco esté abierto)
        String draft = newQuiz(courseId, "Borrador");
        structure(draft, "[{\"questionId\":\"%s\"}]".formatted(trueFalse));
        assertThat(api.patch(teacher, quiz(draft), "{\"openAt\":\"%s\",\"password\":\"x\"}"
                .formatted(Instant.now().plus(1, ChronoUnit.DAYS)))).hasStatusOk();
        assertCode(api.post(student, quiz(draft) + "/attempts", "{}"), 404, "NOT_FOUND");

        // 4. la ventana (antes que la clave): aún no abre, o ya cerró
        configure("{\"openAt\":\"%s\",\"password\":\"clave\"}".formatted(Instant.now().plus(1, ChronoUnit.DAYS)));
        assertCode(start(student, "mala"), 409, "QUIZ_NOT_OPEN");
        configure("{\"openAt\":\"%s\",\"closeAt\":\"%s\"}"
                .formatted(Instant.now().minus(2, ChronoUnit.HOURS), Instant.now().minus(1, ChronoUnit.HOURS)));
        assertCode(start(student, "mala"), 409, "QUIZ_NOT_OPEN");

        // 5. los intentos (antes que la clave)
        configure("{\"openAt\":null,\"closeAt\":null}");
        var first = start(student, "clave");
        assertThat(first).hasStatus(201);
        assertThat(submit(student, TenantApi.json(first, "$.attemptId"))).hasStatusOk();
        assertCode(start(student, "mala"), 409, "QUIZ_NO_ATTEMPTS_LEFT");

        // 6. la clave
        configure("{\"maxAttempts\":3}");
        assertCode(start(student, "mala"), 403, "QUIZ_PASSWORD");
        assertCode(start(student, null), 403, "QUIZ_PASSWORD");

        // y por último, preguntas suficientes para las casillas al azar
        String unit = newCategory(courseId, "Unidad corta");
        newQuestion(courseId, "TRUE_FALSE", "Única", unit);
        String scarce = newQuiz(courseId, "Corto");
        structure(scarce, "[{\"randomCategoryId\":\"%s\"},{\"randomCategoryId\":\"%s\"}]".formatted(unit, unit));
        publish(scarce);
        assertCode(api.post(student, quiz(scarce) + "/attempts", "{}"), 409, "QUIZ_NOT_ENOUGH_QUESTIONS");
        assertThat(tenantQuery(Integer.class, "SELECT count(*) FROM quiz_attempt WHERE item_id = ?::uuid", scarce)).isZero();

        assertThat(start(student, "clave")).hasStatus(201);
    }

    @Test
    void tenWrongPasswordsLockThatStudentOutOfThatQuizForAMinute() {
        configure("{\"password\":\"clave\"}");
        for (int i = 0; i < 10; i++) assertCode(start(student, "mala" + i), 403, "QUIZ_PASSWORD");
        // la undécima, también con la clave buena: 429 con la espera (cabecera y cuerpo); no se crea ningún intento
        var limited = start(student, "clave");
        assertCode(limited, 429, "RATE_LIMITED");
        long retry = Long.parseLong(limited.getResponse().getHeader("Retry-After"));
        assertThat(retry).isBetween(1L, 60L);
        assertThat(TenantApi.<Number>json(limited, "$.retryAfterSeconds").longValue()).isEqualTo(retry);
        assertThat(tenantQuery(Integer.class, "SELECT count(*) FROM quiz_attempt WHERE item_id = ?::uuid", quizId)).isZero();

        // otra estudiante del mismo cuestionario, y la misma estudiante en otro cuestionario con clave, no se ven afectadas
        newStudent("ana");
        assertThat(api.post(api.login("ana", "ClaveUser123"), attempts(), "{\"password\":\"clave\"}")).hasStatus(201);
        String other = newQuiz(courseId, "Otro");
        structure(other, "[{\"questionId\":\"%s\"}]".formatted(trueFalse));
        publish(other);
        assertThat(api.patch(teacher, quiz(other), "{\"password\":\"otra\"}")).hasStatusOk();
        assertCode(api.post(student, quiz(other) + "/attempts", "{\"password\":\"mala\"}"), 403, "QUIZ_PASSWORD");
        assertThat(api.post(student, quiz(other) + "/attempts", "{\"password\":\"otra\"}")).hasStatus(201);
    }

    @Test
    void resumesInsteadOfDuplicating() {
        String id = started(student);
        var again = start(student, null);
        assertThat(again).hasStatus(200);
        assertThat(TenantApi.<String>json(again, "$.attemptId")).isEqualTo(id);
        assertThat(tenantQuery(Integer.class, "SELECT count(*) FROM quiz_attempt WHERE item_id = ?::uuid", quizId)).isEqualTo(1);
        assertThat(TenantApi.<String>json(api.get(student, base() + "/me"), "$.inProgressAttemptId")).isEqualTo(id);
    }

    @Test
    void wrongPasswordIs403() {
        configure("{\"password\":\"  Secreta \"}");
        assertCode(start(student, null), 403, "QUIZ_PASSWORD");
        assertCode(start(student, "secreta"), 403, "QUIZ_PASSWORD");
        assertThat(TenantApi.<Boolean>json(api.get(student, base() + "/me"), "$.passwordRequired")).isTrue();
        assertThat(start(student, " Secreta  ")).hasStatus(201);
        // retomar no vuelve a pedir la clave
        assertThat(start(student, null)).hasStatus(200);
    }

    @Test
    void readOnlyCourseCannotStart() {
        configure("{\"openAt\":\"%s\"}".formatted(Instant.now().plus(1, ChronoUnit.DAYS)));
        closeCoursePeriod();
        assertCode(start(student, null), 409, "COURSE_READ_ONLY");
    }

    @Test
    void teacherCannotAttemptButCanPreview() {
        assertCode(start(teacher, null), 403, "FORBIDDEN");
        assertCode(api.post(student, base() + "/preview", "{}"), 404, "NOT_FOUND");

        // la vista previa: sin ventana ni límite de intentos, y también en borrador
        configure("{\"openAt\":\"%s\",\"maxAttempts\":1,\"password\":\"clave\"}".formatted(Instant.now().plus(1, ChronoUnit.DAYS)));
        var p = api.post(teacher, base() + "/preview", "{}");
        assertThat(p).as(TenantApi.body(p)).hasStatus(201);
        String preview = TenantApi.json(p, "$.attemptId");
        String a = key(teacher, preview, "Cuatro");
        assertThat(TenantApi.<Boolean>json(view(teacher, preview), "$.preview")).isTrue();
        assertThat(api.post(teacher, base() + "/preview", "{}")).hasStatus(200);
        assertThat(answer(teacher, preview, 0, chosen(a), 1)).hasStatus(204);
        var done = submit(teacher, preview);
        assertThat(done).hasStatusOk();
        assertThat(TenantApi.<String>json(done, "$.state")).isEqualTo("GRADED");
        // el personal ve todo en la revisión
        assertThat(TenantApi.<String>json(done, "$.questions[0].feedbackMd")).isEqualTo("Bien hecho");
        assertThat(api.post(teacher, base() + "/preview", "{}")).hasStatus(201);
        // la alumna no ve los intentos de vista previa de la docente
        assertCode(view(student, preview), 404, "NOT_FOUND");
    }

    // ------------------------------------------------------------------ responder

    @Test
    void keyNeverLeavesTheServerWhileInProgress() {
        String essay = newQuestion(courseId, "ESSAY", "Ensayo", null);
        String matching = question(courseId, "MATCHING", "Capitales", """
                {"type":"matching","pairs":[{"id":"p1","prompt":"Ecuador","answer":"Quito"},{"id":"p2","prompt":"Perú","answer":"Lima"}],
                 "distractors":["Bogotá"]}""", null);
        String ordering = question(courseId, "ORDERING", "Orden", """
                {"type":"ordering","items":[{"id":"i1","text":"uno"},{"id":"i2","text":"dos"},{"id":"i3","text":"tres"}]}""", null);
        String shortAnswer = question(courseId, "SHORT_ANSWER", "Capital", """
                {"type":"shortAnswer","answers":[{"text":"Quito","fraction":1,"feedbackMd":"Exacto"}],"caseSensitive":false,"ignoreAccents":true}""",
                null);
        String numerical = question(courseId, "NUMERICAL", "Pi", """
                {"type":"numerical","answers":[{"value":3.14,"tolerance":0.01,"fraction":1,"feedbackMd":"π"}]}""", null);
        tenantSql(j -> j.update("UPDATE quiz_question SET data = jsonb_set(data, '{graderInfoMd}', '\"rúbrica secreta\"') WHERE id = ?::uuid",
                UUID.fromString(essay)));
        structure(quizId, "[" + String.join(",", List.of(choice, trueFalse, essay, matching, ordering, shortAnswer, numerical).stream()
                .map(id -> "{\"questionId\":\"" + id + "\"}").toList()) + "]");

        String id = started(student);
        String a = key(student, id, "Cuatro");
        var r = view(student, id);
        assertThat(r).hasStatusOk();
        String body = TenantApi.body(r);
        assertThat(body).doesNotContain("fraction", "feedback", "Feedback", "Bien hecho", "Revisa la suma", "rightAnswer", "correct",
                "rúbrica secreta", "graderInfo", "Exacto", "3.14", "tolerance", "General de");
        assertThat(TenantApi.<String>json(r, "$.state")).isEqualTo("IN_PROGRESS");
        assertThat(TenantApi.<List<List<Integer>>>json(r, "$.pages")).containsExactly(List.of(0, 1, 2, 3, 4, 5, 6));
        assertThat(TenantApi.<List<String>>json(r, "$.questions[0].options[*].text")).containsExactlyInAnyOrder("Cuatro", "Cinco");
        assertThat(TenantApi.<String>json(r, "$.questions[0].textMd")).isEqualTo("Enunciado de Suma");
        // emparejar: los enunciados y las respuestas sueltas (con el distractor), sin el par
        assertThat(TenantApi.<List<String>>json(r, "$.questions[3].options[*].text")).containsExactlyInAnyOrder("Ecuador", "Perú");
        assertThat(TenantApi.<List<String>>json(r, "$.questions[3].answers[*].text")).containsExactlyInAnyOrder("Quito", "Lima", "Bogotá");
        // ordenar: los elementos barajados, nunca en el orden correcto
        assertThat(TenantApi.<List<String>>json(r, "$.questions[4].options[*].text")).containsExactlyInAnyOrder("uno", "dos", "tres")
                .isNotEqualTo(List.of("uno", "dos", "tres"));
        assertThat(TenantApi.<Object>json(r, "$.serverNow")).isNotNull();

        // identificadores opacos del intento: ningún id del banco (los elige quien escribe y delatarían la clave)
        List<String> keys = TenantApi.json(r, "$.questions[*].options[*].id");
        keys.addAll(TenantApi.json(r, "$.questions[*].answers[*].id"));
        assertThat(keys).hasSize(2 + 2 + 3 + 3).doesNotHaveDuplicates()
                .doesNotContainAnyElementsOf(List.of("a", "b", "p1", "p2", "i1", "i2", "i3"));
        assertThat(body).doesNotContain("\"i1\"", "\"i2\"", "\"p1\"", "\"p2\"", "\"a\"", "\"b\"");
        // y otro intento del mismo cuestionario tiene otras
        String preview = TenantApi.json(api.post(teacher, base() + "/preview", "{}"), "$.attemptId");
        List<String> previewKeys = TenantApi.json(view(teacher, preview), "$.questions[*].options[*].id");
        assertThat(previewKeys).doesNotContainAnyElementsOf(keys);

        // las respuestas van con esas claves y se corrigen contra la clave del banco
        String ecuador = TenantApi.<List<String>>json(r, "$.questions[3].options[?(@.text=='Ecuador')].id").getFirst();
        String peru = TenantApi.<List<String>>json(r, "$.questions[3].options[?(@.text=='Perú')].id").getFirst();
        String quito = TenantApi.<List<String>>json(r, "$.questions[3].answers[?(@.text=='Quito')].id").getFirst();
        String lima = TenantApi.<List<String>>json(r, "$.questions[3].answers[?(@.text=='Lima')].id").getFirst();
        assertThat(answer(student, id, 3, "{\"type\":\"matched\",\"pairIdToAnswer\":{\"%s\":\"%s\",\"%s\":\"%s\"}}"
                .formatted(ecuador, quito, peru, lima), 1)).hasStatus(204);
        List<String> ordered = List.of("uno", "dos", "tres").stream()
                .map(t -> TenantApi.<List<String>>json(r, "$.questions[4].options[?(@.text=='" + t + "')].id").getFirst()).toList();
        assertThat(answer(student, id, 4, "{\"type\":\"ordered\",\"itemIds\":[\"%s\",\"%s\",\"%s\"]}"
                .formatted(ordered.get(0), ordered.get(1), ordered.get(2)), 1)).hasStatus(204);
        assertThat(TenantApi.<String>json(view(student, id), "$.questions[3].response.pairIdToAnswer['" + ecuador + "']")).isEqualTo(quito);
        // lo guardado queda en la forma del banco (la que corrige y recalifica)
        assertThat(tenantQuery(String.class, "SELECT response ->> 'itemIds' FROM quiz_attempt_question WHERE attempt_id = ?::uuid AND position = 4", id))
                .isEqualTo("[\"i1\", \"i2\", \"i3\"]");
        // un id del banco no es una clave del intento
        assertInvalid(answer(student, id, 0, chosen("a"), 2), "response", "invalid");

        // al enviar, por defecto solo la nota: sin retroalimentación ni respuesta correcta hasta el cierre
        assertThat(answer(student, id, 0, chosen(a), 1)).hasStatus(204);
        var done = submit(student, id);
        assertThat(done).hasStatusOk();
        assertThat(TenantApi.<String>json(done, "$.state")).isEqualTo("NEEDS_GRADING");
        assertThat(tenantQuery(String.class, "SELECT string_agg(fraction::text, ',' ORDER BY position) FROM quiz_attempt_question WHERE attempt_id = ?::uuid AND position IN (3, 4)", id))
                .isEqualTo("1.0000000,1.0000000");
        assertThat(TenantApi.body(done)).doesNotContain("Bien hecho", "rúbrica secreta", "\"rightAnswer\":{");
    }

    @Test
    void reviewFollowsTheOptionsBeforeAndAfterTheClose() {
        String id = started(student);
        String a = key(student, id, "Cuatro");
        assertThat(answer(student, id, 0, chosen(a), 1)).hasStatus(204);
        var done = submit(student, id);
        assertThat(TenantApi.<Number>json(done, "$.grade").doubleValue()).isCloseTo(6.6666667, within(1e-6));
        assertThat(TenantApi.body(done)).doesNotContain("Bien hecho", "\"outcome\"");

        // tras el cierre: todo
        configure("{\"openAt\":\"%s\",\"closeAt\":\"%s\"}"
                .formatted(Instant.now().minus(2, ChronoUnit.HOURS), Instant.now().minus(1, ChronoUnit.SECONDS)));
        var later = view(student, id);
        assertThat(TenantApi.<String>json(later, "$.questions[0].feedbackMd")).isEqualTo("Bien hecho");
        assertThat(TenantApi.<String>json(later, "$.questions[0].generalFeedbackMd")).isEqualTo("General de Suma");
        assertThat(TenantApi.<String>json(later, "$.questions[0].outcome")).isEqualTo("correct");
        assertThat(TenantApi.<List<String>>json(later, "$.questions[0].rightAnswer.optionIds")).containsExactly(a);
        assertThat(TenantApi.<Boolean>json(later, "$.questions[1].rightAnswer.value")).isTrue();
        assertThat(TenantApi.<String>json(later, "$.questions[1].outcome")).isEqualTo("incorrect");

        // «nota solo después del cierre»: antes del cierre ni la nota en /me
        configure("{\"closeAt\":\"%s\",\"maxAttempts\":2,\"review\":{\"afterAttempt\":{\"marks\":false,\"correctness\":false,\"rightAnswer\":false,\"feedback\":false},\"afterClose\":{\"marks\":true,\"correctness\":true,\"rightAnswer\":true,\"feedback\":true}}}"
                .formatted(Instant.now().plus(1, ChronoUnit.DAYS)));
        var me = api.get(student, base() + "/me");
        assertThat(TenantApi.body(me)).doesNotContain("grade\"", "bestGrade");
        assertThat(TenantApi.<String>json(me, "$.attempts[0].state")).isEqualTo("GRADED");
        assertThat(TenantApi.body(view(student, id))).doesNotContain("\"grade\"", "\"points\"");
    }

    @Test
    void meShowsTheWindowAttemptsAndTheVisibleGrade() {
        var before = api.get(student, base() + "/me");
        assertThat(before).hasStatusOk();
        assertThat(TenantApi.<String>json(before, "$.window")).isEqualTo("OPEN");
        assertThat(TenantApi.<Integer>json(before, "$.attemptsAllowed")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(before, "$.attemptsUsed")).isZero();
        assertThat(TenantApi.<String>json(before, "$.gradeMethod")).isEqualTo("HIGHEST");
        assertThat(TenantApi.<Boolean>json(before, "$.passwordRequired")).isFalse();
        assertThat(TenantApi.body(before)).doesNotContain("inProgressAttemptId", "bestGrade");
        assertThat(api.get(outsider, base() + "/me")).hasStatus(403);

        String id = started(student);
        String a = key(student, id, "Cuatro");
        assertThat(answer(student, id, 0, chosen(a), 1)).hasStatus(204);
        assertThat(answer(student, id, 1, "{\"type\":\"bool\",\"value\":true}", 1)).hasStatus(204);
        submit(student, id);
        var after = api.get(student, base() + "/me");
        assertThat(TenantApi.<Integer>json(after, "$.attemptsUsed")).isEqualTo(1);
        assertThat(TenantApi.<Number>json(after, "$.bestGrade").doubleValue()).isEqualTo(10.0);
        assertThat(TenantApi.<Number>json(after, "$.attempts[0].grade").doubleValue()).isEqualTo(10.0);
        assertThat(TenantApi.<Integer>json(after, "$.attempts[0].number")).isEqualTo(1);
    }

    @Test
    void staleSeqIs409WithCurrent() {
        String id = started(student);
        String a = key(student, id, "Cuatro");
        String b = key(student, id, "Cinco");
        assertThat(answer(student, id, 0, chosen(a), 1)).hasStatus(204);
        var stale = answer(student, id, 0, chosen(b), 1);
        assertCode(stale, 409, "QUIZ_STALE_ANSWER");
        assertThat(TenantApi.<Integer>json(stale, "$.seq")).isEqualTo(1);
        assertThat(TenantApi.<List<String>>json(stale, "$.response.optionIds")).containsExactly(a);

        assertThat(answer(student, id, 0, chosen(b), 3)).hasStatus(204);
        var older = answer(student, id, 0, chosen(a), 2);
        assertCode(older, 409, "QUIZ_STALE_ANSWER");
        assertThat(TenantApi.<Integer>json(older, "$.seq")).isEqualTo(3);

        var r = view(student, id);
        assertThat(TenantApi.<List<String>>json(r, "$.questions[0].response.optionIds")).containsExactly(b);
        assertThat(TenantApi.<Integer>json(r, "$.questions[0].seq")).isEqualTo(3);

        // borrar la respuesta también es una escritura con secuencia
        assertThat(answer(student, id, 0, "null", 4)).hasStatus(204);
        assertThat(TenantApi.body(view(student, id))).doesNotContain("optionIds");
    }

    @Test
    void answersAreValidated() {
        String id = started(student);
        String a = key(student, id, "Cuatro");
        assertInvalid(answer(student, id, 0, "{\"type\":\"bool\",\"value\":true}", 1), "response", "invalid");
        assertInvalid(answer(student, id, 0, chosen("zzz"), 1), "response", "invalid");
        assertInvalid(answer(student, id, 0, "{\"type\":\"nada\"}", 1), "response", "invalid");
        assertInvalid(answer(student, id, 1, "{\"type\":\"bool\",\"value\":null}", 1), "response", "invalid");
        assertInvalid(api.put(student, attempts() + "/" + id + "/answers/0", "{\"response\":" + chosen(a) + "}"), "seq", "required");
        assertInvalid(answer(student, id, 0, chosen(a), 0), "seq", "range");
        assertCode(answer(student, id, 9, chosen(a), 1), 404, "NOT_FOUND");
        // nadie más toca el intento
        assertCode(answer(outsider, id, 0, chosen(a), 1), 404, "NOT_FOUND");
        assertCode(view(teacher, id), 404, "NOT_FOUND");
        assertCode(api.get(student, quiz(newQuiz(courseId, "Otro")) + "/attempts/" + id), 404, "NOT_FOUND");
    }

    @Test
    void flagsAreSaved() {
        String id = started(student);
        assertThat(api.put(student, attempts() + "/" + id + "/flags/1", "{\"flagged\":true}")).hasStatus(204);
        assertThat(TenantApi.<List<Boolean>>json(view(student, id), "$.questions[*].flagged")).containsExactly(false, true);
        assertInvalid(api.put(student, attempts() + "/" + id + "/flags/1", "{}"), "flagged", "required");
        submit(student, id);
        assertCode(api.put(student, attempts() + "/" + id + "/flags/0", "{\"flagged\":true}"), 409, "QUIZ_ATTEMPT_CLOSED");
    }

    @Test
    void answerAfterDeadlineIsRefusedAndAttemptSubmitsWithSaved() {
        String id = started(student);
        String a = key(student, id, "Cuatro");
        String b = key(student, id, "Cinco");
        assertThat(answer(student, id, 0, chosen(a), 1)).hasStatus(204);
        expire(id);
        assertCode(answer(student, id, 0, chosen(b), 2), 409, "QUIZ_ATTEMPT_CLOSED");
        assertThat(state(id)).isEqualTo("GRADED");
        var r = view(student, id);
        assertThat(TenantApi.<List<String>>json(r, "$.questions[0].response.optionIds")).containsExactly(a);
        assertThat(TenantApi.<Number>json(r, "$.grade").doubleValue()).isCloseTo(6.6666667, within(1e-6));
        // el envío lleva la hora límite, no la de la respuesta rechazada
        assertThat(tenantQuery(Boolean.class, "SELECT submitted_at = deadline_at FROM quiz_attempt WHERE id = ?::uuid", id)).isTrue();
    }

    @Test
    void readingAnOverdueAttemptSubmitsIt() {
        String id = started(student);
        assertThat(answer(student, id, 1, "{\"type\":\"bool\",\"value\":true}", 1)).hasStatus(204);
        expire(id);
        var r = view(student, id);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.state")).isEqualTo("GRADED");
        assertThat(state(id)).isEqualTo("GRADED");
        assertThat(events.stream(QuizAttemptSubmitted.class)).hasSize(1);
        // y empezar otra vez ya no lo retoma
        assertCode(start(student, null), 409, "QUIZ_NO_ATTEMPTS_LEFT");
    }

    @Test
    void answerInAReadOnlyCourseIs409() {
        String id = started(student);
        String a = key(student, id, "Cuatro");
        closeCoursePeriod();
        assertCode(answer(student, id, 0, chosen(a), 1), 409, "COURSE_READ_ONLY");
        assertCode(api.put(student, attempts() + "/" + id + "/flags/0", "{\"flagged\":true}"), 409, "COURSE_READ_ONLY");
        assertCode(submit(student, id), 409, "COURSE_READ_ONLY");
        // el intento queda en curso para el envío automático (Tarea 9); leerlo sigue funcionando
        assertThat(view(student, id)).hasStatusOk();
        assertThat(state(id)).isEqualTo("IN_PROGRESS");
    }

    // ------------------------------------------------------------------ enviar

    @Test
    void submitIsIdempotent() {
        String id = started(student);
        String a = key(student, id, "Cuatro");
        String b = key(student, id, "Cinco");
        assertThat(answer(student, id, 0, chosen(a), 1)).hasStatus(204);
        var first = submit(student, id);
        assertThat(first).hasStatusOk();
        assertThat(TenantApi.<String>json(first, "$.state")).isEqualTo("GRADED");
        String submittedAt = TenantApi.json(first, "$.submittedAt");
        var second = submit(student, id);
        assertThat(second).hasStatusOk();
        assertThat(TenantApi.<String>json(second, "$.submittedAt")).isEqualTo(submittedAt);
        assertThat(TenantApi.<Number>json(second, "$.grade").doubleValue()).isCloseTo(6.6666667, within(1e-6));
        assertThat(events.stream(QuizAttemptSubmitted.class)).hasSize(1);
        assertThat(events.stream(QuizGradeChanged.class)).hasSize(1);
        assertCode(answer(student, id, 0, chosen(b), 2), 409, "QUIZ_ATTEMPT_CLOSED");
        assertThat(tenantQuery(String.class, "SELECT points::text FROM quiz_attempt_question WHERE attempt_id = ?::uuid AND position = 0", id))
                .isEqualTo("2.0000");
        assertThat(tenantQuery(String.class, "SELECT raw_points::text || '/' || raw_max::text FROM quiz_attempt WHERE id = ?::uuid", id))
                .isEqualTo("2.0000/3.0000");
    }

    @Test
    void essayLeavesNeedsGrading() {
        String essay = newQuestion(courseId, "ESSAY", "Ensayo", null);
        structure(quizId, "[{\"questionId\":\"%s\"},{\"questionId\":\"%s\"}]".formatted(trueFalse, essay));
        String id = started(student);
        assertThat(answer(student, id, 1, "{\"type\":\"text\",\"value\":\"Mi ensayo\"}", 1)).hasStatus(204);
        var done = submit(student, id);
        assertThat(TenantApi.<String>json(done, "$.state")).isEqualTo("NEEDS_GRADING");
        assertThat(TenantApi.body(done)).doesNotContain("\"grade\"");
        assertThat(TenantApi.body(api.get(student, base() + "/me"))).doesNotContain("grade\"");
        assertThat(events.stream(QuizAttemptSubmitted.class)).hasSize(1);
        assertThat(events.stream(QuizGradeChanged.class)).isEmpty();
        assertThat(tenantQuery(Boolean.class, "SELECT fraction IS NULL AND points IS NULL FROM quiz_attempt_question WHERE attempt_id = ?::uuid AND position = 1", id))
                .isTrue();
    }

    @Test
    void firstSubmitCompletesTheItem() {
        String id = started(student);
        assertThat(completed(student)).isFalse();
        submit(student, id);
        assertThat(completed(student)).isTrue();
        QuizAttemptSubmitted e = events.stream(QuizAttemptSubmitted.class).findFirst().orElseThrow();
        assertThat(e.attemptId()).isEqualTo(UUID.fromString(id));
        assertThat(e.userId()).isEqualTo(studentId);
        assertThat(e.itemId()).isEqualTo(UUID.fromString(quizId));
        assertThat(e.courseId()).isEqualTo(UUID.fromString(courseId));
        assertThat(events.stream(QuizGradeChanged.class).map(QuizGradeChanged::userId)).containsExactly(studentId);
    }

    @Test
    void previewDoesNotCountNorComplete() {
        String preview = TenantApi.json(api.post(teacher, base() + "/preview", "{}"), "$.attemptId");
        assertThat(submit(teacher, preview)).hasStatusOk();
        assertThat(events.stream(QuizAttemptSubmitted.class)).isEmpty();
        assertThat(events.stream(QuizGradeChanged.class)).isEmpty();
        assertThat(tenantQuery(Integer.class, "SELECT count(*) FROM item_progress WHERE item_id = ?::uuid", quizId)).isZero();
        var staff = api.get(teacher, base());
        assertThat(TenantApi.<Integer>json(staff, "$.attemptsCount")).isZero();
        assertThat(TenantApi.<Boolean>json(staff, "$.structureLocked")).isFalse();
        // la alumna sigue con su único intento
        assertThat(start(student, null)).hasStatus(201);
    }

    @Test
    void retriedSubmitInAReadOnlyCourseReturnsTheReview() {
        String id = started(student);
        assertThat(submit(student, id)).hasStatusOk();
        closeCoursePeriod();
        var again = submit(student, id);
        assertThat(again).hasStatusOk();
        assertThat(TenantApi.<String>json(again, "$.state")).isEqualTo("GRADED");
    }

    @Test
    void meSubmitsAnOverdueAttemptBeforeAnswering() {
        String id = started(student);
        String a = key(student, id, "Cuatro");
        assertThat(answer(student, id, 0, chosen(a), 1)).hasStatus(204);
        expire(id);
        var me = api.get(student, base() + "/me");
        assertThat(me).hasStatusOk();
        assertThat(TenantApi.body(me)).doesNotContain("inProgressAttemptId");
        assertThat(TenantApi.<String>json(me, "$.attempts[0].state")).isEqualTo("GRADED");
        assertThat(TenantApi.<Number>json(me, "$.bestGrade").doubleValue()).isCloseTo(6.6666667, within(1e-6));
        assertThat(state(id)).isEqualTo("GRADED");
    }

    /** Un intento en curso sembrado por SQL (sin preguntas), real o de vista previa. */
    private String openAttempt(UUID userId, boolean preview) {
        UUID id = UUID.randomUUID();
        tenantSql(j -> j.update("""
                INSERT INTO quiz_attempt(id, tenant_id, item_id, course_id, user_id, number, state, preview, started_at)
                VALUES (?, ?, ?::uuid, ?::uuid, ?, 1, 'IN_PROGRESS', ?, now())""", id, t.tenantId(), quizId, courseId, userId, preview));
        return id.toString();
    }

    @Test
    void previewAndRealAttemptsNeverResumeIntoEachOther() {
        // una vista previa olvidada (de cuando la persona era del personal) se envía y no cuenta: empieza un intento real
        String stalePreview = openAttempt(studentId, true);
        var started = start(student, null);
        assertThat(started).hasStatus(201);
        assertThat(TenantApi.<String>json(started, "$.attemptId")).isNotEqualTo(stalePreview);
        assertThat(state(stalePreview)).isEqualTo("GRADED");
        assertThat(events.stream(QuizAttemptSubmitted.class)).isEmpty();

        // un intento real en curso no se vuelve vista previa ni se toca desde ella
        String real = openAttempt(teacherId, false);
        var conflict = api.post(teacher, base() + "/preview", "{}");
        assertCode(conflict, 409, "CONFLICT");
        assertThat(TenantApi.<String>json(conflict, "$.attemptId")).isEqualTo(real);   // la pantalla ofrece abrirlo
        assertThat(state(real)).isEqualTo("IN_PROGRESS");
        // y desde ahí la persona lo envía ella misma: luego la vista previa funciona
        assertThat(api.post(teacher, base() + "/attempts/" + real + "/submit", "{}")).hasStatus(200);
        assertThat(api.post(teacher, base() + "/preview", "{}")).hasStatus(201);
    }

    // ------------------------------------------------------------------ versión

    @Test
    void editedQuestionAppliesToNewAttemptsOnly() {
        configure("{\"maxAttempts\":2}");
        String first = started(student);
        var edit = api.put(teacher, bank() + "/questions/" + trueFalse,
                "{\"type\":\"TRUE_FALSE\",\"name\":\"VF\",\"textMd\":\"Nuevo enunciado\",\"data\":{\"type\":\"trueFalse\",\"correct\":false}}");
        assertThat(edit).as(TenantApi.body(edit)).hasStatusOk();

        // el intento empezado conserva su foto: el enunciado y la clave de antes
        assertThat(TenantApi.<String>json(view(student, first), "$.questions[1].textMd")).isEqualTo("Enunciado de VF");
        assertThat(answer(student, first, 1, "{\"type\":\"bool\",\"value\":true}", 1)).hasStatus(204);
        assertThat(TenantApi.<Number>json(submit(student, first), "$.grade").doubleValue()).isCloseTo(3.3333333, within(1e-6));

        String second = started(student);
        assertThat(second).isNotEqualTo(first);
        assertThat(TenantApi.<String>json(view(student, second), "$.questions[1].textMd")).isEqualTo("Nuevo enunciado");
        assertThat(tenantQuery(Integer.class, "SELECT question_version FROM quiz_attempt_question WHERE attempt_id = ?::uuid AND position = 1", second))
                .isEqualTo(2);
        assertThat(answer(student, second, 1, "{\"type\":\"bool\",\"value\":true}", 1)).hasStatus(204);
        assertThat(TenantApi.<Number>json(submit(student, second), "$.grade").doubleValue()).isZero();
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/me"), "$.attempts[1].number")).isEqualTo(2);
    }
}
