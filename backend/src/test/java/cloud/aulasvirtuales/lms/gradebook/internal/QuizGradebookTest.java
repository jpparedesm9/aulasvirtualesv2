package cloud.aulasvirtuales.lms.gradebook.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.gradebook.CourseGradebook;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook.OfficialGrade;
import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * El cuestionario en el calificador, con su fuente real (spec §9): su columna junto a la de una tarea; la columna con «nota después del
 * cierre» fuera de la nota oficial (que tampoco es definitiva) hasta el cierre general y dentro después, sin intervención; cerrar un
 * bloque rechazado por un ensayo por calificar o por una excepción con cierre futuro (no por un borrador con cierre futuro); un
 * cuestionario sin fecha que no bloquea y cuenta 0.
 */
class QuizGradebookTest extends QuizFlowSupport {

    static final String MARKS_AFTER_CLOSE = """
            {"afterAttempt":{"marks":false,"correctness":false,"rightAnswer":false,"feedback":false},
             "afterClose":{"marks":true,"correctness":true,"rightAnswer":true,"feedback":true}}""";

    @Autowired CourseGradebook gradebook;
    @Autowired PlatformTransactionManager txManager;

    @Test
    void theQuizColumnSitsBesideAnAssignment() {
        String task = assignment("Ensayo");
        String quiz = trueFalseQuiz("Parcial");
        take(quiz, true);

        MvcTestResult g = grid();
        assertThat(TenantApi.<List<String>>json(g, "$.columns[?(@.ref=='" + task + "')].kind")).containsExactly("ASSIGNMENT");
        assertThat(TenantApi.<List<String>>json(g, "$.columns[?(@.ref=='" + quiz + "')].kind")).containsExactly("QUIZ");
        assertThat(TenantApi.<List<Object>>json(g, "$.columns[?(@.ref=='" + quiz + "')].marksVisible")).containsExactly(true);
        assertThat(cell(g, quiz, "state")).isEqualTo("GRADED");
        assertThat(((Number) cell(g, quiz, "points")).doubleValue()).isEqualTo(10.0);
        assertThat(cell(g, task, "state")).isEqualTo("PENDING");
        assertThat(TenantApi.<List<String>>json(api.get(student, me()), "$.root.items[*].ref")).contains(task, quiz);
        // la estructura dice de qué tipo es cada actividad (el panel no la llama «Tarea»)
        MvcTestResult s = api.get(teacher, base() + "/gradebook/structure");
        assertThat(TenantApi.<List<String>>json(s, "$..items[?(@.activityItemId=='" + quiz + "')].kind")).containsExactly("QUIZ");
        assertThat(TenantApi.<List<String>>json(s, "$..items[?(@.activityItemId=='" + task + "')].kind")).containsExactly("ASSIGNMENT");
    }

    @Test
    void aHiddenMarksColumnStaysOutOfTheOfficialGradeAndKeepsItProvisionalUntilTheGeneralClose() {
        String task = assignment("Ensayo");
        gradeAssignment(task, 5);
        String quiz = trueFalseQuiz("Parcial");
        configure(quiz, "{\"closeAt\":\"%s\",\"review\":%s}".formatted(Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS),
                MARKS_AFTER_CLOSE));
        take(quiz, true);

        MvcTestResult before = grid();
        assertThat(TenantApi.<List<Object>>json(before, "$.columns[?(@.ref=='" + quiz + "')].marksVisible")).containsExactly(false);
        assertThat(row(before, "official.value")).isEqualTo(5.0);              // solo la tarea
        assertThat(row(before, "official.definitive")).isEqualTo(false);        // la columna oculta queda pendiente
        assertThat(row(before, "preview.value")).isEqualTo(7.5);               // el docente la ve: (5 + 10) / 20
        MvcTestResult mine = api.get(student, me());
        assertThat(TenantApi.<List<String>>json(mine, "$.root.items[*].ref")).containsExactly(task);
        assertThat(TenantApi.<Object>json(mine, "$.official.value")).isEqualTo(5.0);
        assertThat(TenantApi.<Object>json(mine, "$.official.definitive")).isEqualTo(false);
        OfficialGrade port = official();
        assertThat(port.ratio()).isEqualByComparingTo("0.5");
        assertThat(port.definitive()).isFalse();

