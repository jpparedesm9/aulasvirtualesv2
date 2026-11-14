package cloud.aulasvirtuales.lms.quiz.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.quiz.QuizGradeChanged;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * El informe del personal (spec §8): la tabla de intentos por paralelo, la vista completa de un intento, calificar ensayos (el último
 * deja el intento calificado y publica el evento), las estadísticas por pregunta (también con casillas al azar) y el CSV.
 */
@RecordApplicationEvents
class QuizResultsControllerTest extends QuizFlowSupport {

    /** Opción múltiple: «Cuatro» vale todo. */
    static final String CHOICE = """
            {"type":"choice","shuffle":true,"options":[{"id":"a","text":"Cuatro","fraction":1},{"id":"b","text":"Cinco","fraction":0}]}""";

    @Autowired ApplicationEvents events;

    String quizId;
    String choice;

    @BeforeEach
    void publishedQuiz() {
        choice = question(courseId, "SINGLE_CHOICE", "Suma", CHOICE, null);
        String essay1 = newQuestion(courseId, "ESSAY", "Ensayo uno", null);
        String essay2 = newQuestion(courseId, "ESSAY", "Ensayo dos", null);
        quizId = newQuiz(courseId, "Parcial");
        structure(quizId, "[{\"questionId\":\"%s\",\"points\":2},{\"questionId\":\"%s\",\"points\":3},{\"questionId\":\"%s\",\"points\":5}]"
                .formatted(choice, essay1, essay2));
        publish(quizId);
    }

    // ------------------------------------------------------------------ ayudas

    private String results() { return quiz(quizId) + "/results"; }

    /** Intento enviado: la opción con ese texto y los dos ensayos respondidos. Devuelve su id. */
    private String take(String token, String option) {
        String id = startAttemptAs(token, quizId);
        answerAs(token, quizId, id, 0, "{\"type\":\"chosen\",\"optionIds\":[\"%s\"]}".formatted(optionKeyAs(token, quizId, id, 0, option)));
        answerAs(token, quizId, id, 1, "{\"type\":\"text\",\"value\":\"Mi primer ensayo\"}");
        answerAs(token, quizId, id, 2, "{\"type\":\"text\",\"value\":\"Mi segundo ensayo\"}");
        submitAs(token, quizId, id);
        return id;
    }

    private MvcTestResult grade(String token, String attemptId, int position, String body) {
        return api.put(token, results() + "/attempts/" + attemptId + "/questions/" + position + "/grade", body);
    }

    /** Deja la pregunta del banco en esa posición del intento, intercambiándola con la que estaba allí (posición y página). */
    private void placeAt(String attemptId, String questionId, int position) {
        tenantSql(jdbc -> {
            Integer from = jdbc.queryForObject("SELECT position FROM quiz_attempt_question WHERE attempt_id = ?::uuid AND question_id = ?::uuid",
                    Integer.class, attemptId, questionId);
            if (from == null || from == position) return;
            jdbc.update("UPDATE quiz_attempt_question SET position = 999 WHERE attempt_id = ?::uuid AND position = ?", attemptId, from);
            jdbc.update("UPDATE quiz_attempt_question SET position = ? WHERE attempt_id = ?::uuid AND position = ?", from, attemptId, position);
            jdbc.update("UPDATE quiz_attempt_question SET position = ? WHERE attempt_id = ?::uuid AND position = 999", position, attemptId);
        });
    }

    private String state(String attemptId) {
        return tenantQuery(String.class, "SELECT state FROM quiz_attempt WHERE id = ?::uuid", attemptId);
    }

    /** Los cuerpos de los avisos {@code quiz.graded} de la alumna. */
    private List<String> gradedNotices() {
        return TenantApi.json(api.get(student, "/api/tenant/notifications"), "$.items[?(@.type=='quiz.graded')].body");
    }

    private List<QuizGradeChanged> gradeEvents() { return events.stream(QuizGradeChanged.class).toList(); }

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

    // ------------------------------------------------------------------ pruebas

