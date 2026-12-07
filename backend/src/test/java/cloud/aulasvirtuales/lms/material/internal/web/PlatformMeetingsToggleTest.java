package cloud.aulasvirtuales.lms.material.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Interruptor de reuniones por institución en la API de plataforma (solo superadmin). */
class PlatformMeetingsToggleTest extends AbstractIntegrationTest {

    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired Materials materials;
    @Autowired TestFixtures fixtures;

    String root;
    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void login() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        t = fixtures.provision("pm");
    }

    MvcTestResult get(String uri) { return mvc.get().uri(uri).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult put(String uri, String json) {
        return mvc.put().uri(uri).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    String uri() { return "/api/platform/tenants/" + t.tenantId() + "/meetings"; }

    @Test
    void meetingsToggleRoundTrip() {
        assertThat(TenantContext.runAs(t.tenantId(), materials::meetingsEnabled)).isFalse();
        assertThat(get(uri())).hasStatusOk().bodyJson().extractingPath("$.enabled").isEqualTo(false);

        assertThat(put(uri(), "{\"enabled\":true}")).hasStatusOk().bodyJson().extractingPath("$.enabled").isEqualTo(true);
        assertThat(get(uri())).hasStatusOk().bodyJson().extractingPath("$.enabled").isEqualTo(true);
        assertThat(TenantContext.runAs(t.tenantId(), materials::meetingsEnabled)).isTrue();

        assertThat(put(uri(), "{\"enabled\":false}")).hasStatusOk().bodyJson().extractingPath("$.enabled").isEqualTo(false);
        assertThat(TenantContext.runAs(t.tenantId(), materials::meetingsEnabled)).isFalse();
    }

    @Test
    void toggleIsAudited() {
        assertThat(put(uri(), "{\"enabled\":true}")).hasStatusOk();
        assertThat(settings.recentAudit(10)).anySatisfy(a -> {
            assertThat(a.action()).isEqualTo("calendar.meetings.update");
            assertThat(a.detail()).isEqualTo("tenant=" + t.tenantId() + " enabled=true provider=default");
        });
    }

    @Test
    void nonPlatformUserGets403() {
        TenantApi api = new TenantApi(mvc, t.host());
        String tenantAdmin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(tenantAdmin, uri())).hasStatus(403);
        assertThat(mvc.put().uri(uri()).header("Host", t.host()).header("Authorization", "Bearer " + tenantAdmin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}")).hasStatus(403);
    }
}
