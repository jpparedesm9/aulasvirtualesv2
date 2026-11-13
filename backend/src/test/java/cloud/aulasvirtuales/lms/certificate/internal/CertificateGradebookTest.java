package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * El certificado lee la nota oficial del calificador (spec frente E §10, ADR-0115): la de «Mis notas», solo con lo publicado y sobre
 * todas las tareas del curso (★); una exoneración cuenta como completada para la participación; solo los cambios de nota de UNA persona
 * la encolan (ADR-0113), nunca publicar o cerrar; la nota mínima por defecto es la del curso.
 */
class CertificateGradebookTest extends CertificateFlowSupport {

    @Autowired DataSource dataSource;
    @Autowired CertificateJobs jobs;

    // ---- con el libro por defecto y solo tareas obligatorias: la misma nota y el mismo resultado que antes

    @Test
    void theDefaultBookWithOnlyRequiredTasksKeepsTheGradeAndTheOutcome() {
        String essay = assignment("Ensayo");
        String quiz = assignment("Quiz");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        submitAndGrade(essay, 9);
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"IN_PROGRESS","grade":{"percent":90,"minPercent":70,"ungraded":0,"awaitingSubmission":1}}""");

        submitAndGrade(quiz, 6);   // 15 de 20 = 75 %
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"QUALIFIED","requiredDone":2,"requiredTotal":2,"grade":{"percent":75,"ungraded":0,"awaitingSubmission":0}}""");

        grade(quiz, 3);            // 12 de 20 = 60 %
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"NOT_REACHED","grade":{"percent":60}}""");
    }

    // ---- ★ una tarea que no es obligatoria también cuenta en la nota

    @Test
    void aGradedOptionalTaskChangesTheGrade() {
        String essay = assignment("Ensayo");
        String optional = assignment("Opcional");
        required(optional, false);
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        submitAndGrade(essay, 8);
        submitAndGrade(optional, 2);   // antes 8 de 10 (solo la obligatoria); ahora 10 de 20

        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"NOT_REACHED","requiredDone":1,"requiredTotal":1,"grade":{"percent":50}}""");
        assertThat(api.get(teacher, certificate() + "/participants")).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"rows":[{"userId":"%s","grade":{"percent":50},"approval":"NOT_REACHED"}]}""".formatted(studentId));
    }

    // ---- un ítem manual oculto no cuenta; publicado, sí

    @Test
    void aHiddenManualItemDoesNotCount() {
        String essay = assignment("Ensayo");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        submitAndGrade(essay, 8);
        String oral = manual("Oral", 10);
        assertThat(cell(oral, studentId, "0")).hasStatusOk();

        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"QUALIFIED","grade":{"percent":80}}""");

        publish(oral);   // 8 de 20
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"NOT_REACHED","grade":{"percent":40}}""");
    }

    // ---- exonerada en una tarea obligatoria: completada para la participación y resuelta para la aprobación

    @Test
    void anExemptRequiredTaskCountsAsCompleted() {
        String essay = assignment("Ensayo");
        String quiz = assignment("Quiz");
        assertThat(configure(teacher, settings(true, true, null, 70, false))).hasStatusOk();
        submitAndGrade(essay, 8);
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":"IN_PROGRESS","approval":"IN_PROGRESS","requiredDone":1,"requiredTotal":2,"pending":[{"title":"Quiz"}]}""");

        assertThat(exempt(quiz, studentId)).hasStatusOk();
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":"QUALIFIED","approval":"QUALIFIED","requiredDone":2,"requiredTotal":2,"pending":[],
                 "grade":{"percent":80,"ungraded":0,"awaitingSubmission":0}}""");
        assertThat(api.get(teacher, certificate() + "/participants")).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"rows":[{"userId":"%s","requiredDone":2,"requiredTotal":2,"participation":"QUALIFIED","approval":"QUALIFIED"}]}"""
                .formatted(studentId));
    }

    // ---- «sin nota» definitiva: no es un 0 %

    @Test
    void aDefinitiveGradeWithNothingThatCountsIsNotZero() {
        String essay = assignment("Ensayo");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        assertThat(exempt(essay, studentId)).hasStatusOk();   // nada cuenta y nada queda pendiente

        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"IN_PROGRESS","grade":{"percent":null,"ungraded":0,"awaitingSubmission":0}}""");
        assertThat(api.get(teacher, certificate() + "/participants?state=not-reached")).hasStatusOk().bodyJson()
                .extractingPath("$.rows.length()").isEqualTo(0);
    }

    // ---- solo un cambio de nota de UNA persona encola su revisión

    @Test
    void aManualGradeForOnePersonEnqueuesOnlyThem() {
        String other = api.createUser(admin, "beto");
        enrol(other, "student", false);
        assignment("Ensayo");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        String oral = manual("Oral", 10);

        assertThat(cell(oral, studentId, "7")).hasStatusOk();
        assertThat(queuedUsers()).containsExactly(UUID.fromString(studentId));

        clearQueue();
        assertThat(exempt(oral, other)).hasStatusOk();   // exonerar también es un cambio de la persona
        assertThat(queuedUsers()).containsExactly(UUID.fromString(other));
    }

    @Test
    void publishingAnItemOrClosingABlockEnqueuesNobody() {
        String essay = assignment("Ensayo");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        submitAndGrade(essay, 9);
        assertThat(api.put(teacher, structure() + "/categories/" + rootId(), "{\"name\":\"Certificado 1\",\"method\":\"PERCENT\"}")).hasStatusOk();
        String block = TenantApi.<List<String>>json(api.post(teacher, structure() + "/categories",
                "{\"parentId\":null,\"kind\":\"BLOCK\",\"name\":\"Trimestre 1\",\"method\":\"SUM\",\"startsOn\":\"2000-01-01\",\"endsOn\":\"2099-12-31\"}"),
                "$..categories[?(@.name=='Trimestre 1')].id").get(0);
        assertThat(api.put(teacher, structure() + "/weights", "{\"parentId\":null,\"weights\":[{\"id\":\"%s\",\"weight\":100.00}]}".formatted(block)))
                .hasStatusOk();
        String oral = manual("Oral", 10);
        assertThat(cell(oral, studentId, "7")).hasStatusOk();
        clearQueue();

        publish(oral);
        assertThat(api.post(teacher, base() + "/gradebook/blocks/" + block + "/close", "{}")).hasStatusOk();
        assertThat(api.post(teacher, base() + "/gradebook/close", "{}")).hasStatusOk();
        assertThat(queuedUsers()).isEmpty();
    }

    @Test
    void returningATaskEnqueuesThatPerson() {
        String essay = assignment("Ensayo");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        submitAndGrade(essay, 9);
        clearQueue();

        assertThat(api.delete(teacher, base() + "/assignments/" + essay + "/submissions/" + studentId + "/grade")).hasStatusOk();
        assertThat(queuedUsers()).containsExactly(UUID.fromString(studentId));
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"AWAITING_GRADING","grade":{"ungraded":1}}""");
    }

    /** ★ Vencer sin entregar una tarea que no es obligatoria también resuelve la nota: el barrido encola a quien no entregó. */
    @Test
    void closingAnOptionalTaskWithoutSubmissionEnqueues() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String essay = assignment("Ensayo");
        String optional = assignment("Opcional", 10, now.plus(1, ChronoUnit.HOURS));
        required(optional, false);
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        assertThat(sweep(now)).isZero();   // primer uso: empieza a contar desde ahora
        submitAndGrade(essay, 9);
        clearQueue();
        assertThat(me()).hasStatusOk().bodyJson().extractingPath("$.approval").isEqualTo("IN_PROGRESS");

        Instant later = now.plus(2, ChronoUnit.HOURS);
        doReturn(later).when(clock).now();
        assertThat(sweep(later)).isEqualTo(1);
        assertThat(queuedUsers()).containsExactly(UUID.fromString(studentId));
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"NOT_REACHED","grade":{"percent":45,"awaitingSubmission":0}}""");   // 9 de 20
    }

    // ---- la nota mínima por defecto es la del curso; la guardada manda

    @Test
    void theDefaultMinimumGradeIsTheCoursePassingGrade() {
        assertThat(minGrade()).isEqualTo(70);   // institución por defecto: 7 sobre 10

        assertThat(api.put(teacher, base() + "/gradebook/settings", "{\"scale\":10,\"passing\":6}")).hasStatusOk();
        assertThat(minGrade()).isEqualTo(60);
        assertThat(api.put(teacher, base() + "/gradebook/settings", "{\"scale\":100,\"passing\":65.5}")).hasStatusOk();
        assertThat(minGrade()).isEqualTo(66);   // por arriba: nunca por debajo de la nota mínima del curso

        assignment("Ensayo");
        assertThat(configure(teacher, settings(false, true, null, 80, false))).hasStatusOk();
        assertThat(api.put(teacher, base() + "/gradebook/settings", "{\"scale\":10,\"passing\":5}")).hasStatusOk();
        assertThat(minGrade()).isEqualTo(80);
    }

    // ---- ayudas

    MvcTestResult me() { return api.get(student, certificate() + "/me"); }

    int minGrade() { return TenantApi.<Integer>json(api.get(teacher, certificate()), "$.minGradePercent"); }

    String structure() { return base() + "/gradebook/structure"; }

    String rootId() { return TenantApi.json(api.get(teacher, structure()), "$.root.id"); }

    void required(String itemId, boolean required) {
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/required-for-certificate", "{\"required\":%s}".formatted(required)))
                .hasStatusOk();
    }

    void submitAndGrade(String task, int points) {
        assertThat(api.put(student, base() + "/assignments/" + task + "/submission", "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}"))
                .hasStatusOk();
        grade(task, points);
    }

    void grade(String task, int points) {
        assertThat(api.put(teacher, base() + "/assignments/" + task + "/submissions/" + studentId + "/grade", "{\"points\":" + points + "}"))
                .hasStatusOk();
    }

    /** Ítem manual de la raíz (nace oculto); devuelve el id de su fila. */
    String manual(String name, int max) {
        MvcTestResult r = api.post(teacher, structure() + "/items",
                "{\"categoryId\":null,\"source\":\"MANUAL\",\"name\":\"%s\",\"maxPoints\":%d}".formatted(name, max));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..items[?(@.name=='" + name + "')].id").get(0);
    }

    void publish(String itemId) {
        assertThat(api.put(teacher, structure() + "/items/" + itemId + "/publication", "{\"published\":true}")).hasStatusOk();
    }

    MvcTestResult cell(String itemId, String userId, String points) {
        return api.put(teacher, base() + "/gradebook/cells", "{\"itemId\":\"%s\",\"userId\":\"%s\",\"points\":%s,\"version\":0}"
                .formatted(itemId, userId, points));
    }

    /** Exonera a la persona en una tarea ({@code activityItemId}) o en un ítem manual ({@code itemId}), según de qué sea el id. */
    MvcTestResult exempt(String id, String userId) {
        boolean task = sql(j -> j.queryForObject("SELECT count(*) FROM assignment_activity WHERE item_id = ?::uuid", Long.class, id)) > 0;
        return api.put(teacher, base() + "/gradebook/cells/exempt", "{\"%s\":\"%s\",\"userId\":\"%s\",\"exempt\":true,\"reason\":\"Viaje\",\"version\":0}"
                .formatted(task ? "activityItemId" : "itemId", id, userId));
    }

    List<UUID> queuedUsers() { return sql(j -> j.queryForList("SELECT user_id FROM certificate_check ORDER BY user_id", UUID.class)); }

    int sweep(Instant now) { return TenantContext.runAs(t.tenantId(), () -> jobs.sweepClosedAssignments(now)); }

    void clearQueue() { sql(j -> j.update("DELETE FROM certificate_check")); }

    <T> T sql(Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }
}
