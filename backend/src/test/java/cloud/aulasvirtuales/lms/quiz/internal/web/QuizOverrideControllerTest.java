package cloud.aulasvirtuales.lms.quiz.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Excepciones por estudiante ({@code course:update}): solo para estudiantes matriculados que quien llama ve. Paralelos A (la alumna
 * del soporte y profeA, docente restringida en modo SEPARATE) y B (alumnob1).
 */
class QuizOverrideControllerTest extends QuizFlowSupport {

    String quizId;
    UUID b1Id;
    String profeA;

    @BeforeEach
    void population() {
        quizId = newQuiz(courseId, "Parcial");
        b1Id = UUID.fromString(api.createUser(admin, "alumnob1"));
        enrol(courseId, b1Id, "student");
        UUID profeAId = UUID.fromString(api.createUser(admin, "profea"));
        enrol(courseId, profeAId, "teacher");
        profeA = api.login("profea", "ClaveUser123");
        String groupA = group("A");
        String groupB = group("B");
        add(groupA, studentId, profeAId);
        add(groupB, b1Id);
    }

    private String course() { return "/api/tenant/courses/" + courseId; }

    private String group(String name) {
        var r = api.post(admin, course() + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private void add(String group, UUID... userIds) {
        String ids = String.join("\",\"", java.util.Arrays.stream(userIds).map(UUID::toString).toList());
        assertThat(api.post(admin, course() + "/groups/" + group + "/members", "{\"userIds\":[\"" + ids + "\"]}")).hasStatusOk();
    }

    private void separate() {
        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
    }

    private String overrides() { return quiz(quizId) + "/overrides"; }

    private String override(UUID userId) { return overrides() + "/" + userId; }

    @Test
    void putReadListAndDelete() {
        var r = api.put(teacher, override(studentId), """
                {"closeAt":"2026-12-05T13:00:00Z","timeLimitMinutes":90,"maxAttempts":2}""");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.userId")).isEqualTo(studentId.toString());
        assertThat(TenantApi.<Object>json(r, "$.openAt")).isNull();
        assertThat(TenantApi.<String>json(r, "$.closeAt")).isEqualTo("2026-12-05T13:00:00Z");
        assertThat(TenantApi.<Integer>json(r, "$.timeLimitMinutes")).isEqualTo(90);
        assertThat(TenantApi.<Integer>json(r, "$.maxAttempts")).isEqualTo(2);

        // reemplaza entera: lo no enviado vuelve a heredarse
        assertThat(api.put(teacher, override(studentId), "{\"maxAttempts\":3}")).hasStatusOk();
        var one = api.get(teacher, override(studentId));
        assertThat(one).hasStatusOk();
        assertThat(TenantApi.<Object>json(one, "$.closeAt")).isNull();
        assertThat(TenantApi.<Integer>json(one, "$.maxAttempts")).isEqualTo(3);

        assertThat(api.put(teacher, override(b1Id), "{\"openAt\":\"2026-11-01T13:00:00Z\"}")).hasStatusOk();
        var all = api.get(teacher, overrides());
        assertThat(all).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(all, "$[*].userId")).containsExactlyInAnyOrder(studentId.toString(), b1Id.toString());
        assertThat(TenantApi.<List<String>>json(all, "$[*].displayName")).allSatisfy(n -> assertThat(n).isNotBlank());

        assertThat(api.delete(teacher, override(studentId))).hasStatus(204);
        assertThat(api.get(teacher, override(studentId))).hasStatus(404);
        assertThat(api.delete(teacher, override(studentId))).hasStatus(404);
        assertThat(TenantApi.<List<String>>json(api.get(teacher, overrides()), "$[*].userId")).containsExactly(b1Id.toString());
    }

    @Test
    void aRestrictedTeacherDoesNotSeePeopleOfAnotherGroup() {
        assertThat(api.put(teacher, override(b1Id), "{\"maxAttempts\":2}")).hasStatusOk();
        separate();
        assertThat(api.put(profeA, override(studentId), "{\"maxAttempts\":2}")).hasStatusOk();
        var other = api.put(profeA, override(b1Id), "{\"maxAttempts\":3}");
        assertThat(other).hasStatus(404);
        var missing = api.put(profeA, override(UUID.randomUUID()), "{\"maxAttempts\":3}");
        assertThat(missing).hasStatus(404);
        assertThat(TenantApi.<String>json(other, "$.code")).isEqualTo(TenantApi.<String>json(missing, "$.code"));
        assertThat(api.get(profeA, override(b1Id))).hasStatus(404);
        assertThat(api.delete(profeA, override(b1Id))).hasStatus(404);
        assertThat(TenantApi.<List<String>>json(api.get(profeA, overrides()), "$[*].userId")).containsExactly(studentId.toString());
        // la de b1 sigue ahí para quien sí la ve
        assertThat(TenantApi.<Integer>json(api.get(teacher, override(b1Id)), "$.maxAttempts")).isEqualTo(2);
    }

    @Test
    void onlyEnrolledStudents() {
        assertThat(api.put(teacher, override(teacherId), "{\"maxAttempts\":2}")).hasStatus(404);
        UUID outsiderId = tenantQuery(UUID.class, "SELECT id FROM app_user WHERE username = 'visita'");
        assertThat(api.put(teacher, override(outsiderId), "{\"maxAttempts\":2}")).hasStatus(404);
    }

    @Test
    void overridesAreValidated() {
        assertInvalid(api.put(teacher, override(studentId), "{}"), "override", "empty");
        assertInvalid(api.put(teacher, override(studentId), "{\"maxAttempts\":0}"), "maxAttempts", "range");
        assertInvalid(api.put(teacher, override(studentId), "{\"maxAttempts\":11}"), "maxAttempts", "range");
        assertInvalid(api.put(teacher, override(studentId), "{\"timeLimitMinutes\":601}"), "timeLimitMinutes", "range");
        assertInvalid(api.put(teacher, override(studentId), "{\"closeAt\":\"ayer\"}"), "closeAt", "invalid");
        assertInvalid(api.put(teacher, override(studentId), "{\"openAt\":\"2026-12-02T13:00:00Z\",\"closeAt\":\"2026-12-01T13:00:00Z\"}"),
                "closeAt", "beforeOpen");
        // contra las fechas del cuestionario que hereda
        assertThat(api.patch(teacher, quiz(quizId), "{\"closeAt\":\"2026-12-01T13:00:00Z\"}")).hasStatusOk();
        assertInvalid(api.put(teacher, override(studentId), "{\"openAt\":\"2026-12-02T13:00:00Z\"}"), "closeAt", "beforeOpen");
    }

    @Test
    void permissionsAndReadOnly() {
        assertThat(api.put(student, override(studentId), "{\"maxAttempts\":2}")).hasStatus(403);
        assertThat(api.get(student, overrides())).hasStatus(403);
        assertThat(api.put(teacher, quiz(UUID.randomUUID().toString()) + "/overrides/" + studentId, "{\"maxAttempts\":2}")).hasStatus(404);
        assertThat(api.put(teacher, override(studentId), "{\"maxAttempts\":2}")).hasStatusOk();
        closeCoursePeriod();
        assertThat(api.put(teacher, override(studentId), "{\"maxAttempts\":3}")).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
        assertThat(api.delete(teacher, override(studentId))).hasStatus(409);
        assertThat(api.get(teacher, override(studentId))).hasStatusOk();
    }
}
