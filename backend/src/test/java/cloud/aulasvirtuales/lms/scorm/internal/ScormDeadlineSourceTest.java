package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.ScormFixtures;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import org.junit.jupiter.api.Test;

/** El cierre de la actividad SCORM en el calendario (tipo {@code SCORM}), solo de los ítems que ve quien consulta. */
class ScormDeadlineSourceTest extends ScormFixtures {

    private static final String NOVEMBER = "from=2099-11-01T00:00:00Z&to=2099-12-01T00:00:00Z";

    @Test
    void closeIsAScormDeadlineForVisibleItems() {
        String published = playableActivity("Módulo 1", "una-12-sin-maestria");
        configure(published, "{\"closeAt\":\"2099-11-06T04:59:00Z\"}");
        String draft = readyActivity("Borrador", "una-12-sin-maestria");
        configure(draft, "{\"closeAt\":\"2099-11-07T04:59:00Z\"}");
        playableActivity("Sin cierre", "una-12-sin-maestria");
        String later = playableActivity("De diciembre", "una-12-sin-maestria");
        configure(later, "{\"closeAt\":\"2099-12-06T04:59:00Z\"}");

        var r = api.get(student, "/api/tenant/calendar?" + NOVEMBER);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.deadlines[*].kind")).containsExactly("SCORM");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].itemId")).isEqualTo(published);
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].courseId")).isEqualTo(courseId);
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].title")).isEqualTo("Módulo 1");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].at")).isEqualTo("2099-11-06T04:59:00Z");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].href")).isEqualTo("/courses/" + courseId + "/learn?item=" + published);

        // la docente ve también el borrador
        assertThat(TenantApi.<List<String>>json(api.get(teacher, "/api/tenant/calendar?" + NOVEMBER), "$.deadlines[*].itemId"))
                .containsExactly(published, draft);
        assertThat(TenantApi.<List<Object>>json(api.get(outsider, "/api/tenant/calendar?" + NOVEMBER), "$.deadlines")).isEmpty();
    }
}