        // llega el cierre general: la columna se ve sola y entra en la nota oficial, ya definitiva
        tenantSql(j -> j.update("UPDATE quiz_activity SET close_at = now() - interval '1 minute' WHERE item_id = ?::uuid", quiz));
        MvcTestResult after = grid();
        assertThat(TenantApi.<List<Object>>json(after, "$.columns[?(@.ref=='" + quiz + "')].marksVisible")).containsExactly(true);
        assertThat(row(after, "official.value")).isEqualTo(7.5);
        assertThat(row(after, "official.definitive")).isEqualTo(true);
        assertThat(TenantApi.<List<String>>json(api.get(student, me()), "$.root.items[*].ref")).containsExactly(task, quiz);
        assertThat(official().definitive()).isTrue();
    }

    @Test
    void closingABlockIsRefusedWithAnEssayToGradeOrAFutureException() {
        String block = block();
        String essay = question(courseId, "ESSAY", "Ensayo", "{\"type\":\"essay\"}", null);
        String quiz = newQuiz(courseId, "Con ensayo");
        structure(quiz, "[{\"questionId\":\"%s\",\"points\":4}]".formatted(essay));
        publish(quiz);
        String attempt = start(quiz);
        assertThat(api.put(student, quiz(quiz) + "/attempts/" + attempt + "/answers/0", "{\"response\":{\"type\":\"text\",\"value\":\"Mi ensayo\"},\"seq\":1}"))
                .hasStatus(204);
        assertThat(api.post(student, quiz(quiz) + "/attempts/" + attempt + "/submit", "{}")).hasStatusOk();
        configure(quiz, "{\"closeAt\":\"%s\"}".formatted(Instant.now().minus(1, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS)));

        MvcTestResult ungraded = close(block);
        assertThat(ungraded).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_UNGRADED_SUBMISSIONS");
        assertThat(TenantApi.<List<String>>json(ungraded, "$.ungraded[*].activityItemId")).containsExactly(quiz);

        // calificado el ensayo, una excepción con cierre futuro lo mantiene abierto para alguien
        tenantSql(j -> j.update("UPDATE quiz_attempt SET state = 'GRADED', raw_points = 3 WHERE id = ?::uuid", attempt));
        Instant until = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        assertThat(api.put(teacher, quiz(quiz) + "/overrides/" + studentId, "{\"closeAt\":\"%s\"}".formatted(until))).hasStatusOk();
        MvcTestResult open = close(block);
        assertThat(open).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_OPEN_ACTIVITIES");
        assertThat(TenantApi.<List<String>>json(open, "$.open[*].activityItemId")).containsExactly(quiz);
        assertThat(Instant.parse(TenantApi.<String>json(open, "$.open[0].until"))).isEqualTo(until);

        assertThat(api.delete(teacher, quiz(quiz) + "/overrides/" + studentId)).hasStatus(204);
        assertThat(close(block)).hasStatusOk();
    }

    @Test
    void anExemptCellOfAHiddenMarksQuizDoesNotKeepTheGradeProvisional() {
        String task = assignment("Ensayo");
        gradeAssignment(task, 5);
        String quiz = trueFalseQuiz("Parcial");
        configure(quiz, "{\"closeAt\":\"%s\",\"review\":%s}".formatted(Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS),
                MARKS_AFTER_CLOSE));
        assertThat(row(grid(), "official.definitive")).isEqualTo(false);      // la columna oculta queda pendiente

        assertThat(api.put(teacher, base() + "/gradebook/cells/exempt",
                "{\"activityItemId\":\"%s\",\"userId\":\"%s\",\"exempt\":true,\"reason\":\"Justificada\",\"version\":0}".formatted(quiz, studentId)))
                .hasStatusOk();
        MvcTestResult after = grid();
        assertThat(cell(after, quiz, "state")).isEqualTo("EXEMPT");
        assertThat(row(after, "official.value")).isEqualTo(5.0);
        assertThat(row(after, "official.definitive")).isEqualTo(true);         // exonerada: no queda nada por llegar
        assertThat(official().definitive()).isTrue();
    }

    @Test
    void anExceptionOfSomeoneNoLongerEnrolledDoesNotBlockClosingABlock() {
        String block = block();
        String quiz = trueFalseQuiz("Parcial");
        configure(quiz, "{\"closeAt\":\"%s\"}".formatted(Instant.now().minus(1, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS)));
        UUID gone = newStudent("beto");
        Instant until = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        assertThat(api.put(teacher, quiz(quiz) + "/overrides/" + gone, "{\"closeAt\":\"%s\"}".formatted(until))).hasStatusOk();
        assertThat(close(block)).hasStatus(409);                               // matriculado, su excepción lo mantiene abierto

        tenantSql(j -> j.update("DELETE FROM enrollment WHERE course_id = ?::uuid AND user_id = ?", courseId, gone));
        assertThat(close(block)).hasStatusOk();
    }

    @Test
    void aDraftQuizWithAFutureCloseDoesNotBlockClosingABlock() {
        String block = block();
        String quiz = trueFalseQuiz("Borrador");
        Instant until = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        configure(quiz, "{\"closeAt\":\"%s\"}".formatted(until));
        // publicado, su cierre futuro frena el bloque
        MvcTestResult open = close(block);
        assertThat(open).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_OPEN_ACTIVITIES");
        assertThat(TenantApi.<List<String>>json(open, "$.open[*].activityItemId")).containsExactly(quiz);
        // en borrador nadie puede rendirlo: no frena el cierre
        assertThat(api.put(teacher, "/api/tenant/items/" + quiz + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();
        assertThat(close(block)).hasStatusOk();
    }

    @Test
    void anUndatedQuizDoesNotBlockTheCloseAndCountsZero() {
        String task = assignment("Ensayo");
        gradeAssignment(task, 8);
        trueFalseQuiz("Sin fecha");
        MvcTestResult before = grid();
        assertThat(row(before, "official.value")).isEqualTo(8.0);
        assertThat(row(before, "official.definitive")).isEqualTo(false);

        assertThat(api.post(teacher, base() + "/gradebook/close", "{}")).hasStatusOk();
        MvcTestResult after = grid();
        assertThat(row(after, "official.value")).isEqualTo(4.0);               // 8 / 20: el cuestionario sin intentos vale 0
        assertThat(row(after, "official.definitive")).isEqualTo(true);
    }

    // ------------------------------------------------------------------ ayudas

    private String base() { return "/api/tenant/courses/" + courseId; }

    private String me() { return base() + "/gradebook/me"; }

    private MvcTestResult grid() {
        MvcTestResult r = api.get(teacher, base() + "/gradebook");
        assertThat(r).hasStatusOk();
        return r;
    }

    private MvcTestResult close(String block) { return api.post(teacher, base() + "/gradebook/blocks/" + block + "/close", "{}"); }

    private Object row(MvcTestResult r, String path) {
        List<Object> v = TenantApi.json(r, "$.rows[?(@.userId=='" + studentId + "')]." + path);
        return v.isEmpty() ? null : v.getFirst();
    }

    private Object cell(MvcTestResult r, String ref, String field) { return row(r, "cells['" + ref + "']." + field); }

    private OfficialGrade official() {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.setReadOnly(true);
        return TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> gradebook.official(UUID.fromString(courseId), List.of(studentId),
                Instant.now()))).get(studentId);
    }

    /** Tarea publicada de 10 puntos, sin fecha, en una sección publicada propia. */
    private String assignment(String title) {
        var r = api.post(teacher, base() + "/assignments/sections/" + section(courseId),
                ("{\"title\":\"%s\",\"instructions\":\"Escribe.\",\"acceptFiles\":false,\"acceptText\":true,\"acceptLink\":false,"
                        + "\"maxPoints\":10,\"dueAt\":null}").formatted(title));
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.itemId");
        publish(id);
        return id;
    }

    private void gradeAssignment(String task, int points) {
        assertThat(api.put(student, base() + "/assignments/" + task + "/submission", "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}"))
                .hasStatusOk();
        assertThat(api.put(teacher, base() + "/assignments/" + task + "/submissions/" + studentId + "/grade", "{\"points\":" + points + "}"))
                .hasStatusOk();
    }

    /** Cuestionario publicado de 10 puntos con una pregunta de verdadero o falso (la respuesta correcta es «verdadero»). */
    private String trueFalseQuiz(String title) {
        String question = newQuestion(courseId, "TRUE_FALSE", "VF " + title, null);
        String quiz = newQuiz(courseId, title);
        structure(quiz, "[{\"questionId\":\"%s\"}]".formatted(question));
        publish(quiz);
        return quiz;
    }

    private String start(String quiz) {
        var r = api.post(student, quiz(quiz) + "/attempts", "{}");
        assertThat(r).as(TenantApi.body(r)).hasStatus(201);
        return TenantApi.json(r, "$.attemptId");
    }

    /** La alumna rinde el cuestionario de una pregunta de verdadero o falso y lo envía. */
    private void take(String quiz, boolean answer) {
        String attempt = start(quiz);
        assertThat(api.put(student, quiz(quiz) + "/attempts/" + attempt + "/answers/0",
                "{\"response\":{\"type\":\"bool\",\"value\":%s},\"seq\":1}".formatted(answer))).hasStatus(204);
        assertThat(api.post(student, quiz(quiz) + "/attempts/" + attempt + "/submit", "{}")).hasStatusOk();
    }

    private void configure(String quiz, String json) {
        var r = api.patch(teacher, quiz(quiz), json);
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
    }

    /** Raíz por porcentajes con un bloque SUM al 100 % que abarca de hace 30 días a dentro de 30. */
    private String block() {
        String structure = base() + "/gradebook/structure";
        MvcTestResult s = api.get(teacher, structure);
        String root = TenantApi.json(s, "$.root.id");
        assertThat(api.put(teacher, structure + "/categories/" + root, "{\"name\":\"Cuestionarios 1\",\"method\":\"PERCENT\"}")).hasStatusOk();
        LocalDate today = LocalDate.now();
        MvcTestResult r = api.post(teacher, structure + "/categories",
                "{\"parentId\":null,\"kind\":\"BLOCK\",\"name\":\"Bloque\",\"method\":\"SUM\",\"startsOn\":\"%s\",\"endsOn\":\"%s\"}"
                        .formatted(today.minusDays(30), today.plusDays(30)));
        assertThat(r).hasStatus(201);
        String block = TenantApi.<List<String>>json(r, "$..categories[?(@.name=='Bloque')].id").getFirst();
        assertThat(api.put(teacher, structure + "/weights", "{\"parentId\":null,\"weights\":[{\"id\":\"%s\",\"weight\":100.00}]}".formatted(block)))
                .hasStatusOk();
        return block;
    }
}
