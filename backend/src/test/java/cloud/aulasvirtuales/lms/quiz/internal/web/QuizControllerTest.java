package cloud.aulasvirtuales.lms.quiz.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Crear y configurar el cuestionario: valores por defecto, validación, permisos, bloqueo de la estructura y borrado del ítem. */
class QuizControllerTest extends QuizFlowSupport {

    private String item(String itemId) { return "/api/tenant/items/" + itemId; }

    private String status(String itemId) {
        return tenantQuery(String.class, "SELECT status FROM course_item WHERE id = ?::uuid", itemId);
    }

    private String block(String itemId) {
        return tenantQuery(String.class, "SELECT block FROM course_item WHERE id = ?::uuid", itemId);
    }

    private int count(String sql, Object... args) { return tenantQuery(Integer.class, sql, args); }

    // ------------------------------------------------------------------ crear

    @Test
    void creatingLeavesTheItemAsADraftInAssessmentWithTheDefaults() {
        String id = newQuiz(courseId, "Prueba 1");
        assertThat(status(id)).isEqualTo("DRAFT");
        assertThat(block(id)).isEqualTo("ASSESSMENT");

        var r = api.get(teacher, quiz(id));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.title")).isEqualTo("Prueba 1");
        assertThat(TenantApi.<Object>json(r, "$.openAt")).isNull();
        assertThat(TenantApi.<Object>json(r, "$.closeAt")).isNull();
        assertThat(TenantApi.<Object>json(r, "$.timeLimitMinutes")).isNull();
        assertThat(TenantApi.<Integer>json(r, "$.maxAttempts")).isEqualTo(1);
        assertThat(TenantApi.<String>json(r, "$.gradeMethod")).isEqualTo("HIGHEST");
        assertThat(TenantApi.<Number>json(r, "$.maxPoints").doubleValue()).isEqualTo(10.0);
        assertThat(TenantApi.<Object>json(r, "$.password")).isNull();
        assertThat(TenantApi.<Boolean>json(r, "$.shuffleQuestions")).isFalse();
        assertThat(TenantApi.<Boolean>json(r, "$.shuffleOptions")).isFalse();
        assertThat(TenantApi.<String>json(r, "$.paging")).isEqualTo("ALL");
        assertThat(TenantApi.<Map<String, Boolean>>json(r, "$.review.afterAttempt"))
                .isEqualTo(Map.of("marks", true, "correctness", false, "rightAnswer", false, "feedback", false));
        assertThat(TenantApi.<Map<String, Boolean>>json(r, "$.review.afterClose"))
                .isEqualTo(Map.of("marks", true, "correctness", true, "rightAnswer", true, "feedback", true));
        assertThat(TenantApi.<Boolean>json(r, "$.structureLocked")).isFalse();
        assertThat(TenantApi.<Integer>json(r, "$.attemptsCount")).isZero();
        assertThat(TenantApi.<Boolean>json(r, "$.canEdit")).isTrue();
    }

    @Test
    void theBlockCanBeChosen() {
        var r = api.post(teacher, quizzes(courseId) + "/sections/" + section(courseId), "{\"title\":\"Q\",\"block\":\"ACTIVITIES\"}");
        assertThat(r).hasStatus(201);
        assertThat(block(TenantApi.json(r, "$.itemId"))).isEqualTo("ACTIVITIES");
    }

    @Test
    void creatingValidatesTitleAndSection() {
        String s = section(courseId);
        assertInvalid(api.post(teacher, quizzes(courseId) + "/sections/" + s, "{\"title\":\"  \"}"), "title", "length");
        assertInvalid(api.post(teacher, quizzes(courseId) + "/sections/" + s, "{\"title\":\"" + "x".repeat(256) + "\"}"), "title", "length");
        String other = course("OTRO", "Otro curso");
        enrol(other, teacherId, "teacher");
        assertThat(api.post(teacher, quizzes(courseId) + "/sections/" + section(other), "{\"title\":\"Q\"}")).hasStatus(404);
    }

    @Test
    void onlyEditorsCreate() {
        String s = section(courseId);
        assertThat(api.post(student, quizzes(courseId) + "/sections/" + s, "{\"title\":\"Q\"}")).hasStatus(403);
        assertThat(api.post(outsider, quizzes(courseId) + "/sections/" + s, "{\"title\":\"Q\"}")).hasStatus(403);
    }

    // ------------------------------------------------------------------ leer

