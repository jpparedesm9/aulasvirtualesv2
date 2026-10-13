package cloud.aulasvirtuales.lms.assignment.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.assignment.AssignmentFlowSupport;
import cloud.aulasvirtuales.lms.assignment.AssignmentGraded;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Panel de entregas del docente: lista, detalle, calificar, devolver y aviso de nota. */
@RecordApplicationEvents
class GradingFlowTest extends AssignmentFlowSupport {

    @Autowired ApplicationEvents events;

    private static String iso(long minutesFromNow) {
        return Instant.now().plus(minutesFromNow, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private String subs(String item) { return assignment(item) + "/submissions"; }

    private String sub(String item, UUID user) { return subs(item) + "/" + user; }

    private MvcTestResult grade(String token, String item, UUID user, Object points, String feedback) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("points", points);
        m.put("feedback", feedback);
        return api.put(token, sub(item, user) + "/grade", json(m));
    }

    private List<String> statuses(String token, String item, String query) {
        var r = api.get(token, subs(item) + query);
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.items[*].status");
    }

    private List<String> graded(String token) {
        return TenantApi.json(api.get(token, "/api/tenant/notifications"), "$.items[?(@.type=='assignment.graded')].link");
    }

    @Test
    void listCoversEnrolledStudentsOnlyAndIsRestrictedToEditors() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();

        var r = api.get(teacher, subs(item));
        assertThat(r).hasStatusOk();
        List<String> ids = TenantApi.json(r, "$.items[*].userId");
        assertThat(ids).containsExactlyInAnyOrder(studentId.toString(), student2Id.toString());   // sin la docente ni la visita
        assertThat(TenantApi.<List<String>>json(r, "$.items[?(@.userId=='" + studentId + "')].status").get(0)).isEqualTo("SUBMITTED");
        assertThat(TenantApi.<List<String>>json(r, "$.items[?(@.userId=='" + student2Id + "')].status").get(0)).isEqualTo("NOT_SUBMITTED");
        // orden alfabético por nombre (alumna < alumno2 por el id, mismo prefijo): estable
        assertThat(TenantApi.<String>json(r, "$.items[0].displayName")).isNotBlank();
        assertThat(AssignmentFlowSupport.<Object>field(r, "$.nextCursor")).isNull();

        assertThat(api.get(student, subs(item))).hasStatus(403);
        assertThat(api.get(outsider, subs(item))).hasStatus(404);
        assertThat(api.get(teacher, subs(item) + "?status=raro")).hasStatus(422);
        assertThat(api.get(teacher, subs(item) + "?cursor=%25%25")).hasStatus(422);
    }

    @Test
    void paginationIsStableByCursor() {
        String item = published(cfg());
        var first = api.get(teacher, subs(item) + "?limit=1");
        assertThat(first).hasStatusOk();
        List<String> one = TenantApi.json(first, "$.items[*].userId");
        assertThat(one).hasSize(1);
        String cursor = TenantApi.json(first, "$.nextCursor");
        var second = api.get(teacher, subs(item) + "?limit=1&cursor=" + cursor);
        assertThat(second).hasStatusOk();
        List<String> two = TenantApi.json(second, "$.items[*].userId");
        assertThat(two).hasSize(1).doesNotContainAnyElementsOf(one);
        assertThat(AssignmentFlowSupport.<Object>field(second, "$.nextCursor")).isNull();
    }

