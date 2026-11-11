package cloud.aulasvirtuales.lms.assignment.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.assignment.AssignmentFlowSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Un curso cuyo periodo está cerrado es de solo lectura: no se entrega, califica, devuelve ni configura; las lecturas siguen. */
class ReadOnlyCourseAssignmentFlowTest extends AssignmentFlowSupport {

    private String period;

    /** Cierra el periodo del curso; todo el montaje de la tarea y de la primera entrega va antes. */
    private void close() {
        period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        status("CLOSED");
    }

    private void status(String status) {
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"%s\"}".formatted(status))).hasStatusOk();
    }

    private static void readOnly(MvcTestResult r) {
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
    }

    private String sub(String item, UUID user) { return assignment(item) + "/submissions/" + user; }

    private MvcTestResult grade(String token, String item, UUID user, Object points) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("points", points);
        m.put("feedback", "bien");
        return api.put(token, sub(item, user) + "/grade", json(m));
    }

    @Test
    void aStudentCannotSubmitOrUploadInAReadOnlyCourse() {
        String item = published(cfg());
        assertThat(submitText(student, item, "primera")).hasStatusOk();
        String file = uploadFile(student2, item, "a.pdf");              // subida completada antes del cierre
        close();

        readOnly(submitText(student, item, "cambio"));
        readOnly(submitText(student2, item, "nueva"));
        readOnly(submit(student2, item, null, null, List.of(file)));
        readOnly(api.post(student2, assignment(item) + "/attachments",
                "{\"filename\":\"b.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":10}"));
        readOnly(api.post(student2, assignment(item) + "/attachments/" + file + "/complete", "{}"));

        var mine = api.get(student, assignment(item));                  // la entrega anterior sigue intacta
        assertThat(mine).hasStatusOk();
        assertThat(TenantApi.<String>json(mine, "$.submission.text")).isEqualTo("primera");
    }

    @Test
    void aTeacherCannotGradeReturnOrConfigure() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        assertThat(grade(teacher, item, studentId, 7)).hasStatusOk();
        assertThat(submitText(student2, item, "otra")).hasStatusOk();
        String otherSection = section("Nueva", true);
        close();

        readOnly(grade(teacher, item, student2Id, 5));
        readOnly(grade(teacher, item, studentId, 9));
        readOnly(api.delete(teacher, sub(item, studentId) + "/grade"));
        readOnly(api.patch(teacher, assignment(item), json(Map.of("instructions", "Otra cosa"))));
        readOnly(create(teacher, otherSection, cfg()));
        assertThat(TenantApi.<Object>json(api.get(teacher, sub(item, studentId)), "$.submission.points").toString()).isEqualTo("7.0");
    }

    @Test
    void submissionsAndGradesAreStillRead() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        assertThat(grade(teacher, item, studentId, 8)).hasStatusOk();
        close();

        assertThat(api.get(teacher, assignment(item) + "/submissions")).hasStatusOk();
        assertThat(api.get(teacher, sub(item, studentId))).hasStatusOk();
        assertThat(api.get(teacher, assignment(item))).hasStatusOk();
        var mine = api.get(student, assignment(item));
        assertThat(mine).hasStatusOk();
        assertThat(TenantApi.<Object>json(mine, "$.submission.points").toString()).isEqualTo("8.0");
    }

    @Test
    void theViewSaysReadOnly() {
        String item = published(cfg());
        var before = api.get(teacher, assignment(item));
        assertThat(TenantApi.<Boolean>json(before, "$.readOnly")).isFalse();
        close();

        var teacherView = api.get(teacher, assignment(item));
        assertThat(TenantApi.<Boolean>json(teacherView, "$.readOnly")).isTrue();
        assertThat(TenantApi.<Boolean>json(teacherView, "$.canGrade")).isTrue();     // los permisos no se rebajan
        assertThat(TenantApi.<Boolean>json(teacherView, "$.canEdit")).isTrue();
        assertThat(TenantApi.<Boolean>json(api.get(student, assignment(item)), "$.readOnly")).isTrue();
    }

    @Test
    void reopeningRestoresSubmittingAndGrading() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        close();
        readOnly(submitText(student2, item, "x"));
        readOnly(grade(teacher, item, studentId, 6));

        status("ACTIVE");

        assertThat(submitText(student2, item, "x")).hasStatusOk();
        assertThat(grade(teacher, item, studentId, 6)).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.get(teacher, assignment(item)), "$.readOnly")).isFalse();
    }

    @Test
    void whoCannotGradeStillGets403() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        close();

        assertThat(grade(student2, item, studentId, 5)).hasStatus(403);
        assertThat(api.delete(student2, sub(item, studentId) + "/grade")).hasStatus(403);
        assertThat(api.patch(student2, assignment(item), json(Map.of("instructions", "x")))).hasStatus(403);
        assertThat(submitText(teacher, item, "yo")).hasStatus(403);
        assertThat(submitText(outsider, item, "yo")).hasStatus(404);
    }
}