    @Test
    void theConfigurationIsForStaffOnly() {
        String id = newQuiz(courseId, "Q");
        assertThat(api.get(student, quiz(id))).hasStatus(404);
        assertThat(api.get(outsider, quiz(id))).hasStatus(404);
        assertThat(api.get(admin, quiz(id))).hasStatusOk();
        assertThat(api.get(teacher, quiz(UUID.randomUUID().toString()))).hasStatus(404);
        String other = course("OTRO", "Otro curso");
        assertThat(api.get(admin, quizzes(other) + "/" + id)).hasStatus(404);        // el ítem es de otro curso
    }

    @Test
    void aGraderWithoutCourseUpdateReadsButCannotEdit() {
        UUID assistantId = UUID.fromString(api.createUser(admin, "ayudante"));
        enrol(courseId, assistantId, "assistant");
        String assistant = api.login("ayudante", "ClaveUser123");
        String id = newQuiz(courseId, "Q");
        var r = api.get(assistant, quiz(id));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.canEdit")).isFalse();
        assertThat(api.patch(assistant, quiz(id), "{\"maxAttempts\":2}")).hasStatus(403);
    }

    // ------------------------------------------------------------------ editar

    @Test
    void patchChangesOnlyWhatItSends() {
        String id = newQuiz(courseId, "Q");
        var r = api.patch(teacher, quiz(id), """
                {"title":"Parcial 1","openAt":"2026-12-01T13:00:00Z","closeAt":"2026-12-02T13:00:00Z","timeLimitMinutes":45,
                 "maxAttempts":3,"gradeMethod":"AVERAGE","maxPoints":20.5,"password":"  clave  ","shuffleQuestions":true,
                 "shuffleOptions":true,"paging":"EACH",
                 "review":{"afterAttempt":{"marks":false,"correctness":false,"rightAnswer":false,"feedback":true},
                           "afterClose":{"marks":true,"correctness":true,"rightAnswer":false,"feedback":true}}}""");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.title")).isEqualTo("Parcial 1");
        assertThat(TenantApi.<String>json(r, "$.openAt")).isEqualTo("2026-12-01T13:00:00Z");
        assertThat(TenantApi.<String>json(r, "$.closeAt")).isEqualTo("2026-12-02T13:00:00Z");
        assertThat(TenantApi.<Integer>json(r, "$.timeLimitMinutes")).isEqualTo(45);
        assertThat(TenantApi.<Integer>json(r, "$.maxAttempts")).isEqualTo(3);
        assertThat(TenantApi.<String>json(r, "$.gradeMethod")).isEqualTo("AVERAGE");
        assertThat(TenantApi.<Number>json(r, "$.maxPoints").doubleValue()).isEqualTo(20.5);
        assertThat(TenantApi.<String>json(r, "$.password")).isEqualTo("clave");
        assertThat(TenantApi.<Boolean>json(r, "$.shuffleQuestions")).isTrue();
        assertThat(TenantApi.<String>json(r, "$.paging")).isEqualTo("EACH");
        assertThat(TenantApi.<Boolean>json(r, "$.review.afterAttempt.feedback")).isTrue();
        assertThat(TenantApi.<Boolean>json(r, "$.review.afterAttempt.marks")).isFalse();

        // lo que no se manda no cambia; null quita el valor (intentos ilimitados, sin tiempo, sin clave)
        var again = api.patch(teacher, quiz(id), "{\"maxAttempts\":null,\"timeLimitMinutes\":null,\"password\":\"\"}");
        assertThat(again).hasStatusOk();
        assertThat(TenantApi.<Object>json(again, "$.maxAttempts")).isNull();
        assertThat(TenantApi.<Object>json(again, "$.timeLimitMinutes")).isNull();
        assertThat(TenantApi.<Object>json(again, "$.password")).isNull();
        assertThat(TenantApi.<String>json(again, "$.title")).isEqualTo("Parcial 1");
        assertThat(TenantApi.<String>json(again, "$.closeAt")).isEqualTo("2026-12-02T13:00:00Z");
        assertThat(TenantApi.<String>json(again, "$.gradeMethod")).isEqualTo("AVERAGE");
        assertThat(TenantApi.<Boolean>json(again, "$.review.afterAttempt.feedback")).isTrue();
        assertThat(TenantApi.<String>json(api.get(teacher, quiz(id)), "$.title")).isEqualTo("Parcial 1");
    }

