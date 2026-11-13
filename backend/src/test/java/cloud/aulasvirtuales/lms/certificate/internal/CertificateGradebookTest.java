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
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * El certificado lee la nota oficial del calificador (spec frente E §10, ADR-0115): la de «Mis notas», solo con lo publicado y sobre
 * todas las tareas del curso (★); una exoneración cuenta como completada para la participación; solo los cambios de nota de UNA persona
 * la encolan (ADR-0113), nunca publicar o cerrar; la nota mínima por defecto es la del curso.
 */
@Import(TemplateFlowTest.MemoryStorage.class)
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

    // ---- Ruling 8 (revisado): una plantilla guardada después no cambia la nota de un curso que nunca abrió su libro (spec §5)

    @Test
    void aTemplateSavedLaterKeepsTheCertificateGradeOfAnUntouchedCourse() {
        String essay = assignment("Ensayo");
        String quiz = assignment("Quiz", 10, Instant.parse("2099-02-01T12:00:00Z"));
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        submitAndGrade(essay, 9);
        submitAndGrade(quiz, 6);   // 15 de 20 = 75 %
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"QUALIFIED","grade":{"percent":75}}""");

        // con la plantilla en memoria el Quiz caería en el Trimestre 1 (100 %) y el Ensayo quedaría al 0 %: 60 %, no alcanza
        assertThat(api.put(admin, "/api/tenant/grading/template", "{\"editable\":true,\"nodes\":[{\"kind\":\"BLOCK\",\"name\":\"Trimestre 1\","
                + "\"method\":\"SUM\",\"weight\":100,\"startsOn\":\"2099-01-01\",\"endsOn\":\"2099-06-30\",\"children\":[]}]}")).hasStatusOk();
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"QUALIFIED","grade":{"percent":75}}""");
        assertThat(api.get(teacher, certificate() + "/participants")).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"rows":[{"userId":"%s","grade":{"percent":75},"approval":"QUALIFIED"}]}""".formatted(studentId));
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
        String essay = assignment("Ensayo");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        String oral = manual("Oral", 10);

        assertThat(cell(oral, studentId, "7")).hasStatusOk();
        assertThat(queuedUsers()).containsExactly(UUID.fromString(studentId));

        clearQueue();
        assertThat(exempt(oral, other)).hasStatusOk();   // exonerar también es un cambio de la persona
        assertThat(queuedUsers()).containsExactly(UUID.fromString(other));

        clearQueue();
        assertThat(exempt(essay, studentId)).hasStatusOk();   // también en la celda de una tarea
        assertThat(queuedUsers()).containsExactly(UUID.fromString(studentId));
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
        assertThat(api.post(teacher, base() + "/gradebook/blocks/" + block + "/reopen", "{\"reason\":\"Revisión\"}")).hasStatusOk();
        assertThat(api.post(teacher, base() + "/gradebook/close", "{}")).hasStatusOk();
        assertThat(queuedUsers()).isEmpty();
    }

    /** Cerrar un bloque en todos los cursos de un periodo (acción de la institución) tampoco encola a nadie. */
    @Test
    void closingABlockAcrossAPeriodEnqueuesNobody() {
        assertThat(api.put(admin, "/api/tenant/grading/template", "{\"editable\":true,\"nodes\":[{\"kind\":\"BLOCK\",\"name\":\"T1\","
                + "\"method\":\"SUM\",\"weight\":100,\"startsOn\":\"2000-01-01\",\"endsOn\":\"2099-12-31\",\"children\":[]}]}")).hasStatusOk();
        String template = TenantApi.json(api.get(admin, "/api/tenant/grading/template"), "$.nodes[0].id");
        String course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CER2\",\"fullName\":\"Certificado 2\"}"), "$.id");
        String other = "/api/tenant/courses/" + course;
        assertThat(api.post(admin, other + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(studentId))).hasStatus(201);
        assertThat(api.put(admin, other + "/certificate", settings(true, false, null, 70, false))).hasStatusOk();
        String block = TenantApi.<List<String>>json(api.get(admin, other + "/gradebook/structure"),
                "$.root.categories[?(@.templateBlockId=='" + template + "')].id").get(0);
        MvcTestResult item = api.post(admin, other + "/gradebook/structure/items",
                "{\"categoryId\":\"%s\",\"source\":\"MANUAL\",\"name\":\"Oral\",\"maxPoints\":10}".formatted(block));
        assertThat(item).hasStatus(201);
        String oral = TenantApi.<List<String>>json(item, "$..items[?(@.name=='Oral')].id").get(0);
        assertThat(api.put(admin, other + "/gradebook/cells", "{\"itemId\":\"%s\",\"userId\":\"%s\",\"points\":7,\"version\":0}"
                .formatted(oral, studentId))).hasStatusOk();
        assertThat(queuedUsers()).containsExactly(UUID.fromString(studentId));   // la cola funciona en ese curso
        clearQueue();
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"2099\"}"), "$.id");
        assertThat(api.patch(admin, other, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();

        MvcTestResult r = api.post(admin, "/api/tenant/grading/periods/" + period + "/close-block", "{\"templateBlockId\":\"" + template + "\"}");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.closed")).containsExactly(course);
        assertThat(queuedUsers()).isEmpty();
    }

    // ---- ADR-0112 por tarea: una obligatoria no completada solo queda resuelta si está cerrada sin entrega

    /** A entregada sin calificar y B obligatoria abierta sin entrega: «en curso», no «calificando» (como antes del calificador). */
    @Test
    void anOpenRequiredTaskComesBeforeAwaitingGrading() {
        String a = assignment("A");
        assignment("B");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        assertThat(api.put(student, base() + "/assignments/" + a + "/submission", "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}"))
                .hasStatusOk();
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"IN_PROGRESS","requiredDone":1,"requiredTotal":2,"grade":{"ungraded":1}}""");
    }

    /** Ruling 3: una obligatoria abierta en un hijo al 0 % no cuenta ni deja pendiente la nota, pero sigue sin resolver para la aprobación. */
    @Test
    void anOpenRequiredTaskInAZeroPercentBlockKeepsTheApprovalInProgress() {
        percentRoot();
        String t1 = block("Trimestre 1", "2000-01-01", "2050-12-31");
        String t2 = block("Trimestre 2", "2051-01-01", "2099-12-31");
        assertThat(api.put(teacher, structure() + "/weights", "{\"parentId\":null,\"weights\":[{\"id\":\"%s\",\"weight\":100.00},{\"id\":\"%s\",\"weight\":0.00}]}"
                .formatted(t1, t2))).hasStatusOk();
        String essay = assignment("Ensayo", 10, Instant.parse("2049-06-01T12:00:00Z"));
        assignment("Final", 10, Instant.parse("2098-06-01T12:00:00Z"));
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        submitAndGrade(essay, 9);

        assertThat(api.get(student, base() + "/gradebook/me")).hasStatusOk().bodyJson().extractingPath("$.official.definitive").isEqualTo(true);
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"IN_PROGRESS","requiredDone":1,"requiredTotal":2,"pending":[{"title":"Final"}],"grade":{"percent":90}}""");
    }

    /** Ruling 24: una tarea que llega por su fecha a un bloque ya cerrado no cuenta hasta reabrirlo, pero obligatoria y abierta frena. */
    @Test
    void anOpenRequiredTaskAddedAfterTheCloseKeepsTheApprovalInProgress() {
        percentRoot();
        String t1 = block("Trimestre 1", "2000-01-01", "2099-12-31");
        assertThat(api.put(teacher, structure() + "/weights", "{\"parentId\":null,\"weights\":[{\"id\":\"%s\",\"weight\":100.00}]}"
                .formatted(t1))).hasStatusOk();
        String essay = assignment("Ensayo", 10, Instant.parse("2049-06-01T12:00:00Z"));
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        submitAndGrade(essay, 9);
        assertThat(api.post(teacher, base() + "/gradebook/blocks/" + t1 + "/close", "{}")).hasStatusOk();
        assertThat(me()).hasStatusOk().bodyJson().extractingPath("$.approval").isEqualTo("QUALIFIED");

        assignment("Tardía", 10, Instant.parse("2098-06-01T12:00:00Z"));
        assertThat(api.get(teacher, base() + "/gradebook")).hasStatusOk().bodyJson()
                .extractingPath("$.columns[?(@.name=='Tardía')].addedAfterClose").asArray().containsExactly(true);
        assertThat(api.get(student, base() + "/gradebook/me")).hasStatusOk().bodyJson().extractingPath("$.official.definitive").isEqualTo(true);
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"IN_PROGRESS","requiredDone":1,"requiredTotal":2,"pending":[{"title":"Tardía"}],"grade":{"percent":90}}""");
    }

    /**
     * Ruling 43: con el curso cerrado, una obligatoria que la foto de la raíz congeló sin entrega queda resuelta para la aprobación (el
     * cierre del curso es definitivo) aunque siga abierta en la tarea; la foto de un bloque sola no la resuelve (Ruling 34).
     */
    @Test
    void aRequiredTaskFrozenMissedByTheCourseCloseIsResolvedButNotByABlockClose() {
        percentRoot();
        String t1 = block("Trimestre 1", "2000-01-01", "2099-12-31");
        assertThat(api.put(teacher, structure() + "/weights", "{\"parentId\":null,\"weights\":[{\"id\":\"%s\",\"weight\":100.00}]}"
                .formatted(t1))).hasStatusOk();
        String essay = assignment("Ensayo", 10, Instant.parse("2098-06-01T12:00:00Z"));
        assignment("Quiz", 10, Instant.parse("2098-06-01T12:00:00Z"));          // obligatoria, abierta y sin entrega
        assertThat(configure(teacher, settings(false, true, null, 40, false))).hasStatusOk();
        submitAndGrade(essay, 9);
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"IN_PROGRESS","requiredDone":1,"requiredTotal":2,"pending":[{"title":"Quiz"}]}""");

        assertThat(api.post(teacher, base() + "/gradebook/blocks/" + t1 + "/close", "{}")).hasStatusOk();   // el Quiz queda en 0 en la foto
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"IN_PROGRESS","requiredDone":1,"requiredTotal":2,"grade":{"percent":45}}""");

        assertThat(api.post(teacher, base() + "/gradebook/close", "{}")).hasStatusOk();
        assertThat(me()).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"QUALIFIED","requiredDone":1,"requiredTotal":2,"pending":[{"title":"Quiz"}],"grade":{"percent":45}}""");

        // reabrir el curso devuelve la regla de la tarea
        assertThat(api.post(teacher, base() + "/gradebook/reopen", "{\"reason\":\"Revisión\"}")).hasStatusOk();
        assertThat(me()).hasStatusOk().bodyJson().extractingPath("$.approval").isEqualTo("IN_PROGRESS");
    }

    // ---- regenerar conserva la nota con la que se emitió (Ruling 33)

    @Test
    void regeneratingKeepsTheGradeItWasIssuedWith() {
        String essay = assignment("Ensayo");
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk();
        submitAndGrade(essay, 9);
        MvcTestResult issued = api.post(teacher, certificate() + "/issue", "{\"userId\":\"%s\",\"type\":\"APPROVAL\",\"note\":null}".formatted(studentId));
        assertThat(issued).hasStatus(201);
        String id = TenantApi.json(issued, "$.id");
        assertThat(printedGrade(id)).isEqualTo(90);

        // la nota cambia (y con ella la definición: un ítem manual publicado) y se regenera, sola y en bloque
        grade(essay, 7);
        String oral = manual("Oral", 10);
        publish(oral);
        assertThat(cell(oral, studentId, "1")).hasStatusOk();
        assertThat(me()).hasStatusOk().bodyJson().extractingPath("$.grade.percent").isEqualTo(40);
        assertThat(api.post(teacher, certificate() + "/certificates/" + id + "/regenerate", "{}")).hasStatusOk();
        assertThat(printedGrade(id)).isEqualTo(90);
        assertThat(api.post(teacher, certificate() + "/orders", "{\"kind\":\"REGENERATE\"}")).hasStatus(202);
        TenantContext.runAs(t.tenantId(), () -> jobs.processOrders(50));
        assertThat(this.<Boolean>sql(j -> j.queryForObject("SELECT regenerated_at IS NOT NULL FROM certificate WHERE id = ?::uuid", Boolean.class, id)))
                .isTrue();
        assertThat(printedGrade(id)).isEqualTo(90);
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

    /** Si la institución no deja cambiar la escala ni la nota mínima, rige la suya (el ajuste del curso deja de aplicarse, Ruling 19). */
    @Test
    void theDefaultMinimumGradeIsTheInstitutionsWhenCoursesMayNotOverride() {
        assertThat(api.put(teacher, base() + "/gradebook/settings", "{\"scale\":10,\"passing\":6}")).hasStatusOk();
        assertThat(minGrade()).isEqualTo(60);
        assertThat(api.put(admin, "/api/tenant/grading/scheme", "{\"scale\":100,\"passing\":75,\"courseMayOverride\":false,\"bands\":[]}"))
                .hasStatusOk();
        assertThat(minGrade()).isEqualTo(75);
    }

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

    void percentRoot() {
        assertThat(api.put(teacher, structure() + "/categories/" + rootId(), "{\"name\":\"Certificado 1\",\"method\":\"PERCENT\"}")).hasStatusOk();
    }

    String block(String name, String startsOn, String endsOn) {
        MvcTestResult r = api.post(teacher, structure() + "/categories",
                "{\"parentId\":null,\"kind\":\"BLOCK\",\"name\":\"%s\",\"method\":\"SUM\",\"startsOn\":\"%s\",\"endsOn\":\"%s\"}"
                        .formatted(name, startsOn, endsOn));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..categories[?(@.name=='" + name + "')].id").get(0);
    }

    Integer printedGrade(String certificateId) {
        return sql(j -> j.queryForObject("SELECT (snapshot ->> 'gradePercent')::int FROM certificate WHERE id = ?::uuid", Integer.class, certificateId));
    }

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
