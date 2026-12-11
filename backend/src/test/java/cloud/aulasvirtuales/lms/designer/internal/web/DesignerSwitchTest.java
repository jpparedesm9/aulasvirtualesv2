package cloud.aulasvirtuales.lms.designer.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Class: DesignerSwitchTest
 *
 * The per-institution class designer switch: off by default, turned on and off by the platform console (audited), independent
 * between institutions, and readable by any signed-in user of the institution.
 */
class DesignerSwitchTest extends AbstractIntegrationTest {

    static final String PLATFORM_HOST = "aulasvirtuales.cloud";
    static final String AVAILABILITY = "/api/tenant/designer/availability";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired PlatformSettings settings;

    String root;

    @BeforeEach
    void loginRoot() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", PLATFORM_HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange()
                .getResponse().getContentAsString(), "$.accessToken");
    }

    private MvcTestResult platformPut(UUID tenantId, boolean enabled) {
        return mvc.put().uri("/api/platform/tenants/" + tenantId + "/designer").header("Host", PLATFORM_HOST)
                .header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":" + enabled + "}").exchange();
    }

    private String adminToken(TenantApi api, TestFixtures.ProvisionedTenant t) {
        return api.login(t.adminEmail(), t.adminPassword());
    }

    private boolean availability(TenantApi api, String token) {
        return TenantApi.json(api.get(token, AVAILABILITY), "$.enabled");
    }

    @Test
    void defaultsToOff() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("dsw-off");
        TenantApi api = new TenantApi(mvc, t.host());
        assertThat(availability(api, adminToken(api, t))).isFalse();
        assertThat(mvc.get().uri("/api/platform/tenants/" + t.tenantId() + "/designer").header("Host", PLATFORM_HOST)
                .header("Authorization", "Bearer " + root)).hasStatusOk().bodyJson().extractingPath("$.enabled").isEqualTo(false);
    }

    @Test
    void platformAdminTurnsItOnAndOffAndItIsAudited() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("dsw-on");
        TenantApi api = new TenantApi(mvc, t.host());
        String token = adminToken(api, t);

        assertThat(platformPut(t.tenantId(), true)).hasStatusOk().bodyJson().extractingPath("$.enabled").isEqualTo(true);
        assertThat(availability(api, token)).isTrue();
        assertThat(mvc.get().uri("/api/platform/tenants/" + t.tenantId() + "/designer").header("Host", PLATFORM_HOST)
                .header("Authorization", "Bearer " + root)).hasStatusOk().bodyJson().extractingPath("$.tenantId")
                .isEqualTo(t.tenantId().toString());

        assertThat(platformPut(t.tenantId(), false)).hasStatusOk().bodyJson().extractingPath("$.enabled").isEqualTo(false);
        assertThat(availability(api, token)).isFalse();

        assertThat(settings.recentAudit(200)).filteredOn(a -> a.action().equals("designer.access.update")
                && a.detail().contains(t.tenantId().toString())).extracting(a -> a.detail().endsWith("enabled=true"))
                .containsExactlyInAnyOrder(true, false);
    }

    @Test
    void switchIsPerInstitution() {
        TestFixtures.ProvisionedTenant a = fixtures.provision("dsw-a");
        TestFixtures.ProvisionedTenant b = fixtures.provision("dsw-b");
        TenantApi apiA = new TenantApi(mvc, a.host());
        TenantApi apiB = new TenantApi(mvc, b.host());

        assertThat(platformPut(a.tenantId(), true)).hasStatusOk();

        assertThat(availability(apiA, adminToken(apiA, a))).isTrue();
        assertThat(availability(apiB, adminToken(apiB, b))).isFalse();
    }

    @Test
    void unknownTenantIs404() {
        UUID unknown = UUID.randomUUID();
        assertThat(mvc.get().uri("/api/platform/tenants/" + unknown + "/designer").header("Host", PLATFORM_HOST)
                .header("Authorization", "Bearer " + root)).hasStatus(404);
        assertThat(platformPut(unknown, true)).hasStatus(404);
    }

    @Test
    void tenantAdminCannotUsePlatformEndpoint() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("dsw-403");
        TenantApi api = new TenantApi(mvc, t.host());
        String token = adminToken(api, t);
        assertThat(api.get(token, "/api/platform/tenants/" + t.tenantId() + "/designer")).hasStatus(403);
        assertThat(api.put(token, "/api/platform/tenants/" + t.tenantId() + "/designer", "{\"enabled\":true}")).hasStatus(403);
        assertThat(availability(api, token)).isFalse();
    }

    @Test
    void availabilityRequiresLogin() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("dsw-401");
        assertThat(mvc.get().uri(AVAILABILITY).header("Host", t.host())).hasStatus(401);
    }
}