    @Test
    void patchValidatesEveryField() {
        String id = newQuiz(courseId, "Q");
        assertInvalid(api.patch(teacher, quiz(id), "{\"maxAttempts\":0}"), "maxAttempts", "range");
        assertInvalid(api.patch(teacher, quiz(id), "{\"maxAttempts\":11}"), "maxAttempts", "range");
        assertInvalid(api.patch(teacher, quiz(id), "{\"maxAttempts\":\"dos\"}"), "maxAttempts", "invalid");
        assertInvalid(api.patch(teacher, quiz(id), "{\"timeLimitMinutes\":0}"), "timeLimitMinutes", "range");
        assertInvalid(api.patch(teacher, quiz(id), "{\"timeLimitMinutes\":601}"), "timeLimitMinutes", "range");
        assertInvalid(api.patch(teacher, quiz(id), "{\"maxPoints\":0}"), "maxPoints", "range");
        assertInvalid(api.patch(teacher, quiz(id), "{\"maxPoints\":1000.01}"), "maxPoints", "range");
        assertInvalid(api.patch(teacher, quiz(id), "{\"maxPoints\":1.005}"), "maxPoints", "range");
        assertInvalid(api.patch(teacher, quiz(id), "{\"maxPoints\":null}"), "maxPoints", "required");
        assertInvalid(api.patch(teacher, quiz(id), "{\"password\":\"" + "x".repeat(51) + "\"}"), "password", "length");
        assertInvalid(api.patch(teacher, quiz(id), "{\"gradeMethod\":\"MEDIAN\"}"), "gradeMethod", "invalid");
        assertInvalid(api.patch(teacher, quiz(id), "{\"paging\":\"SOME\"}"), "paging", "invalid");
        assertInvalid(api.patch(teacher, quiz(id), "{\"shuffleOptions\":null}"), "shuffleOptions", "required");
        assertInvalid(api.patch(teacher, quiz(id), "{\"openAt\":\"mañana\"}"), "openAt", "invalid");
        assertInvalid(api.patch(teacher, quiz(id), "{\"title\":\"\"}"), "title", "length");
        assertInvalid(api.patch(teacher, quiz(id), "{\"review\":{\"afterAttempt\":{\"marks\":true}}}"), "review", "invalid");
        // varios errores a la vez, sin escribir nada
        var many = api.patch(teacher, quiz(id), "{\"maxAttempts\":0,\"paging\":\"X\",\"title\":\"Nuevo\"}");
        assertInvalid(many, "maxAttempts", "range");
        assertInvalid(many, "paging", "invalid");
        assertThat(TenantApi.<String>json(api.get(teacher, quiz(id)), "$.title")).isEqualTo("Q");
        assertThat(TenantApi.<Integer>json(api.get(teacher, quiz(id)), "$.maxAttempts")).isEqualTo(1);
    }

    @Test
    void marksOnlyAfterCloseRequiresCloseDate() {
        String id = newQuiz(courseId, "Q");
        String hideMarks = """
                {"afterAttempt":{"marks":false,"correctness":false,"rightAnswer":false,"feedback":false},
                 "afterClose":{"marks":true,"correctness":true,"rightAnswer":true,"feedback":true}}""";
        assertInvalid(api.patch(teacher, quiz(id), "{\"review\":" + hideMarks + "}"), "review", "needsCloseDate");
        assertThat(api.patch(teacher, quiz(id), "{\"closeAt\":\"2026-12-02T13:00:00Z\",\"review\":" + hideMarks + "}")).hasStatusOk();
        // quitar después el cierre tampoco se puede mientras la nota espere al cierre
        assertInvalid(api.patch(teacher, quiz(id), "{\"closeAt\":null}"), "review", "needsCloseDate");
        // la nota se ve, a más tardar, al cierre
        assertInvalid(api.patch(teacher, quiz(id), """
                {"review":{"afterAttempt":{"marks":true,"correctness":false,"rightAnswer":false,"feedback":false},
                 "afterClose":{"marks":false,"correctness":true,"rightAnswer":true,"feedback":true}}}"""), "review", "marksAfterClose");
    }

    @Test
    void openAfterCloseIsRefused() {
        String id = newQuiz(courseId, "Q");
        assertInvalid(api.patch(teacher, quiz(id), "{\"openAt\":\"2026-12-02T13:00:00Z\",\"closeAt\":\"2026-12-01T13:00:00Z\"}"),
                "closeAt", "beforeOpen");
        assertInvalid(api.patch(teacher, quiz(id), "{\"openAt\":\"2026-12-02T13:00:00Z\",\"closeAt\":\"2026-12-02T13:00:00Z\"}"),
                "closeAt", "beforeOpen");
        assertThat(api.patch(teacher, quiz(id), "{\"closeAt\":\"2026-12-01T13:00:00Z\"}")).hasStatusOk();
        // contra el valor ya guardado
        assertInvalid(api.patch(teacher, quiz(id), "{\"openAt\":\"2026-12-03T13:00:00Z\"}"), "closeAt", "beforeOpen");
    }

