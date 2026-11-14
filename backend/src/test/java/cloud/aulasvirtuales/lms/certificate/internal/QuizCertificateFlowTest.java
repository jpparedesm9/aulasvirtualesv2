package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Certificados con cuestionarios reales (spec §9): rendir un cuestionario encola a la persona y aprueba con él; con «nota después del
 * cierre» nadie aprueba antes del cierre general (la nota oficial no es definitiva) y el barrido al cierre revisa a todas las personas
 * matriculadas, también a quien ya rindió.
 */
@Import(TemplateFlowTest.MemoryStorage.class)
class QuizCertificateFlowTest extends CertificateFlowSupport {

    static final String MARKS_AFTER_CLOSE = """
            {"afterAttempt":{"marks":false,"correctness":false,"rightAnswer":false,"feedback":false},
             "afterClose":{"marks":true,"correctness":true,"rightAnswer":true,"feedback":true}}""";

    @Autowired CertificateJobs jobs;
    @Autowired DataSource dataSource;

    @Test
    void takingAQuizQueuesThePersonAndApprovesWithIt() {
        String quiz = quiz("Parcial");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        clearQueue();

        take(quiz);
        assertThat(queuedUsers()).containsExactly(uuid(studentId));        // enviado y calificado: QuizAttemptSubmitted y QuizGradeChanged
        assertThat(process()).isEqualTo(1);
        assertThat(certificates(studentId)).extracting(c -> c.get("type")).containsExactly("APPROVAL");
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"QUALIFIED","requiredDone":1,"requiredTotal":1,"grade":{"percent":100}}""");
    }

    @Test
    void withMarksAfterTheCloseNobodyQualifiesBeforeItAndTheSweepRechecksEveryone() {
        String beto = api.createUser(admin, "beto");
        enrol(beto, "student", false);
        String essay = assignment("Ensayo");
        String quiz = quiz("Parcial");
        assertThat(api.patch(teacher, base() + "/quizzes/" + quiz, "{\"closeAt\":\"%s\",\"review\":%s}"
                .formatted(Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS), MARKS_AFTER_CLOSE))).hasStatusOk();
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        Instant start = Instant.now().minus(1, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);
        assertThat(sweep(start)).isZero();                                  // primer uso: el barrido cuenta desde aquí

        gradeAssignment(essay, 9);
        take(quiz);
        assertThat(process()).isZero();
        assertThat(certificates(studentId)).isEmpty();
        // la tarea (9 de 10) bastaría, pero la nota del cuestionario aún no se ve: la nota oficial no es definitiva
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"IN_PROGRESS","requiredDone":2,"requiredTotal":2}""");

        // llega el cierre general (dentro del tramo del barrido): revisa a todas las personas matriculadas
        Instant close = start.plusSeconds(1);
        sql(j -> j.update("UPDATE quiz_activity SET close_at = ? WHERE item_id = ?::uuid", Timestamp.from(close), quiz));
        clearQueue();
        assertThat(sweep(Instant.now())).isEqualTo(2);
        assertThat(queuedUsers()).containsExactlyInAnyOrder(uuid(studentId), uuid(beto));
        assertThat(process()).isEqualTo(1);
        assertThat(certificates(studentId)).extracting(c -> c.get("type")).containsExactly("APPROVAL");
        assertThat(certificates(beto)).isEmpty();
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"QUALIFIED","grade":{"percent":95}}""");             // (9 + 10) / 20
    }

    @Test
    void theSweepIgnoresTheCloseOfADraftQuizAndTheExceptionOfSomeoneWhoIsNotAStudent() {
        String draft = quiz("Borrador");
        publication("items", draft, "{\"status\":\"DRAFT\"}");
        String quiz = quiz("Parcial");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        Instant start = Instant.now().minus(1, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);
        assertThat(sweep(start)).isZero();                                  // primer uso: el barrido cuenta desde aquí

        // el cierre general de un borrador (nadie lo ve) y la excepción con cierre propio de la docente (no es estudiante)
        sql(j -> j.update("UPDATE quiz_activity SET close_at = ? WHERE item_id = ?::uuid", Timestamp.from(start.plusSeconds(1)), draft));
        override(quiz, teacherId, start.plusSeconds(2));
        clearQueue();
        assertThat(sweep(start.plusSeconds(10))).isZero();
        assertThat(queuedUsers()).isEmpty();

        // control: la excepción de la alumna en el cuestionario visible sí la revisa
        override(quiz, studentId, start.plusSeconds(11));
        assertThat(sweep(start.plusSeconds(20))).isEqualTo(1);
        assertThat(queuedUsers()).containsExactly(uuid(studentId));
    }

    // ---- ayudas

    /** Excepción con cierre propio, directa en la base (la API solo la crea para estudiantes; la de alguien que luego cambió de rol queda). */
    void override(String quiz, String userId, Instant closeAt) {
        sql(j -> j.update("INSERT INTO quiz_override (id, tenant_id, item_id, user_id, close_at) VALUES (?, ?, ?::uuid, ?::uuid, ?)",
                UUID.randomUUID(), t.tenantId(), quiz, userId, Timestamp.from(closeAt)));
    }

    /** Cuestionario publicado de 10 puntos en la sección, con una pregunta de verdadero o falso («verdadero» es la correcta). */
    String quiz(String title) {
        var q = api.post(teacher, base() + "/question-bank/questions", """
                {"type":"TRUE_FALSE","name":"VF %s","textMd":"¿Verdadero?","data":{"type":"trueFalse","correct":true}}""".formatted(title));
        assertThat(q).hasStatus(201);
        var r = api.post(teacher, base() + "/quizzes/sections/" + sectionId, "{\"title\":\"%s\"}".formatted(title));
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.itemId");
        assertThat(api.put(teacher, base() + "/quizzes/" + id + "/structure",
                "[{\"questionId\":\"%s\"}]".formatted(TenantApi.<String>json(q, "$.id")))).hasStatusOk();
        publication("items", id, "{\"status\":\"PUBLISHED\"}");
        return id;
    }

    /** La alumna rinde el cuestionario, contesta bien y lo envía. */
    void take(String quiz) {
        String attempts = base() + "/quizzes/" + quiz + "/attempts";
        var s = api.post(student, attempts, "{}");
        assertThat(s).as(TenantApi.body(s)).hasStatus(201);
        String attempt = TenantApi.json(s, "$.attemptId");
        assertThat(api.put(student, attempts + "/" + attempt + "/answers/0", "{\"response\":{\"type\":\"bool\",\"value\":true},\"seq\":1}"))
                .hasStatus(204);
        assertThat(api.post(student, attempts + "/" + attempt + "/submit", "{}")).hasStatusOk();
    }

    void gradeAssignment(String task, int points) {
        assertThat(api.put(student, base() + "/assignments/" + task + "/submission", "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}"))
                .hasStatusOk();
        assertThat(api.put(teacher, base() + "/assignments/" + task + "/submissions/" + studentId + "/grade", "{\"points\":" + points + "}"))
                .hasStatusOk();
    }

    MvcTestResult me() { return api.get(student, certificate() + "/me"); }

    int process() { return TenantContext.runAs(t.tenantId(), () -> jobs.processChecks(100)); }

    int sweep(Instant now) { return TenantContext.runAs(t.tenantId(), () -> jobs.sweepClosedAssignments(now)); }

    List<UUID> queuedUsers() { return sql(j -> j.queryForList("SELECT user_id FROM certificate_check ORDER BY user_id", UUID.class)); }

    void clearQueue() { sql(j -> j.update("DELETE FROM certificate_check")); }

    List<Map<String, Object>> certificates(String userId) {
        return sql(j -> j.queryForList("SELECT type FROM certificate WHERE user_id = ?::uuid ORDER BY issued_at", userId));
    }

    static UUID uuid(String id) { return UUID.fromString(id); }

    <T> T sql(Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }
}