    @Test
    void aRestrictedTeacherOnlySeesHerGroup() {
        String groupA = createGroup("A");
        String groupB = createGroup("B");
        UUID betoId = newStudent("beto");
        UUID profeAId = UUID.fromString(api.createUser(admin, "profea"));
        enrol(courseId, profeAId, "assistant");
        addToGroup(groupA, studentId, profeAId);
        addToGroup(groupB, betoId);
        assertThat(api.put(admin, "/api/tenant/courses/" + courseId + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        String profeA = api.login("profea", "ClaveUser123");
        String mine = take(student, "Cuatro");
        String other = take(api.login("beto", "ClaveUser123"), "Cinco");

        var list = api.get(profeA, results() + "/attempts");
        assertThat(list).as(TenantApi.body(list)).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(list, "$.items[*].attemptId")).containsExactly(mine);
        assertThat(TenantApi.<String>json(list, "$.items[0].name")).isEqualTo("Usuario alumna");
        assertThat(TenantApi.<String>json(list, "$.items[0].state")).isEqualTo("NEEDS_GRADING");
        assertThat(TenantApi.<Integer>json(list, "$.items[0].number")).isEqualTo(1);
        assertThat(TenantApi.<List<String>>json(api.get(profeA, results() + "/attempts?group=" + groupB), "$.items[*].attemptId")).isEmpty();
        assertThat(TenantApi.<List<String>>json(api.get(teacher, results() + "/attempts"), "$.items[*].attemptId"))
                .containsExactlyInAnyOrder(mine, other);
        assertThat(TenantApi.<List<String>>json(api.get(teacher, results() + "/attempts?group=" + groupB), "$.items[*].attemptId"))
                .containsExactly(other);
        assertThat(TenantApi.<List<String>>json(api.get(teacher, results() + "/attempts?state=GRADED"), "$.items[*].attemptId")).isEmpty();

        // la persona de otro paralelo «no existe»: ni su intento, ni calificarlo; tampoco aparece en lo pendiente ni en el CSV
        assertThat(api.get(profeA, results() + "/attempts/" + mine)).hasStatusOk();
        assertCode(api.get(profeA, results() + "/attempts/" + other), 404, "NOT_FOUND");
        assertCode(grade(profeA, other, 1, "{\"points\":1}"), 404, "NOT_FOUND");
        assertThat(state(other)).isEqualTo("NEEDS_GRADING");
        assertThat(TenantApi.<List<String>>json(api.get(profeA, results() + "/to-grade"), "$[*].attemptId")).containsOnly(mine);
        String csv = new String(api.get(profeA, results() + "/export.csv").getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(csv).contains("alumna").doesNotContain("beto");
        assertThat(grade(profeA, mine, 1, "{\"points\":1}")).hasStatusOk();
    }

    @Test
    void gradingTheLastEssayGradesTheAttemptAndPublishes() {
        String id = take(student, "Cuatro");
        assertThat(state(id)).isEqualTo("NEEDS_GRADING");
        var pending = api.get(teacher, results() + "/to-grade");
        assertThat(pending).as(TenantApi.body(pending)).hasStatusOk();
        assertThat(TenantApi.<List<Integer>>json(pending, "$[*].position")).containsExactly(1, 2);
        assertThat(TenantApi.<String>json(pending, "$[0].response.value")).isEqualTo("Mi primer ensayo");
        events.clear();

        var first = grade(teacher, id, 1, "{\"points\":2.5,\"comment\":\"Bien argumentado\"}");
        assertThat(first).as(TenantApi.body(first)).hasStatusOk();
        assertThat(state(id)).isEqualTo("NEEDS_GRADING");
        assertThat(gradeEvents()).isEmpty();
        assertThat(TenantApi.<List<Integer>>json(api.get(teacher, results() + "/to-grade"), "$[*].position")).containsExactly(2);

        var last = grade(teacher, id, 2, "{\"points\":5}");
        assertThat(last).as(TenantApi.body(last)).hasStatusOk();
        assertThat(state(id)).isEqualTo("GRADED");
        assertThat(TenantApi.<String>json(last, "$.state")).isEqualTo("GRADED");
        assertThat(TenantApi.<String>json(last, "$.questions[1].comment")).isEqualTo("Bien argumentado");
        assertThat(gradeEvents()).singleElement().satisfies(e -> {
            assertThat(e.userId()).isEqualTo(studentId);
            assertThat(e.itemId()).isEqualTo(UUID.fromString(quizId));
        });
        assertThat(tenantQuery(String.class, "SELECT raw_points::text FROM quiz_attempt WHERE id = ?::uuid", id)).isEqualTo("9.5000");
        assertThat(tenantQuery(Integer.class, """
                SELECT count(*) FROM quiz_grade_history WHERE attempt_id = ?::uuid AND source = 'MANUAL' AND actor_id = ?""", id, teacherId))
                .isEqualTo(2);
        assertThat(tenantQuery(Boolean.class, "SELECT bool_and(manual) FROM quiz_attempt_question WHERE attempt_id = ?::uuid AND position > 0", id))
                .isTrue();
        assertThat(TenantApi.<List<Object>>json(api.get(teacher, results() + "/to-grade"), "$")).isEmpty();
        assertThat(TenantApi.<Number>json(api.get(teacher, results() + "/attempts"), "$.items[0].grade").doubleValue()).isEqualTo(9.5);
        // la alumna recibe el aviso con su nota del cuestionario
        assertThat(gradedNotices()).singleElement().asString().contains("9.5");

        // corregir a mano una pregunta automática también queda en el historial, vuelve a publicar y avisa la nota nueva
        events.clear();
        assertThat(grade(teacher, id, 0, "{\"points\":1}")).hasStatusOk();
        assertThat(tenantQuery(String.class, "SELECT raw_points::text FROM quiz_attempt WHERE id = ?::uuid", id)).isEqualTo("8.5000");
        assertThat(gradeEvents()).hasSize(1);
        assertThat(tenantQuery(Integer.class, "SELECT count(*) FROM quiz_grade_history WHERE attempt_id = ?::uuid", id)).isEqualTo(3);
        assertThat(gradedNotices()).hasSize(2).anySatisfy(b -> assertThat(b).contains("8.5"));

        // la misma nota otra vez (solo cambia el comentario): historial, pero ni evento ni aviso
        events.clear();
        assertThat(grade(teacher, id, 0, "{\"points\":1,\"comment\":\"Revisado\"}")).hasStatusOk();
        assertThat(gradeEvents()).isEmpty();
        assertThat(gradedNotices()).hasSize(2);
        assertThat(tenantQuery(Integer.class, "SELECT count(*) FROM quiz_grade_history WHERE attempt_id = ?::uuid", id)).isEqualTo(4);
    }

    @Test
    void theNoticeCarriesTheQuizGradeNotTheAttemptGrade() {
        // con «la nota más alta» (por omisión) la nota del cuestionario es la del mejor intento, no la del último calificado
        assertThat(api.patch(teacher, quiz(quizId), "{\"maxAttempts\":2}")).hasStatusOk();
        String first = take(student, "Cuatro");
        assertThat(grade(teacher, first, 1, "{\"points\":3}")).hasStatusOk();
        assertThat(grade(teacher, first, 2, "{\"points\":5}")).hasStatusOk();
        assertThat(gradedNotices()).singleElement().asString().contains("10 ");
        String second = take(student, "Cinco");
        events.clear();
        assertThat(grade(teacher, second, 1, "{\"points\":0}")).hasStatusOk();
        assertThat(gradeEvents()).isEmpty();                    // sigue por calificar: la celda no tiene nota ni antes ni después
        assertThat(grade(teacher, second, 2, "{\"points\":1}")).hasStatusOk();
        assertThat(state(second)).isEqualTo("GRADED");
        // la celda vuelve de «por calificar» a una nota: se publica, y el aviso lleva la del cuestionario (10), no la del intento (1)
        assertThat(gradeEvents()).hasSize(1);
        assertThat(gradedNotices()).hasSize(2).allSatisfy(b -> assertThat(b).contains("10 ").doesNotContain(" 1 "));
    }

    @Test
    void toGradeByPositionIsRenderable() {
        String id = take(student, "Cuatro");
        var r = api.get(teacher, results() + "/to-grade?position=0");
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$[*].attemptId")).containsExactly(id);
        // la respuesta en la forma del banco y las opciones de la foto con su id: el texto elegido se resuelve sin claves del intento
        assertThat(TenantApi.<List<String>>json(r, "$[0].response.optionIds")).containsExactly("a");
        assertThat(TenantApi.<List<String>>json(r, "$[0].options[?(@.id=='a')].text")).containsExactly("Cuatro");
        assertThat(TenantApi.<List<String>>json(r, "$[0].options[*].text")).containsExactly("Cuatro", "Cinco");
        assertThat(TenantApi.<Number>json(r, "$[0].points").doubleValue()).isEqualTo(2.0);
        assertThat(TenantApi.<Boolean>json(r, "$[0].manual")).isFalse();
    }

    @Test
    void toGradeByQuestionFollowsTheQuestionAcrossRandomPositions() {
        String pool = newCategory(courseId, "Azar");
        String uno = newQuestion(courseId, "TRUE_FALSE", "VF uno", pool);
        newQuestion(courseId, "TRUE_FALSE", "VF dos", pool);
        String randomQuiz = newQuiz(courseId, "Azaroso");
        structure(randomQuiz, "[{\"questionId\":\"%s\"},{\"randomCategoryId\":\"%s\"},{\"randomCategoryId\":\"%s\"}]".formatted(choice, pool, pool));
        publish(randomQuiz);
        newStudent("ana");
        String first = startAttemptAs(student, randomQuiz);
        String second = startAttemptAs(api.login("ana", "ClaveUser123"), randomQuiz);
        // el azar decide dónde sale «VF uno»: se fija en la posición 1 para una y en la 2 para la otra (se intercambian las dos casillas)
        placeAt(first, uno, 1);
        placeAt(second, uno, 2);
        submitAs(student, randomQuiz, first);
        submitAs(api.login("ana", "ClaveUser123"), randomQuiz, second);
        // la vista previa de la docente no cuenta
        String preview = TenantApi.json(api.post(teacher, quiz(randomQuiz) + "/preview", "{}"), "$.attemptId");
        submitAs(teacher, randomQuiz, preview);

        var r = api.get(teacher, quiz(randomQuiz) + "/results/to-grade?questionId=" + uno);
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        List<Map<String, Object>> rows = TenantApi.json(r, "$");
        assertThat(rows).extracting(m -> m.get("attemptId"), m -> m.get("position"), m -> m.get("questionId"))
                .containsExactlyInAnyOrder(tuple(first, 1, uno), tuple(second, 2, uno));
        // por posición, en cambio, sale lo que tocó en ella: en la 1, «VF uno» para una y la otra pregunta para la otra
        assertThat(TenantApi.<List<String>>json(api.get(teacher, quiz(randomQuiz) + "/results/to-grade?position=1"), "$[*].questionName"))
                .containsExactlyInAnyOrder("VF uno", "VF dos");
        assertInvalid(api.get(teacher, quiz(randomQuiz) + "/results/to-grade?position=1&questionId=" + uno), "questionId", "invalid");
    }

    @Test
    void pointsOutOfRangeAre422() {
        String id = take(student, "Cuatro");
        assertInvalid(grade(teacher, id, 1, "{\"points\":3.01}"), "points", "range");
        assertInvalid(grade(teacher, id, 1, "{\"points\":-1}"), "points", "range");
        assertInvalid(grade(teacher, id, 1, "{\"points\":1.005}"), "points", "range");
        assertInvalid(grade(teacher, id, 1, "{\"comment\":\"x\"}"), "points", "required");
        assertInvalid(grade(teacher, id, 1, "{\"points\":1,\"comment\":\"%s\"}".formatted("x".repeat(10_001))), "comment", "length");
        assertThat(grade(teacher, id, 1, "{\"points\":3,\"comment\":\"%s\"}".formatted("x".repeat(10_000)))).hasStatusOk();
        assertCode(grade(teacher, id, 9, "{\"points\":1}"), 404, "NOT_FOUND");
        assertThat(tenantQuery(Integer.class, "SELECT count(*) FROM quiz_grade_history WHERE attempt_id = ?::uuid", id)).isEqualTo(1);
    }

    @Test
    void statsGroupByQuestionAlsoWithRandomSlots() {
        String pool = newCategory(courseId, "Azar");
        for (String name : List.of("VF uno", "VF dos", "VF tres")) newQuestion(courseId, "TRUE_FALSE", name, pool);
        String randomQuiz = newQuiz(courseId, "Azaroso");
        structure(randomQuiz, "[{\"questionId\":\"%s\"},{\"randomCategoryId\":\"%s\"},{\"randomCategoryId\":\"%s\"}]".formatted(choice, pool, pool));
        publish(randomQuiz);
        newStudent("ana");
        newStudent("bruno");
        List<String> tokens = List.of(student, api.login("ana", "ClaveUser123"), api.login("bruno", "ClaveUser123"));
        List<String> picks = List.of("Cuatro", "Cuatro", "Cinco");
        for (int i = 0; i < 3; i++) {
            String id = startAttemptAs(tokens.get(i), randomQuiz);
            answerAs(tokens.get(i), randomQuiz, id, 0, "{\"type\":\"chosen\",\"optionIds\":[\"%s\"]}"
                    .formatted(optionKeyAs(tokens.get(i), randomQuiz, id, 0, picks.get(i))));
            submitAs(tokens.get(i), randomQuiz, id);
        }
        // la vista previa de la docente no cuenta
        String preview = TenantApi.json(api.post(teacher, quiz(randomQuiz) + "/preview", "{}"), "$.attemptId");
        answerAs(teacher, randomQuiz, preview, 0, "{\"type\":\"chosen\",\"optionIds\":[\"%s\"]}"
                .formatted(optionKeyAs(teacher, randomQuiz, preview, 0, "Cinco")));
        submitAs(teacher, randomQuiz, preview);

        var r = api.get(teacher, quiz(randomQuiz) + "/results/stats");
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        int used = tenantQuery(Integer.class, """
                SELECT count(DISTINCT aq.question_id) FROM quiz_attempt_question aq JOIN quiz_attempt a ON a.id = aq.attempt_id
                 WHERE a.item_id = ?::uuid AND NOT a.preview""", randomQuiz);
        List<Map<String, Object>> rows = TenantApi.json(r, "$");
        assertThat(rows).hasSize(used);
        assertThat(rows.stream().map(m -> m.get("questionId")).distinct()).hasSize(used);
        assertThat(TenantApi.<List<String>>json(r, "$[?(@.type=='TRUE_FALSE')].name")).isSubsetOf("VF uno", "VF dos", "VF tres");
        assertThat(TenantApi.<List<Integer>>json(r, "$[?(@.type=='TRUE_FALSE')].answered")).containsOnly(0);

        assertThat(TenantApi.<List<Integer>>json(r, "$[?(@.questionId=='" + choice + "')].position")).containsExactly(0);
        assertThat(TenantApi.<List<Integer>>json(r, "$[?(@.questionId=='" + choice + "')].answered")).containsExactly(3);
        assertThat(TenantApi.<List<Number>>json(r, "$[?(@.questionId=='" + choice + "')].meanFraction").getFirst().doubleValue())
                .isEqualTo(0.6666667);
        assertThat(TenantApi.<List<Map<String, Object>>>json(r, "$[?(@.questionId=='" + choice + "')].options[*]")).containsExactly(
                Map.of("optionId", "a", "text", "Cuatro", "chosen", 2), Map.of("optionId", "b", "text", "Cinco", "chosen", 1));
    }

    @Test
    void csvHasBomSemicolonsDecimalCommaAndFormulaGuard() {
        tenantSql(j -> j.update("UPDATE app_user SET display_name = ? WHERE id = ?", "=SUMA(A1)", studentId));
        String id = take(student, "Cuatro");
        assertThat(grade(teacher, id, 1, "{\"points\":1.25}")).hasStatusOk();
        assertThat(grade(teacher, id, 2, "{\"points\":0}")).hasStatusOk();

        var r = api.get(teacher, results() + "/export.csv");
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getContentType()).startsWith("text/csv");
        assertThat(r.getResponse().getHeader("Content-Disposition")).contains("attachment").contains(".csv");
        byte[] bytes = r.getResponse().getContentAsByteArray();
        assertThat(Arrays.copyOf(bytes, 3)).containsExactly(0xEF, 0xBB, 0xBF);
        String[] lines = new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8).split("\r\n");
        assertThat(lines).hasSize(2);
        assertThat(lines[0]).isEqualTo("Nombre;Correo;Intento;Estado;Inicio;Duración (min);Nota;P1 (Suma);P2 (Ensayo uno);P3 (Ensayo dos)");
        Timestamp started = tenantQuery(Timestamp.class, "SELECT started_at FROM quiz_attempt WHERE id = ?::uuid", id);
        String start = started.toInstant().atZone(ZoneId.of("America/Guayaquil")).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        // una celda con coma decimal va entre comillas (CsvWriter: así no se confunde con el separador)
        assertThat(lines[1]).contains(";\"3,25\";");
        String[] cells = Arrays.stream(lines[1].split(";", -1)).map(c -> c.replaceAll("^\"|\"$", "")).toArray(String[]::new);
        assertThat(cells[0]).isEqualTo("'=SUMA(A1)");
        assertThat(cells[1]).isEqualTo("alumna@" + t.host().split("\\.")[0] + ".test");
        assertThat(cells[2]).isEqualTo("1");
        assertThat(cells[3]).isEqualTo("Calificado");
        assertThat(cells[4]).isEqualTo(start);
        assertThat(cells[5]).matches("\\d+,\\d{2}");
        assertThat(cells[6]).isEqualTo("3,25");
        assertThat(Arrays.copyOfRange(cells, 7, 10)).containsExactly("2,00", "1,25", "0,00");
    }

