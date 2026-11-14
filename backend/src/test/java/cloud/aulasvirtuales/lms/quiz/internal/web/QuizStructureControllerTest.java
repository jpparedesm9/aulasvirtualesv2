package cloud.aulasvirtuales.lms.quiz.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Estructura del cuestionario: casillas fijas y al azar, puntajes, páginas, avisos de categorías cortas y bloqueo por intentos. */
class QuizStructureControllerTest extends QuizFlowSupport {

    String quizId;
    String unit;

    @BeforeEach
    void quiz() {
        quizId = newQuiz(courseId, "Parcial");
        unit = newCategory(courseId, "Unidad 1");
    }

    private String structure() { return quiz(quizId) + "/structure"; }

    private MvcTestResult put(String token, String json) { return api.put(token, structure(), json); }

    private static String fixed(String questionId, Object points, int page) {
        return "{\"questionId\":\"%s\",\"points\":%s,\"page\":%d}".formatted(questionId, points, page);
    }

    private static String random(String categoryId, Object points, int page) {
        return "{\"randomCategoryId\":\"%s\",\"points\":%s,\"page\":%d}".formatted(categoryId, points, page);
    }

    private static String list(String... slots) { return "[" + String.join(",", slots) + "]"; }

    @Test
    void fixedAndRandomSlots() {
        String vf = newQuestion(courseId, "TRUE_FALSE", "VF", null);
        String intro = newQuestion(courseId, "DESCRIPTION", "Intro", null);
        newQuestion(courseId, "TRUE_FALSE", "A1", unit);
        newQuestion(courseId, "TRUE_FALSE", "A2", unit);

        var r = put(teacher, list(fixed(intro, 0, 1), fixed(vf, 2.5, 1), random(unit, 1.25, 2), random(unit, 1.25, 2)));
        assertThat(r).hasStatusOk();
        var g = api.get(teacher, structure());
        assertThat(g).hasStatusOk();
        assertThat(TenantApi.<List<Integer>>json(g, "$.slots[*].position")).containsExactly(0, 1, 2, 3);
        assertThat(TenantApi.<List<Integer>>json(g, "$.slots[*].page")).containsExactly(1, 1, 2, 2);
        assertThat(TenantApi.<List<String>>json(g, "$.slots[*].questionId")).containsExactly(intro, vf, null, null);
        assertThat(TenantApi.<List<String>>json(g, "$.slots[*].questionName")).containsExactly("Intro", "VF", null, null);
        assertThat(TenantApi.<List<String>>json(g, "$.slots[*].questionType")).containsExactly("DESCRIPTION", "TRUE_FALSE", null, null);
        assertThat(TenantApi.<List<String>>json(g, "$.slots[*].randomCategoryId")).containsExactly(null, null, unit, unit);
        assertThat(TenantApi.<List<String>>json(g, "$.slots[*].categoryName")).containsExactly(null, null, "Unidad 1", "Unidad 1");
        assertThat(TenantApi.<List<Number>>json(g, "$.slots[*].points").stream().map(Number::doubleValue).toList())
                .containsExactly(0.0, 2.5, 1.25, 1.25);
        assertThat(TenantApi.<Number>json(g, "$.totalPoints").doubleValue()).isEqualTo(5.0);
        assertThat(TenantApi.<List<Object>>json(g, "$.shortCategories")).isEmpty();
        assertThat(TenantApi.<Boolean>json(g, "$.structureLocked")).isFalse();

        // reemplaza la lista entera; sin puntaje, la fija toma el de la pregunta (1) y la de azar 1
        assertThat(put(teacher, list("{\"questionId\":\"" + vf + "\"}", "{\"randomCategoryId\":\"" + unit + "\"}"))).hasStatusOk();
        g = api.get(teacher, structure());
        assertThat(TenantApi.<List<Number>>json(g, "$.slots[*].points").stream().map(Number::doubleValue).toList()).containsExactly(1.0, 1.0);
        assertThat(TenantApi.<List<Integer>>json(g, "$.slots[*].page")).containsExactly(1, 1);
        assertThat(put(teacher, "[]")).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(api.get(teacher, structure()), "$.slots")).isEmpty();
    }

    @Test
    void shortCategories() {
        String a1 = newQuestion(courseId, "TRUE_FALSE", "A1", unit);
        newQuestion(courseId, "TRUE_FALSE", "A2", unit);
        newQuestion(courseId, "DESCRIPTION", "A3 texto", unit);          // no la puede sacar el azar
        String gone = newQuestion(courseId, "TRUE_FALSE", "A4", unit);
        assertThat(api.delete(teacher, bank() + "/questions/" + gone)).hasStatusOk();   // sin uso: se borra
        String other = newCategory(courseId, "Unidad 2");

        // la fija A1 también es de la unidad: el azar no la repite en el mismo intento
        var r = put(teacher, list(fixed(a1, 1, 1), random(unit, 1, 1), random(unit, 1, 1), random(other, 1, 1)));
        assertThat(r).hasStatusOk();
        List<Map<String, Object>> shortOnes = TenantApi.json(api.get(teacher, structure()), "$.shortCategories");
        assertThat(shortOnes).containsExactlyInAnyOrder(
                Map.of("categoryId", unit, "name", "Unidad 1", "needed", 2, "available", 1),
                Map.of("categoryId", other, "name", "Unidad 2", "needed", 1, "available", 0));

        newQuestion(courseId, "TRUE_FALSE", "A5", unit);
        shortOnes = TenantApi.json(api.get(teacher, structure()), "$.shortCategories");
        assertThat(shortOnes).containsExactly(Map.of("categoryId", other, "name", "Unidad 2", "needed", 1, "available", 0));
    }

    @Test
    void lockedAfterARealAttempt() {
        String vf = newQuestion(courseId, "TRUE_FALSE", "VF", null);
        assertThat(put(teacher, list(fixed(vf, 1, 1)))).hasStatusOk();
        attempt(UUID.fromString(quizId), courseId, 1, false);
        var r = put(teacher, list(fixed(vf, 2, 1)));
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUIZ_STRUCTURE_LOCKED");
        assertThat(TenantApi.<Boolean>json(api.get(teacher, structure()), "$.structureLocked")).isTrue();
        assertThat(TenantApi.<List<Number>>json(api.get(teacher, structure()), "$.slots[*].points").getFirst().doubleValue()).isEqualTo(1.0);
    }

    @Test
    void previewAttemptsDoNotLock() {
        String vf = newQuestion(courseId, "TRUE_FALSE", "VF", null);
        assertThat(put(teacher, list(fixed(vf, 1, 1)))).hasStatusOk();
        attempt(UUID.fromString(quizId), courseId, 1, true);
        assertThat(put(teacher, list(fixed(vf, 3, 1)))).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.get(teacher, structure()), "$.structureLocked")).isFalse();
    }

    @Test
    void questionFromAnotherCourseIsRefused() {
        String other = course("OTRO", "Otro curso");
        enrol(other, teacherId, "teacher");
        String foreign = newQuestion(other, "TRUE_FALSE", "Ajena", null);
        String foreignCategory = newCategory(other, "Ajena");
        assertInvalid(put(teacher, list(fixed(foreign, 1, 1))), "slots[0].questionId", "invalid");
        assertInvalid(put(teacher, list(random(foreignCategory, 1, 1))), "slots[0].randomCategoryId", "invalid");
        assertInvalid(put(teacher, list(fixed(UUID.randomUUID().toString(), 1, 1))), "slots[0].questionId", "invalid");

        // una archivada tampoco se puede poner (sí sigue en el cuestionario que ya la tenía)
        String used = newQuestion(courseId, "TRUE_FALSE", "Usada", null);
        assertThat(put(teacher, list(fixed(used, 1, 1)))).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.delete(teacher, bank() + "/questions/" + used), "$.archived")).isTrue();
        assertThat(TenantApi.<List<Boolean>>json(api.get(teacher, structure()), "$.slots[*].archived")).containsExactly(true);
        String second = newQuiz(courseId, "Otro");
        assertInvalid(api.put(teacher, quiz(second) + "/structure", list(fixed(used, 1, 1))), "slots[0].questionId", "invalid");
    }

    @Test
    void archivedQuestionAlreadyInTheQuizCanBeResent() {
        String used = newQuestion(courseId, "TRUE_FALSE", "Usada", null);
        String vf = newQuestion(courseId, "TRUE_FALSE", "VF", null);
        String unused = newQuestion(courseId, "TRUE_FALSE", "Archivada sin estar", null);
        assertThat(put(teacher, list(fixed(used, 1, 1), fixed(vf, 1, 1)))).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.delete(teacher, bank() + "/questions/" + used), "$.archived")).isTrue();
        // archivada en el banco por otro cuestionario: aquí no está y no se puede añadir
        String other = newQuiz(courseId, "Otro");
        assertThat(api.put(teacher, quiz(other) + "/structure", list(fixed(unused, 1, 1)))).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.delete(teacher, bank() + "/questions/" + unused), "$.archived")).isTrue();

        // la misma estructura con otro puntaje: la archivada que ya estaba se acepta
        var r = put(teacher, list(fixed(used, 2, 1), fixed(vf, 1, 2)));
        assertThat(r).hasStatusOk();
        var g = api.get(teacher, structure());
        assertThat(TenantApi.<List<Boolean>>json(g, "$.slots[*].archived")).containsExactly(true, false);
        assertThat(TenantApi.<List<Number>>json(g, "$.slots[*].points").stream().map(Number::doubleValue).toList()).containsExactly(2.0, 1.0);

        // otra archivada que no estaba en este cuestionario: rechazada
        assertInvalid(put(teacher, list(fixed(used, 2, 1), fixed(unused, 1, 1))), "slots[1].questionId", "invalid");
    }

    @Test
    void slotsAreValidated() {
        String vf = newQuestion(courseId, "TRUE_FALSE", "VF", null);
        String intro = newQuestion(courseId, "DESCRIPTION", "Intro", null);
        assertInvalid(put(teacher, list(fixed(vf, 0, 1))), "slots[0].points", "range");
        assertInvalid(put(teacher, list(fixed(vf, 100.01, 1))), "slots[0].points", "range");
        assertInvalid(put(teacher, list(fixed(vf, 1.005, 1))), "slots[0].points", "range");
        assertInvalid(put(teacher, list(fixed(intro, 1, 1))), "slots[0].points", "range");
        assertInvalid(put(teacher, list(random(unit, 0, 1))), "slots[0].points", "range");
        assertInvalid(put(teacher, list("{\"points\":1}")), "slots[0].source", "required");
        assertInvalid(put(teacher, list("{\"questionId\":\"%s\",\"randomCategoryId\":\"%s\"}".formatted(vf, unit))), "slots[0].source", "invalid");
        assertInvalid(put(teacher, list(fixed(vf, 1, 1), fixed(vf, 1, 1))), "slots[1].questionId", "duplicate");
        assertInvalid(put(teacher, list(fixed(vf, 1, 2))), "slots[0].page", "order");
        assertInvalid(put(teacher, list(fixed(vf, 1, 1), random(unit, 1, 3))), "slots[1].page", "order");
        assertInvalid(put(teacher, list(fixed(vf, 1, 1), random(unit, 1, 2), random(unit, 1, 1))), "slots[2].page", "order");
        assertInvalid(put(teacher, "{\"slots\":[]}"), "slots", "invalid");
        String tooMany = IntStream.range(0, 201).mapToObj(i -> random(unit, 1, 1)).collect(Collectors.joining(",", "[", "]"));
        assertInvalid(put(teacher, tooMany), "slots", "tooMany");
        String full = IntStream.range(0, 200).mapToObj(i -> random(unit, 1, 1)).collect(Collectors.joining(",", "[", "]"));
        assertThat(put(teacher, full)).hasStatusOk();
    }

    @Test
    void permissionsAndReadOnly() {
        String vf = newQuestion(courseId, "TRUE_FALSE", "VF", null);
        assertThat(put(student, list(fixed(vf, 1, 1)))).hasStatus(403);
        assertThat(api.get(student, structure())).hasStatus(404);
        assertThat(api.get(outsider, structure())).hasStatus(404);
        assertThat(api.put(teacher, quiz(UUID.randomUUID().toString()) + "/structure", "[]")).hasStatus(404);
        closeCoursePeriod();
        assertThat(put(teacher, list(fixed(vf, 1, 1)))).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
        assertThat(api.get(teacher, structure())).hasStatusOk();
    }
}