    @Test
    void aReadOnlyCourseCannotBeConfigured() {
        String id = newQuiz(courseId, "Q");
        String s = section(courseId);
        closeCoursePeriod();
        assertThat(api.patch(teacher, quiz(id), "{\"maxAttempts\":2}")).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
        assertThat(api.post(teacher, quizzes(courseId) + "/sections/" + s, "{\"title\":\"Q\"}")).hasStatus(409);
        assertThat(api.get(teacher, quiz(id))).hasStatusOk();
    }

    @Test
    void attemptsLockTheStructureButPreviewsDoNot() {
        String id = newQuiz(courseId, "Q");
        attempt(UUID.fromString(id), courseId, 1, true);
        var r = api.get(teacher, quiz(id));
        assertThat(TenantApi.<Boolean>json(r, "$.structureLocked")).isFalse();
        assertThat(TenantApi.<Integer>json(r, "$.attemptsCount")).isZero();
        attempt(UUID.fromString(id), courseId, 1, false);
        r = api.get(teacher, quiz(id));
        assertThat(TenantApi.<Boolean>json(r, "$.structureLocked")).isTrue();
        assertThat(TenantApi.<Integer>json(r, "$.attemptsCount")).isEqualTo(1);
        // la configuración sigue editable
        assertThat(api.patch(teacher, quiz(id), "{\"maxPoints\":5,\"maxAttempts\":2}")).hasStatusOk();
    }

    // ------------------------------------------------------------------ borrar el ítem

    @Test
    void deletingTheItemRemovesConfigAndAttemptsButNotTheQuestions() {
        String id = newQuiz(courseId, "Q");
        String question = newQuestion(courseId, "TRUE_FALSE", "VF", null);
        slot(UUID.fromString(id), question, 0);
        tenantSql(j -> j.update("INSERT INTO quiz_override(id, tenant_id, item_id, user_id, max_attempts) VALUES (?, ?, ?::uuid, ?, 2)",
                UUID.randomUUID(), t.tenantId(), id, studentId));
        UUID attempt = attempt(UUID.fromString(id), courseId, 1, false);

        // una imagen solo de la foto del intento y otra que también usa una pregunta del banco
        String onlyAttempt = uploadImage("solo del intento");
        String shared = uploadImage("compartida");
        tenantSql(j -> j.update("""
                UPDATE quiz_question SET images = jsonb_build_array(?::text) WHERE id = ?::uuid""", shared, question));
        tenantSql(j -> j.update("""
                INSERT INTO quiz_attempt_question(id, tenant_id, attempt_id, position, question_id, question_version, snapshot, points_max)
                VALUES (?, ?, ?, 0, ?::uuid, 1, jsonb_build_object('images', jsonb_build_array(?::text, ?::text)), 1)""",
                UUID.randomUUID(), t.tenantId(), attempt, question, onlyAttempt, shared));

        assertThat(api.delete(teacher, item(id))).hasStatus(204);

        assertThat(count("SELECT count(*) FROM quiz_activity WHERE item_id = ?::uuid", id)).isZero();
        assertThat(count("SELECT count(*) FROM quiz_slot WHERE item_id = ?::uuid", id)).isZero();
        assertThat(count("SELECT count(*) FROM quiz_override WHERE item_id = ?::uuid", id)).isZero();
        assertThat(count("SELECT count(*) FROM quiz_attempt WHERE item_id = ?::uuid", id)).isZero();
        assertThat(count("SELECT count(*) FROM quiz_attempt_question WHERE attempt_id = ?", attempt)).isZero();
        assertThat(count("SELECT count(*) FROM quiz_question WHERE id = ?::uuid", question)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM asset WHERE id = ?::uuid", onlyAttempt)).isZero();
        assertThat(count("SELECT count(*) FROM asset WHERE id = ?::uuid", shared)).isEqualTo(1);
        assertThat(api.get(teacher, quiz(id))).hasStatus(404);
    }

    private String uploadImage(String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        var r = api.post(teacher, bank() + "/images",
                "{\"filename\":\"figura.png\",\"contentType\":\"image/png\",\"sizeBytes\":%d}".formatted(bytes.length));
        assertThat(r).hasStatus(201);
        String assetId = TenantApi.json(r, "$.assetId");
        storage.put("t/" + t.tenantId() + "/prv/" + java.time.Year.now() + "/" + assetId, "image/png", bytes);
        assertThat(api.post(teacher, bank() + "/images/" + assetId + "/complete", "{}")).hasStatusOk();
        return assetId;
    }
}
