package cloud.aulasvirtuales.lms.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class PeriodFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void seed() {
        t = fixtures.provision("per");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
    }

    private String period(String name) {
        var r = api.post(admin, "/api/tenant/periods", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String ordinaryUser(String username) {
        api.createUser(admin, username);
        return api.login(username, "ClaveUser123");
    }

    @Test
    void createEditAndListAPeriod() {
        var created = api.post(admin, "/api/tenant/periods", "{\"name\":\"Año 2026\",\"code\":\"A26\"}");
        assertThat(created).hasStatus(201).bodyJson().extractingPath("$.status").isEqualTo("PLANNED");
        String id = TenantApi.json(created, "$.id");

        assertThat(api.patch(admin, "/api/tenant/periods/" + id,
                "{\"name\":\"Año lectivo 2026\",\"startsOn\":\"2026-03-01\",\"endsOn\":\"2026-12-15\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.name").isEqualTo("Año lectivo 2026");

        var list = api.get(admin, "/api/tenant/periods");
        assertThat(list).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(1);
        assertThat(list).bodyJson().extractingPath("$[0].name").isEqualTo("Año lectivo 2026");
        assertThat(list).bodyJson().extractingPath("$[0].code").isEqualTo("A26");
        assertThat(list).bodyJson().extractingPath("$[0].startsOn").isEqualTo("2026-03-01");
        assertThat(list).bodyJson().extractingPath("$[0].endsOn").isEqualTo("2026-12-15");
        assertThat(list).bodyJson().extractingPath("$[0].courseCount").isEqualTo(0);

        // clearDates borra las fechas
        assertThat(api.patch(admin, "/api/tenant/periods/" + id, "{\"clearDates\":true}")).hasStatusOk()
                .bodyJson().extractingPath("$.startsOn").isNull();
    }

    @Test
    void listIsOrderedByStartDescendingWithNullsLast() {
        period("Sin fecha");
        String viejo = period("Viejo");
        String nuevo = period("Nuevo");
        assertThat(api.patch(admin, "/api/tenant/periods/" + viejo, "{\"startsOn\":\"2024-01-01\"}")).hasStatusOk();
        assertThat(api.patch(admin, "/api/tenant/periods/" + nuevo, "{\"startsOn\":\"2026-01-01\"}")).hasStatusOk();
        assertThat(api.get(admin, "/api/tenant/periods")).hasStatusOk()
                .bodyJson().extractingPath("$[*].name").asArray().containsExactly("Nuevo", "Viejo", "Sin fecha");
    }

    @Test
    void namesAreUniqueIgnoringCase() {
        String id = period("Año 2026");
        assertThat(api.post(admin, "/api/tenant/periods", "{\"name\":\"año 2026\"}")).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("PERIOD_NAME_TAKEN");
        String otro = period("Otro");
        assertThat(api.patch(admin, "/api/tenant/periods/" + otro, "{\"name\":\"AÑO 2026\"}")).hasStatus(409);
        // renombrarse a sí mismo (otra capitalización) no choca
        assertThat(api.patch(admin, "/api/tenant/periods/" + id, "{\"name\":\"AÑO 2026\"}")).hasStatusOk();
    }

    @Test
    void anEndBeforeTheStartIsRejected() {
        assertThat(api.post(admin, "/api/tenant/periods",
                "{\"name\":\"Malo\",\"startsOn\":\"2026-06-01\",\"endsOn\":\"2026-05-01\"}")).hasStatus(422);
        String id = period("Bueno");
        assertThat(api.patch(admin, "/api/tenant/periods/" + id,
                "{\"startsOn\":\"2026-06-01\",\"endsOn\":\"2026-05-01\"}")).hasStatus(422);
        // solo una de las dos fechas contra la que ya hay guardada
        assertThat(api.patch(admin, "/api/tenant/periods/" + id, "{\"startsOn\":\"2026-06-01\",\"endsOn\":\"2026-07-01\"}")).hasStatusOk();
        assertThat(api.patch(admin, "/api/tenant/periods/" + id, "{\"endsOn\":\"2026-05-01\"}")).hasStatus(422);
    }

    @Test
    void theStatusMovesFreelyAmongTheThree() {
        String id = period("Libre");
        for (String s : new String[] {"ACTIVE", "CLOSED", "ACTIVE", "PLANNED", "CLOSED", "PLANNED"}) {
            assertThat(api.put(admin, "/api/tenant/periods/" + id + "/status", "{\"status\":\"%s\"}".formatted(s))).hasStatusOk()
                    .bodyJson().extractingPath("$.status").isEqualTo(s);
        }
        assertThat(api.put(admin, "/api/tenant/periods/" + id + "/status", "{\"status\":\"X\"}")).hasStatus(422);
        assertThat(api.put(admin, "/api/tenant/periods/" + id + "/status", "{}")).hasStatus(422);
    }

    @Test
    void onlyPeriodManageWrites() {
        String id = period("Protegido");
        String u = ordinaryUser("docente");
        assertThat(api.post(u, "/api/tenant/periods", "{\"name\":\"X\"}")).hasStatus(403);
        assertThat(api.patch(u, "/api/tenant/periods/" + id, "{\"name\":\"X\"}")).hasStatus(403);
        assertThat(api.put(u, "/api/tenant/periods/" + id + "/status", "{\"status\":\"CLOSED\"}")).hasStatus(403);
        assertThat(api.delete(u, "/api/tenant/periods/" + id)).hasStatus(403);
    }

    @Test
    void everyoneListsButOnlyManagersSeeTheCourseCount() {
        period("Visible");
        String u = ordinaryUser("alumno");
        var r = api.get(u, "/api/tenant/periods");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(1);
        assertThat(r).bodyJson().extractingPath("$[0].courseCount").isNull();
        assertThat(api.get(admin, "/api/tenant/periods")).hasStatusOk().bodyJson().extractingPath("$[0].courseCount").isEqualTo(0);
    }

    @Test
    void aPeriodWithoutCoursesIsDeleted() {
        String id = period("Efímero");
        assertThat(api.delete(admin, "/api/tenant/periods/" + id)).hasStatus(204);
        assertThat(api.get(admin, "/api/tenant/periods")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(0);
        assertThat(api.delete(admin, "/api/tenant/periods/" + id)).hasStatus(404);
    }

    @Test
    void periodsOfOneInstitutionAreInvisibleToAnother() {
        String id = period("Aislado");
        TestFixtures.ProvisionedTenant other = fixtures.provision("per-o");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, "/api/tenant/periods")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(0);
        assertThat(otherApi.patch(otherAdmin, "/api/tenant/periods/" + id, "{\"name\":\"Robado\"}")).hasStatus(404);
        assertThat(otherApi.delete(otherAdmin, "/api/tenant/periods/" + id)).hasStatus(404);
        // el mismo nombre se puede usar en otra institución
        assertThat(otherApi.post(otherAdmin, "/api/tenant/periods", "{\"name\":\"Aislado\"}")).hasStatus(201);
    }

    @Test
    void twoPeriodsCanBeActiveAtOnce() {
        String a = period("Semestre A");
        String b = period("Semestre B");
        assertThat(api.put(admin, "/api/tenant/periods/" + a + "/status", "{\"status\":\"ACTIVE\"}")).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + b + "/status", "{\"status\":\"ACTIVE\"}")).hasStatusOk();
        assertThat(api.get(admin, "/api/tenant/periods")).hasStatusOk()
                .bodyJson().extractingPath("$[*].status").asArray().containsExactly("ACTIVE", "ACTIVE");
    }
}