    @Test
    void lateIsMarkedGradedReplacesItAndPendingFilters() {
        Map<String, Object> body = cfg();
        body.put("dueAt", iso(-60));
        String item = published(body);
        assertThat(submitText(student, item, "tarde")).hasStatusOk();
        assertThat(submitText(student2, item, "tambien tarde")).hasStatusOk();
        assertThat(statuses(teacher, item, "")).containsOnly("LATE");

        assertThat(grade(teacher, item, studentId, 7, null)).hasStatusOk();
        var r = api.get(teacher, subs(item));
        assertThat(TenantApi.<List<String>>json(r, "$.items[?(@.userId=='" + studentId + "')].status").get(0)).isEqualTo("GRADED");
        assertThat(TenantApi.<List<Number>>json(r, "$.items[?(@.userId=='" + studentId + "')].points").get(0).doubleValue()).isEqualTo(7.0);
        var pending = api.get(teacher, subs(item) + "?status=pending");
        assertThat(TenantApi.<List<String>>json(pending, "$.items[*].userId")).containsExactly(student2Id.toString());
        assertThat(statuses(teacher, item, "?status=GRADED")).containsExactly("GRADED");
    }

    @Test
    void gradeIsVisibleToTheStudentAndLocksResubmission() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        var r = grade(teacher, item, studentId, 8.5, "  Buen trabajo  ");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.feedback")).isEqualTo("Buen trabajo");
        assertThat(TenantApi.<Number>json(r, "$.points").doubleValue()).isEqualTo(8.5);

        var mine = api.get(student, assignment(item));
        assertThat(TenantApi.<Number>json(mine, "$.submission.points").doubleValue()).isEqualTo(8.5);
        assertThat(TenantApi.<String>json(mine, "$.submission.feedback")).isEqualTo("Buen trabajo");
        assertThat(submitText(student, item, "cambio")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("ASSIGNMENT_LOCKED");

        // se puede recalificar
        var again = grade(teacher, item, studentId, 9, null);
        assertThat(again).hasStatusOk();
        assertThat(AssignmentFlowSupport.<Object>field(again, "$.feedback")).isNull();
        assertThat(TenantApi.<Integer>json(api.get(teacher, assignment(item)), "$.pendingToGrade")).isZero();
        assertThat(events.stream(AssignmentGraded.class).count()).isEqualTo(2);
        AssignmentGraded ev = events.stream(AssignmentGraded.class).findFirst().orElseThrow();
        assertThat(ev.userId()).isEqualTo(studentId);
        assertThat(ev.graderId()).isEqualTo(teacherId);
        assertThat(ev.courseId().toString()).isEqualTo(courseId);
        assertThat(ev.itemId().toString()).isEqualTo(item);
        assertThat(ev.points()).isEqualByComparingTo("8.5");
    }

    @Test
    void invalidGradesAndTargets() {
        String item = published(cfg());                              // máximo 10
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        assertThat(grade(teacher, item, studentId, -1, null)).hasStatus(422);
        assertThat(grade(teacher, item, studentId, 10.5, null)).hasStatus(422);
        assertThat(grade(teacher, item, studentId, 7.123, null)).hasStatus(422);        // 3 decimales: no se redondea
        assertThat(grade(teacher, item, studentId, null, null)).hasStatus(422);
        assertThat(grade(teacher, item, studentId, 5, "x".repeat(10001))).hasStatus(422);
        assertThat(grade(teacher, item, studentId, 10, "  ")).hasStatusOk();           // en el borde; feedback en blanco = nulo
        assertThat(AssignmentFlowSupport.<Object>field(api.get(student, assignment(item)), "$.submission.feedback")).isNull();

        assertThat(grade(teacher, item, student2Id, 5, null)).hasStatus(404);          // no entregó
        assertThat(grade(teacher, item, outsiderId, 5, null)).hasStatus(404);          // no matriculado
        assertThat(grade(student, item, studentId, 5, null)).hasStatus(403);
        assertThat(grade(outsider, item, studentId, 5, null)).hasStatus(404);
        assertThat(api.delete(student, sub(item, studentId) + "/grade")).hasStatus(403);
    }