    @Test
    void csvColumnsFollowTheQuestionNotTheShuffledPosition() {
        tenantSql(j -> j.update("UPDATE quiz_activity SET shuffle_questions = true WHERE item_id = ?::uuid", quizId));
        String essay1 = tenantQuery(String.class, "SELECT id::text FROM quiz_question WHERE name = 'Ensayo uno'");
        String essay2 = tenantQuery(String.class, "SELECT id::text FROM quiz_question WHERE name = 'Ensayo dos'");
        newStudent("ana");
        String ana = api.login("ana", "ClaveUser123");
        String first = startAttemptAs(student, quizId);
        String second = startAttemptAs(ana, quizId);
        // el barajado (fijado aquí): a la alumna le sale el orden de la estructura; a Ana, «Ensayo dos», «Ensayo uno», «Suma»
        placeAt(first, choice, 0);
        placeAt(first, essay1, 1);
        placeAt(second, essay2, 0);
        placeAt(second, essay1, 1);
        answerAs(student, quizId, first, 0, "{\"type\":\"chosen\",\"optionIds\":[\"%s\"]}".formatted(optionKeyAs(student, quizId, first, 0, "Cuatro")));
        answerAs(ana, quizId, second, 2, "{\"type\":\"chosen\",\"optionIds\":[\"%s\"]}".formatted(optionKeyAs(ana, quizId, second, 2, "Cinco")));
        submitAs(student, quizId, first);
        submitAs(ana, quizId, second);
        assertThat(grade(teacher, first, 1, "{\"points\":1.25}")).hasStatusOk();   // Ensayo uno
        assertThat(grade(teacher, first, 2, "{\"points\":4}")).hasStatusOk();      // Ensayo dos
        assertThat(grade(teacher, second, 0, "{\"points\":4.5}")).hasStatusOk();   // Ensayo dos
        assertThat(grade(teacher, second, 1, "{\"points\":0.5}")).hasStatusOk();   // Ensayo uno

        byte[] bytes = api.get(teacher, results() + "/export.csv").getResponse().getContentAsByteArray();
        String[] lines = new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8).split("\r\n");
        assertThat(lines[0]).endsWith(";P1 (Suma);P2 (Ensayo uno);P3 (Ensayo dos)");
        Map<String, List<String>> byEmail = new java.util.HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            List<String> cells = Arrays.stream(lines[i].split(";", -1)).map(c -> c.replaceAll("^\"|\"$", "")).toList();
            byEmail.put(cells.get(1).split("@")[0], cells.subList(7, 10));
        }
        assertThat(byEmail.get("alumna")).containsExactly("2,00", "1,25", "4,00");
        assertThat(byEmail.get("ana")).containsExactly("0,00", "0,50", "4,50");
        // las estadísticas también van por casilla: «Ensayo dos» es la tercera para las dos, aunque a Ana le salió primero
        var stats = api.get(teacher, results() + "/stats");
        assertThat(TenantApi.<List<Integer>>json(stats, "$[?(@.questionId=='" + essay2 + "')].position")).containsExactly(2);
        assertThat(TenantApi.<List<String>>json(stats, "$[*].name")).containsExactly("Suma", "Ensayo uno", "Ensayo dos");
    }

    @Test
    void csvTitlesRandomSlots() {
        String pool = newCategory(courseId, "Azar");
        newQuestion(courseId, "TRUE_FALSE", "VF uno", pool);
        String randomQuiz = newQuiz(courseId, "Azaroso");
        structure(randomQuiz, "[{\"questionId\":\"%s\"},{\"randomCategoryId\":\"%s\"}]".formatted(choice, pool));
        publish(randomQuiz);
        submitAs(student, randomQuiz, startAttemptAs(student, randomQuiz));
        byte[] bytes = api.get(teacher, quiz(randomQuiz) + "/results/export.csv").getResponse().getContentAsByteArray();
        assertThat(new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8).split("\r\n")[0]).endsWith(";Nota;P1 (Suma);P2 (al azar)");
    }

    @Test
    void anAssistantGradesButCannotChangeTheStructureOrTheOverrides() {
        // «assistant»: assignment:grade sin course:update
        UUID assistantId = UUID.fromString(api.createUser(admin, "ayudante"));
        enrol(courseId, assistantId, "assistant");
        String assistant = api.login("ayudante", "ClaveUser123");
        String id = take(student, "Cuatro");
        assertThat(api.get(assistant, results() + "/attempts")).hasStatusOk();
        assertThat(grade(assistant, id, 1, "{\"points\":2}")).hasStatusOk();

        String slots = "[{\"questionId\":\"%s\",\"points\":2}]".formatted(choice);
        assertCode(api.put(assistant, quiz(quizId) + "/structure", slots), 403, "FORBIDDEN");
        String until = java.time.Instant.now().plus(java.time.Duration.ofDays(2)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        assertCode(api.put(assistant, quiz(quizId) + "/overrides/" + studentId, "{\"closeAt\":\"%s\"}".formatted(until)), 403, "FORBIDDEN");
        assertThat(tenantQuery(Integer.class, "SELECT count(*) FROM quiz_override WHERE item_id = ?::uuid", quizId)).isZero();
        assertThat(tenantQuery(Integer.class, "SELECT count(*) FROM quiz_slot WHERE item_id = ?::uuid", quizId)).isEqualTo(3);
    }

    @Test
    void aStudentGets403() {
        String id = take(student, "Cuatro");
        for (String path : List.of("/attempts", "/attempts/" + id, "/to-grade", "/stats", "/export.csv")) {
            assertCode(api.get(student, results() + path), 403, "FORBIDDEN");
        }
        assertCode(grade(student, id, 1, "{\"points\":3}"), 403, "FORBIDDEN");
        assertCode(api.post(student, results() + "/regrade/preview", "{\"questionId\":\"%s\"}".formatted(choice)), 403, "FORBIDDEN");
        assertCode(api.post(student, results() + "/regrade", "{\"questionId\":\"%s\"}".formatted(choice)), 403, "FORBIDDEN");
    }
}
