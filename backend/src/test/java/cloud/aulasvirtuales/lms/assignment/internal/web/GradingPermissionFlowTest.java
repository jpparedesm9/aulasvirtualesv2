package cloud.aulasvirtuales.lms.assignment.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.assignment.AssignmentFlowSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** El permiso assignment:grade separa «calificar» de «editar el curso»: el rol assistant califica pero no configura. */
class GradingPermissionFlowTest extends AssignmentFlowSupport {

    UUID assistantId;
    String assistant;

    @BeforeEach
    void seedAssistant() {
        assistantId = UUID.fromString(api.createUser(admin, "ayudante"));
        enrol(assistantId, "assistant");
        assistant = api.login("ayudante", "ClaveUser123");
    }

    @Test
    void anAssistantListsGradesAndReturnsSubmissions() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        String subs = assignment(item) + "/submissions";

        assertThat(api.get(assistant, subs)).hasStatusOk();
        assertThat(api.get(assistant, subs + "/" + studentId)).hasStatusOk();
        assertThat(api.put(assistant, subs + "/" + studentId + "/grade", json(Map.of("points", 8, "feedback", "bien")))).hasStatusOk();
        assertThat(api.delete(assistant, subs + "/" + studentId + "/grade")).hasStatusOk();
    }

    @Test
    void anAssistantCannotConfigureTheAssignment() {
        String item = published(cfg());

        assertThat(api.patch(assistant, assignment(item), "{\"title\":\"x\"}")).hasStatus(403);
        assertThat(create(assistant, section("Otra", true), cfg())).hasStatus(403);
        var r = api.get(assistant, assignment(item));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.canGrade")).isTrue();
        assertThat(TenantApi.<Boolean>json(r, "$.canEdit")).isFalse();
    }

    @Test
    void whoCanGradeCannotSubmit() {
        String item = published(cfg());

        assertThat(submitText(assistant, item, "intento")).hasStatus(403);
        assertThat(submitText(teacher, item, "intento")).hasStatus(403);
    }

    @Test
    void aTeacherStillGradesAndConfigures() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();

        var r = api.get(teacher, assignment(item));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.canGrade")).isTrue();
        assertThat(TenantApi.<Boolean>json(r, "$.canEdit")).isTrue();
        assertThat(TenantApi.<Integer>json(r, "$.pendingToGrade")).isEqualTo(1);
        assertThat(api.patch(teacher, assignment(item), "{\"title\":\"Nuevo\"}")).hasStatusOk();
        assertThat(api.put(teacher, assignment(item) + "/submissions/" + studentId + "/grade", json(Map.of("points", 5)))).hasStatusOk();
    }

    @Test
    void aStudentCannotGrade() {
        String item = published(cfg());

        assertThat(api.get(student, assignment(item) + "/submissions")).hasStatus(403);
        var r = api.get(student, assignment(item));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.canGrade")).isFalse();
        assertThat(TenantApi.<Boolean>json(r, "$.canEdit")).isFalse();
        assertThat(AssignmentFlowSupport.<Object>field(r, "$.pendingToGrade")).isNull();
    }
}