    @Test
    void returningClearsTheGradeAllowsReplacingAndDoesNotNotify() {
        String item = published(cfg());
        assertThat(submitText(student, item, "primero")).hasStatusOk();
        assertThat(grade(teacher, item, studentId, 6, "Mejóralo")).hasStatusOk();
        assertThat(graded(student)).hasSize(1);

        var back = api.delete(teacher, sub(item, studentId) + "/grade");
        assertThat(back).hasStatusOk();
        assertThat(AssignmentFlowSupport.<Object>field(back, "$.points")).isNull();
        assertThat(AssignmentFlowSupport.<Object>field(back, "$.feedback")).isNull();
        assertThat(AssignmentFlowSupport.<Object>field(back, "$.gradedAt")).isNull();
        assertThat(graded(student)).hasSize(1);                                         // devolver no avisa
        assertThat(api.delete(teacher, sub(item, studentId) + "/grade")).hasStatusOk();   // idempotente
        assertThat(api.delete(teacher, sub(item, student2Id) + "/grade")).hasStatus(404);

        assertThat(submitText(student, item, "segundo")).hasStatusOk();
        assertThat(statuses(teacher, item, "?status=pending")).hasSize(1);
    }

    @Test
    void lowerMaxPointsBelowAGradeIsRefused() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        assertThat(grade(teacher, item, studentId, 8, null)).hasStatusOk();
        assertThat(api.patch(teacher, assignment(item), json(Map.of("maxPoints", 5)))).hasStatus(409);
        assertThat(api.patch(teacher, assignment(item), json(Map.of("maxPoints", 8)))).hasStatusOk();
        assertThat(grade(teacher, item, studentId, 8.01, null)).hasStatus(422);
    }

    @Test
    void gradedNoticeGoesToTheStudentWithTheItemLink() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        assertThat(graded(student)).isEmpty();
        assertThat(grade(teacher, item, studentId, 8, null)).hasStatusOk();
        assertThat(graded(student)).containsExactly("/courses/" + courseId + "/learn?item=" + item);
        assertThat(graded(student2)).isEmpty();
        assertThat(graded(teacher)).isEmpty();

        assertThat(grade(teacher, item, studentId, 8, "mismo puntaje, otro comentario")).hasStatusOk();
        assertThat(graded(student)).hasSize(1);                                          // misma nota: no repite el aviso
        assertThat(grade(teacher, item, studentId, 9, null)).hasStatusOk();
        assertThat(graded(student)).hasSize(2);
    }

    @Test
    void detailExposesDownloadsOnlyOfThatSubmissionToEditors() {
        String item = published(cfg());
        String a = uploadFile(student, item, "a.pdf");
        String b = uploadFile(student2, item, "b.pdf");
        assertThat(submit(student, item, "con archivo", null, List.of(a))).hasStatusOk();
        assertThat(submit(student2, item, "otro", null, List.of(b))).hasStatusOk();

        var d = api.get(teacher, sub(item, studentId));
        assertThat(d).hasStatusOk();
        assertThat(TenantApi.<String>json(d, "$.submission.text")).isEqualTo("con archivo");
        assertThat(TenantApi.<List<String>>json(d, "$.files[*].assetId")).containsExactly(a);
        assertThat(TenantApi.<String>json(d, "$.files[0].url")).isNotBlank();
        assertThat(TenantApi.<String>json(d, "$.files[0].filename")).isEqualTo("a.pdf");
        assertThat(TenantApi.<String>json(d, "$.displayName")).isNotBlank();

        assertThat(api.get(student2, sub(item, studentId))).hasStatus(403);
        assertThat(api.get(student, sub(item, studentId))).hasStatus(403);
        assertThat(api.get(outsider, sub(item, studentId))).hasStatus(404);
        var unknown = api.get(teacher, sub(item, UUID.randomUUID()));
        assertThat(unknown).hasStatus(404);
        // la alumna ve su entrega por la vista normal, sin URLs de descarga de nadie más
        assertThat(TenantApi.<String>json(api.get(student, assignment(item)), "$.submission.text")).isEqualTo("con archivo");
    }
}
