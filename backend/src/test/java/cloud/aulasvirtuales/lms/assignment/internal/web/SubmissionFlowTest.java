package cloud.aulasvirtuales.lms.assignment.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

import cloud.aulasvirtuales.lms.assignment.AssignmentFlowSupport;
import cloud.aulasvirtuales.lms.assignment.AssignmentSubmitted;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentClock;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

/** Entrega del estudiante: texto, enlace y archivos; ventana, bloqueo, visibilidad y limpieza de archivos reemplazados. */
@RecordApplicationEvents
class SubmissionFlowTest extends AssignmentFlowSupport {

    @MockitoSpyBean AssignmentClock clock;
    @Autowired ApplicationEvents events;

    private static String iso(long minutesFromNow) {
        return Instant.now().plus(minutesFromNow, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private boolean completed(String token, String item) {
        List<Boolean> done = TenantApi.json(api.get(token, "/api/tenant/courses/" + courseId + "/progress"),
                "$.items[?(@.itemId=='" + item + "')].completed");
        return !done.isEmpty() && done.get(0);
    }

    @Test
    void textSubmissionCompletesTheItemAndReplaceKeepsSubmittedAt() {
        String item = published(cfg());
        assertThat(completed(student, item)).isFalse();
        Instant t0 = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        doReturn(t0).when(clock).now();

        var first = submitText(student, item, "  Mi primer ensayo  ");
        assertThat(first).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(first, "$.late")).isFalse();
        assertThat(TenantApi.<String>json(first, "$.text")).isEqualTo("Mi primer ensayo");
        assertThat(TenantApi.<String>json(first, "$.userId")).isEqualTo(studentId.toString());
        String submittedAt = TenantApi.json(first, "$.submittedAt");
        assertThat(completed(student, item)).isTrue();
        assertThat(events.stream(AssignmentSubmitted.class).count()).isEqualTo(1);
        AssignmentSubmitted ev = events.stream(AssignmentSubmitted.class).findFirst().orElseThrow();
        assertThat(ev.itemId().toString()).isEqualTo(item);
        assertThat(ev.userId()).isEqualTo(studentId);
        assertThat(ev.late()).isFalse();

        doReturn(t0.plusSeconds(5)).when(clock).now();
        var second = submitText(student, item, "Versión corregida");
        assertThat(second).hasStatusOk();
        assertThat(TenantApi.<String>json(second, "$.submittedAt")).isEqualTo(submittedAt);
        assertThat(Instant.parse(TenantApi.json(second, "$.updatedAt"))).isAfter(Instant.parse(submittedAt));
        assertThat(TenantApi.<String>json(second, "$.text")).isEqualTo("Versión corregida");
        assertThat(completed(student, item)).isTrue();

        var mine = api.get(student, assignment(item));
        assertThat(TenantApi.<String>json(mine, "$.submission.text")).isEqualTo("Versión corregida");
        assertThat(api.get(student2, assignment(item))).hasStatusOk();
        assertThat(AssignmentFlowSupport.<Object>field(api.get(student2, assignment(item)), "$.submission")).isNull();
        assertThat(TenantApi.<Integer>json(api.get(teacher, assignment(item)), "$.pendingToGrade")).isEqualTo(1);
    }

    @Test
    void pendingToGradeCountsOnlyEnrolledStudents() {
        String item = published(cfg());
        UUID leaverId = UUID.fromString(api.createUser(admin, "saliente"));
        String enrollmentId = enrol(leaverId, "student");
        String leaver = api.login("saliente", "ClaveUser123");
        assertThat(submitText(leaver, item, "mi entrega")).hasStatusOk();
        assertThat(submitText(student, item, "otra")).hasStatusOk();
        assertThat(TenantApi.<Integer>json(api.get(teacher, assignment(item)), "$.pendingToGrade")).isEqualTo(2);

        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrollmentId)).hasStatus(204);
        // la cabecera coincide con la lista «Por calificar» (solo matriculados)
        assertThat(TenantApi.<Integer>json(api.get(teacher, assignment(item)), "$.pendingToGrade")).isEqualTo(1);
        var pending = api.get(teacher, assignment(item) + "/submissions?status=pending");
        assertThat(TenantApi.<java.util.List<String>>json(pending, "$.items[*].userId")).containsExactly(studentId.toString());
    }

    @Test
    void contentRulesAreEnforced() {
        Map<String, Object> body = cfg();
        body.put("maxWords", 3);
        body.put("acceptLink", true);
        String item = published(body);
        assertThat(submitText(student, item, "uno dos tres cuatro")).hasStatus(422);
        assertThat(submitText(student, item, "uno dos tres")).hasStatusOk();
        assertThat(submitText(student, item, "uno dos tres cuatro")).hasStatus(422);       // NBSP también separa
        assertThat(submitText(student, item, "   ")).hasStatus(422);                                    // vacío
        assertThat(submitText(student, item, "  ")).hasStatus(422);
        assertThat(submit(student, item, null, null, List.of())).hasStatus(422);

        var http = submit(student, item, null, "http://example.com/x", List.of());
        assertThat(http).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("LINK_INVALID");
        assertThat(submit(student, item, null, "https://u:p@example.com/x", List.of())).hasStatus(422);
        var ok = submit(student, item, null, "https://example.com/x", List.of());
        assertThat(ok).hasStatusOk();
        assertThat(TenantApi.<String>json(ok, "$.linkUrl")).isEqualTo("https://example.com/x");
    }

    @Test
    void typesNotEnabledAreRejected() {
        Map<String, Object> body = cfg();
        body.put("acceptLink", false);
        body.put("acceptFiles", false);
        String item = published(body);
        assertThat(submit(student, item, null, "https://example.com", List.of()))
                .hasStatus(422);
        assertThat(submit(student, item, "texto", "https://example.com", List.of())).hasStatus(422);
        assertThat(api.post(student, assignment(item) + "/attachments", "{\"filename\":\"a.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":3}"))
                .hasStatus(422);

        Map<String, Object> noText = cfg();
        noText.put("acceptText", false);
        String item2 = published(noText);
        assertThat(submitText(student, item2, "hola")).hasStatus(422);
        assertThat(submit(student, item2, null, "https://example.com", List.of())).hasStatusOk();
    }

    @Test
    void windowRules() {
        Map<String, Object> notOpen = cfg();
        notOpen.put("openAt", iso(60));
        assertThat(submitText(student, published(notOpen), "hola")).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("ASSIGNMENT_CLOSED");

        Map<String, Object> late = cfg();
        late.put("dueAt", iso(-60));
        String lateItem = published(late);
        var r = submitText(student, lateItem, "tarde");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.late")).isTrue();
        assertThat(completed(student, lateItem)).isTrue();

        Map<String, Object> closed = cfg();
        closed.put("dueAt", iso(-120));
        closed.put("cutoffAt", iso(-60));
        assertThat(submitText(student, published(closed), "tarde")).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("ASSIGNMENT_CLOSED");
    }

    @Test
    void lateStaysLateAndOnTimeBecomesLateWhenReplacedAfterDue() {
        Instant due = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        Map<String, Object> body = cfg();
        body.put("dueAt", due.toString());
        String item = published(body);
        assertThat(TenantApi.<Boolean>json(submitText(student, item, "a tiempo"), "$.late")).isFalse();
        doReturn(due.plusSeconds(1)).when(clock).now();
        var r = submitText(student, item, "ya tarde");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.late")).isTrue();
        doReturn(due.minusSeconds(10)).when(clock).now();
        assertThat(TenantApi.<Boolean>json(submitText(student, item, "otra vez"), "$.late")).isTrue();   // no se des-marca
        doReturn(due).when(clock).now();
        assertThat(TenantApi.<String>json(api.get(student, assignment(item)), "$.window")).isEqualTo("OPEN");   // el instante exacto no es tardío
    }

    @Test
    void gradedSubmissionIsLocked() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        tenantSql(j -> j.update("UPDATE assignment_submission SET points = 7, graded_at = now() WHERE item_id = ?::uuid", item));
        assertThat(submitText(student, item, "cambio")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("ASSIGNMENT_LOCKED");
        var mine = api.get(student, assignment(item));
        assertThat(TenantApi.<Number>json(mine, "$.submission.points").doubleValue()).isEqualTo(7.0);
        assertThat(AssignmentFlowSupport.<Object>field(mine, "$.submission.gradedAt")).isNotNull();
        assertThat(TenantApi.<Integer>json(api.get(teacher, assignment(item)), "$.pendingToGrade")).isZero();
    }

    @Test
    void filesAreReplacedAndOldOnesDeleted() {
        Map<String, Object> body = cfg();
        body.put("maxFiles", 2);
        String item = published(body);
        String a = uploadFile(student, item, "a.pdf");
        String b = uploadFile(student, item, "b.pdf");
        var first = submit(student, item, null, null, List.of(a, b));
        assertThat(first).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(first, "$.files[*].assetId")).containsExactly(a, b);
        assertThat(TenantApi.<List<String>>json(first, "$.files[*].filename")).containsExactly("a.pdf", "b.pdf");
        assertThat(completed(student, item)).isTrue();

        String c = uploadFile(student, item, "c.pdf");
        var second = submit(student, item, null, null, List.of(c, a));
        assertThat(second).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(second, "$.files[*].assetId")).containsExactly(c, a);
        assertThat(assetExists(b)).isFalse();
        assertThat(objectExists(b)).isFalse();          // el objeto de S3 sale tras el commit
        assertThat(objectExists(a)).isTrue();
        assertThat(assetExists(a)).isTrue();
        assertThat(assetExists(c)).isTrue();

        var third = submitText(student, item, "ahora solo texto");
        assertThat(third).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(third, "$.files[*]")).isEmpty();
        assertThat(assetExists(a)).isFalse();
        assertThat(assetExists(c)).isFalse();
    }

    @Test
    void fileLimitsAndOwnership() {
        Map<String, Object> body = cfg();
        body.put("maxFiles", 1);
        body.put("maxFileBytes", 20);
        String item = published(body);
        String a = uploadFile(student, item, "a.pdf", "12345".getBytes());
        String b = uploadFile(student, item, "b.pdf", "12345".getBytes());
        assertThat(submit(student, item, null, null, List.of(a, b))).hasStatus(422);          // más de maxFiles
        assertThat(submit(student, item, null, null, List.of(a, a))).hasStatus(422);          // repetido

        // el ticket ya rechaza lo que supera el tope de la tarea
        assertThat(api.post(student, assignment(item) + "/attachments",
                "{\"filename\":\"grande.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":21}")).hasStatus(422);

        // asset ajeno, de otro propósito, inexistente o sin completar
        assertThat(submit(student2, item, null, null, List.of(a))).hasStatus(422);
        UUID forum = directAsset(studentId, "foro.pdf", AssetPurpose.FORUM_ATTACHMENT);
        assertThat(submit(student, item, null, null, List.of(forum.toString()))).hasStatus(422);
        assertThat(submit(student, item, null, null, List.of(UUID.randomUUID().toString()))).hasStatus(422);
        var pending = api.post(student, assignment(item) + "/attachments",
                "{\"filename\":\"p.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":5}");
        assertThat(submit(student, item, null, null, List.of(TenantApi.<String>json(pending, "$.assetId")))).hasStatus(422);
        assertThat(submit(student, item, null, null, List.of(a))).hasStatusOk();
        // nada de lo anterior tocó la entrega ni el asset
        assertThat(assetExists(a)).isTrue();
    }

    @Test
    void anAssetCannotBeUsedByTwoSubmissions() {
        String one = published(cfg());
        String two = published(cfg());
        String a = uploadFile(student, one, "a.pdf");
        assertThat(submit(student, one, null, null, List.of(a))).hasStatusOk();
        assertThat(submit(student, two, null, null, List.of(a))).hasStatus(422);
    }

    @Test
    void completeRequiresOwnerAndPurpose() {
        String item = published(cfg());
        var r = api.post(student, assignment(item) + "/attachments",
                "{\"filename\":\"a.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":5}");
        assertThat(r).hasStatus(201);
        String assetId = TenantApi.json(r, "$.assetId");
        assertThat(api.post(student2, assignment(item) + "/attachments/" + assetId + "/complete", "{}")).hasStatus(404);
        UUID forum = directAsset(studentId, "foro.pdf", AssetPurpose.FORUM_ATTACHMENT);
        assertThat(api.post(student, assignment(item) + "/attachments/" + forum + "/complete", "{}")).hasStatus(404);
        assertThat(api.post(outsider, assignment(item) + "/attachments", "{\"filename\":\"a.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":5}"))
                .hasStatus(404);
        assertThat(api.post(teacher, assignment(item) + "/attachments", "{\"filename\":\"a.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":5}"))
                .hasStatus(403);
    }

    @Test
    void nullAssetIdIsAValidationErrorNotADuplicate() {
        String item = published(cfg());
        String a = uploadFile(student, item, "a.pdf");
        var r = api.put(student, assignment(item) + "/submission", "{\"assetIds\":[\"%s\",null]}".formatted(a));
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
    }

    @Test
    void ticketsAreRefusedOutsideTheWindowOrWhenGraded() {
        String ticket = "{\"filename\":\"a.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":5}";
        Map<String, Object> notOpen = cfg();
        notOpen.put("openAt", iso(60));
        String early = published(notOpen);
        assertThat(api.post(student, assignment(early) + "/attachments", ticket)).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("ASSIGNMENT_CLOSED");

        Map<String, Object> closed = cfg();
        closed.put("dueAt", iso(-120));
        closed.put("cutoffAt", iso(-60));
        assertThat(api.post(student, assignment(published(closed)) + "/attachments", ticket)).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("ASSIGNMENT_CLOSED");

        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        tenantSql(j -> j.update("UPDATE assignment_submission SET points = 7, graded_at = now() WHERE item_id = ?::uuid", item));
        assertThat(api.post(student, assignment(item) + "/attachments", ticket)).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("ASSIGNMENT_LOCKED");
        assertThat(api.post(student2, assignment(item) + "/attachments", ticket)).hasStatus(201);   // otra persona no está bloqueada
    }

    @Test
    void scheduledItemIsHiddenFromStudents() {
        String item = createDraft(section("Unidad", true), cfg());
        assertThat(api.put(teacher, "/api/tenant/items/" + item + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(iso(120)))).hasStatusOk();
        assertThat(api.get(student, assignment(item))).hasStatus(404);
        assertThat(submitText(student, item, "hola")).hasStatus(404);
        assertThat(api.get(teacher, assignment(item))).hasStatusOk();
    }

    @Test
    void teacherOfAnotherCourseCannotTouchIt() {
        String item = published(cfg());
        UUID other = UUID.fromString(api.createUser(admin, "profe2"));
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"OTRO\",\"fullName\":\"Otro\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + otherCourse + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(other))).hasStatus(201);
        String foreign = api.login("profe2", "ClaveUser123");
        // no ve el curso: 404 en lectura, edición y entrega; al crear, el curso existe pero no puede editarlo: 403
        assertThat(api.get(foreign, assignment(item))).hasStatus(404);
        assertThat(api.patch(foreign, assignment(item), "{\"title\":\"x\"}")).hasStatus(404);
        assertThat(submitText(foreign, item, "hola")).hasStatus(404);
        assertThat(create(foreign, section("Otra", true), cfg())).hasStatus(403);
        // y el ítem de un curso no se alcanza por la ruta de otro curso (aunque el docente edite ese otro curso)
        assertThat(api.get(foreign, "/api/tenant/courses/" + otherCourse + "/assignments/" + item)).hasStatus(404);
    }

    @Test
    void submitAfterTheItemWasDeletedIs404() {
        String item = published(cfg());
        assertThat(submitText(student, item, "antes")).hasStatusOk();
        assertThat(api.delete(teacher, "/api/tenant/items/" + item)).hasStatus(204);
        assertThat(submitText(student, item, "después")).hasStatus(404);
        assertThat(submitText(student2, item, "primera")).hasStatus(404);
    }

    @Test
    void whoCanSubmit() {
        String item = published(cfg());
        assertThat(submitText(teacher, item, "soy docente")).hasStatus(403);
        assertThat(submitText(admin, item, "soy admin")).hasStatus(403);
        assertThat(submitText(outsider, item, "no matriculada")).hasStatus(404);   // sin course:view: ni siquiera ve la tarea
        assertThat(submitText(student, UUID.randomUUID().toString(), "x")).hasStatus(404);

        String draft = createDraft(section("Otra", true), cfg());
        assertThat(submitText(student, draft, "borrador")).hasStatus(404);
    }
}
