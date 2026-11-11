package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** El periodo de una cohorte: informativo, se acepta en cualquier estado y no restringe nada. */
class CohortPeriodFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void seed() {
        t = fixtures.provision("cohper");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
    }

    private String period(String name) {
        var r = api.post(admin, "/api/tenant/periods", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String cohort(String name, String periodId) {
        String extra = periodId == null ? "" : ",\"periodId\":\"" + periodId + "\"";
        var r = api.post(admin, "/api/tenant/cohorts", "{\"name\":\"%s\"%s}".formatted(name, extra));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private Object periodOf(String cohortId) {
        var r = api.get(admin, "/api/tenant/cohorts/" + cohortId);
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.periodId");
    }

    @Test
    void aCohortIsCreatedWithAPeriodAndItCanBeChangedAndCleared() {
        String p1 = period("2026-I");
        String p2 = period("2026-II");
        String c = cohort("Promoción 1", p1);
        assertThat(periodOf(c)).isEqualTo(p1);

        assertThat(api.patch(admin, "/api/tenant/cohorts/" + c, "{\"periodId\":\"%s\"}".formatted(p2))).hasStatusOk();
        assertThat(periodOf(c)).isEqualTo(p2);

        // un cambio que no toca el periodo lo conserva
        assertThat(api.patch(admin, "/api/tenant/cohorts/" + c, "{\"name\":\"Promoción 1B\"}")).hasStatusOk();
        assertThat(periodOf(c)).isEqualTo(p2);

        // clearPeriod gana sobre periodId
        assertThat(api.patch(admin, "/api/tenant/cohorts/" + c, "{\"clearPeriod\":true,\"periodId\":\"%s\"}".formatted(p1))).hasStatusOk();
        assertThat(periodOf(c)).isNull();
    }

    @Test
    void aCohortWithoutPeriodBehavesAsBefore() {
        String c = cohort("Sin periodo", null);
        assertThat(periodOf(c)).isNull();
        var list = api.get(admin, "/api/tenant/cohorts");
        assertThat(list).hasStatusOk();
        assertThat(TenantApi.<Object>json(list, "$[0].periodId")).isNull();
    }

    @Test
    void anUnknownPeriodIs404() {
        String unknown = UUID.randomUUID().toString();
        assertThat(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"X\",\"periodId\":\"%s\"}".formatted(unknown))).hasStatus(404);
        String c = cohort("Y", null);
        assertThat(api.patch(admin, "/api/tenant/cohorts/" + c, "{\"periodId\":\"%s\"}".formatted(unknown))).hasStatus(404);
        assertThat(periodOf(c)).isNull();
    }

    @Test
    void deletingThePeriodLeavesTheCohortWithoutPeriod() {
        String p = period("Efímero");
        String c = cohort("Huérfana", p);
        assertThat(api.delete(admin, "/api/tenant/periods/" + p)).hasStatus(204);
        assertThat(periodOf(c)).isNull();
    }

    @Test
    void aCohortOfAClosedPeriodKeepsWorking() {
        String p = period("Cerrado");
        String c = cohort("De un cerrado", p);
        assertThat(api.put(admin, "/api/tenant/periods/" + p + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
        String user = api.createUser(admin, "cohper1");

        assertThat(api.post(admin, "/api/tenant/cohorts/" + c + "/members", "{\"userIds\":[\"%s\"]}".formatted(user))).hasStatusOk();
        assertThat(api.delete(admin, "/api/tenant/cohorts/" + c + "/members/" + user)).hasStatus(204);
        assertThat(api.patch(admin, "/api/tenant/cohorts/" + c, "{\"name\":\"Renombrada\"}")).hasStatusOk();
        assertThat(periodOf(c)).isEqualTo(p);
    }
}
