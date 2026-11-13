package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import org.junit.jupiter.api.Test;

/** El cierre del cuestionario en el calendario (tipo {@code QUIZ}), solo de los ítems que ve quien consulta. */
class QuizDeadlineSourceTest extends QuizFlowSupport {

    private static final String NOVEMBER = "from=2099-11-01T00:00:00Z&to=2099-12-01T00:00:00Z";

    @Test
    void theCloseIsADeadlineForWhoSeesTheQuiz() {
        String published = newQuiz(courseId, "Parcial");
        close(published, "2099-11-06T04:59:00Z");
        publish(published);
        String draft = newQuiz(courseId, "Borrador");
        close(draft, "2099-11-07T04:59:00Z");
        String undated = newQuiz(courseId, "Sin cierre");
        publish(undated);
        String later = newQuiz(courseId, "De diciembre");
        close(later, "2099-12-06T04:59:00Z");
        publish(later);

        var r = api.get(student, "/api/tenant/calendar?" + NOVEMBER);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.deadlines[*].kind")).containsExactly("QUIZ");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].itemId")).isEqualTo(published);
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].courseId")).isEqualTo(courseId);
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].title")).isEqualTo("Parcial");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].at")).isEqualTo("2099-11-06T04:59:00Z");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].href")).isEqualTo("/courses/" + courseId + "/learn?item=" + published);

        // la docente ve también el borrador
        assertThat(TenantApi.<List<String>>json(api.get(teacher, "/api/tenant/calendar?" + NOVEMBER), "$.deadlines[*].itemId"))
                .containsExactly(published, draft);
        assertThat(TenantApi.<List<Object>>json(api.get(outsider, "/api/tenant/calendar?" + NOVEMBER), "$.deadlines")).isEmpty();
    }

    private void close(String itemId, String at) {
        var r = api.patch(teacher, quiz(itemId), "{\"closeAt\":\"" + at + "\"}");
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
    }
}
