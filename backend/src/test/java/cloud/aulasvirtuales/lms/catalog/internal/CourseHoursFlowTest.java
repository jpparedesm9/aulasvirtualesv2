package cloud.aulasvirtuales.lms.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Las horas del curso (las que irán en el certificado): fijar, cambiar, borrar, validar y respetar el periodo cerrado. */
class CourseHoursFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String courseId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("chor");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        var r = api.post(admin, "/api/tenant/courses", "{\"shortName\":\"HOR101\",\"fullName\":\"Curso HOR101\"}");
        assertThat(r).hasStatus(201);
        courseId = TenantApi.json(r, "$.id");
    }

    private String uri() { return "/api/tenant/courses/" + courseId; }

    @Test
    void patchSetsAndClearsHours() {
        assertThat(api.get(admin, uri())).hasStatusOk().bodyJson().extractingPath("$.hours").isNull();

        assertThat(api.patch(admin, uri(), "{\"hours\":40}")).hasStatusOk().bodyJson().extractingPath("$.hours").isEqualTo(40.0);
        assertThat(api.patch(admin, uri(), "{\"hours\":7.5}")).hasStatusOk().bodyJson().extractingPath("$.hours").isEqualTo(7.5);
        // un PATCH sin horas no las toca
        assertThat(api.patch(admin, uri(), "{\"fullName\":\"Renombrado\"}")).hasStatusOk().bodyJson().extractingPath("$.hours").isEqualTo(7.5);
        assertThat(api.get(admin, uri())).hasStatusOk().bodyJson().extractingPath("$.hours").isEqualTo(7.5);

        // clearHours gana sobre hours
        assertThat(api.patch(admin, uri(), "{\"hours\":12,\"clearHours\":true}")).hasStatusOk().bodyJson().extractingPath("$.hours").isNull();
        assertThat(api.get(admin, uri())).hasStatusOk().bodyJson().extractingPath("$.hours").isNull();
    }

    @Test
    void invalidHoursAreRejected() {
        assertThat(api.patch(admin, uri(), "{\"hours\":0}")).hasStatus(422);
        assertThat(api.patch(admin, uri(), "{\"hours\":-3}")).hasStatus(422);
        assertThat(api.patch(admin, uri(), "{\"hours\":10000}")).hasStatus(422);
        assertThat(api.patch(admin, uri(), "{\"hours\":7.3}")).hasStatus(422);
        assertThat(api.patch(admin, uri(), "{\"hours\":9999}")).hasStatusOk();
        assertThat(api.patch(admin, uri(), "{\"hours\":0.5}")).hasStatusOk();
    }

    @Test
    void closedPeriodBlocksHours() {
        var p = api.post(admin, "/api/tenant/periods", "{\"name\":\"Cerrado\"}");
        assertThat(p).hasStatus(201);
        String periodId = TenantApi.json(p, "$.id");
        assertThat(api.patch(admin, uri(), "{\"periodId\":\"%s\"}".formatted(periodId))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + periodId + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();

        assertThat(api.patch(admin, uri(), "{\"hours\":10}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
    }
}
