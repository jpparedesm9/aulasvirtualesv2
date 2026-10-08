package cloud.aulasvirtuales.lms.material.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformQuotaControllerTest extends AbstractIntegrationTest {

    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    String root;
    UUID rootId;
    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void login() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
        t = fixtures.provision("pq");
    }

    @AfterEach
    void clearDefaults() {
        for (String k : SettingKeys.MATERIAL_DEFAULTS) settings.clear(rootId, k);
    }

    MvcTestResult get(String uri) { return mvc.get().uri(uri).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult put(String uri, String json) {
        return mvc.put().uri(uri).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void onlyPlatformAdminsManageQuotas() {
        assertThat(mvc.get().uri("/api/platform/material/quota-defaults").header("Host", HOST)).hasStatus(401);
        assertThat(mvc.put().uri("/api/platform/tenants/" + t.tenantId() + "/quota").header("Host", HOST)
                .contentType(MediaType.APPLICATION_JSON).content("{\"fileBytesLimit\":1}")).hasStatus(401);
        TenantApi api = new TenantApi(mvc, t.host());
        String tenantAdmin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(tenantAdmin, "/api/platform/tenants/" + t.tenantId() + "/quota")).hasStatus(403);
        assertThat(api.get(tenantAdmin, "/api/platform/material/quota-defaults")).hasStatus(403);
    }

    @Test
    void defaultsCanBeReadAndChanged() {
        assertThat(get("/api/platform/material/quota-defaults")).hasStatusOk().bodyJson().extractingPath("$.maxFileBytes").isEqualTo(209_715_200);
        assertThat(put("/api/platform/material/quota-defaults", "{\"fileBytesLimit\":1073741824,\"maxFileBytes\":104857600}"))
                .hasStatusOk().bodyJson().extractingPath("$.fileBytesLimit").isEqualTo(1_073_741_824);
        assertThat(get("/api/platform/material/quota-defaults")).bodyJson().extractingPath("$.maxFileBytes").isEqualTo(104_857_600);
        assertThat(put("/api/platform/material/quota-defaults", "{\"fileBytesLimit\":0,\"maxFileBytes\":1}")).hasStatus(422);
        assertThat(put("/api/platform/material/quota-defaults", "{\"maxFileBytes\":1}")).hasStatus(422);
        assertThat(put("/api/platform/material/quota-defaults", "{\"fileBytesLimit\":1125899906842625,\"maxFileBytes\":1}")).hasStatus(422);
    }

    @Test
    void institutionOverridesApplyEndToEndAndAreAudited() {
        String uri = "/api/platform/tenants/" + t.tenantId() + "/quota";
        assertThat(get(uri)).hasStatusOk().bodyJson().extractingPath("$.fileBytesLimit").isNull();
        var r = put(uri, "{\"fileBytesLimit\":1000,\"maxFileBytes\":null}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.effectiveFileBytesLimit").isEqualTo(1000);
        assertThat(r).bodyJson().extractingPath("$.effectiveMaxFileBytes").isEqualTo(209_715_200);
        assertThat(r).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(0);

        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"PQ1\",\"fullName\":\"Cuotas\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + course + "/material/uploads",
                "{\"filename\":\"a.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":2000}")).hasStatus(409);

        assertThat(put(uri, "{\"fileBytesLimit\":null,\"maxFileBytes\":null}")).hasStatusOk()
                .bodyJson().extractingPath("$.effectiveFileBytesLimit").isEqualTo(5_368_709_120L);
        assertThat(settings.recentAudit(20)).anyMatch(e -> "material.quota.update".equals(e.action()) && e.detail().contains(t.tenantId().toString()));
    }

    @Test
    void unknownInstitutionsAreNotFound() {
        assertThat(get("/api/platform/tenants/" + UUID.randomUUID() + "/quota")).hasStatus(404);
        assertThat(put("/api/platform/tenants/" + UUID.randomUUID() + "/quota", "{\"fileBytesLimit\":10}")).hasStatus(404);
        assertThat(put("/api/platform/tenants/" + t.tenantId() + "/quota", "{\"fileBytesLimit\":-5}")).hasStatus(422);
        assertThat(put("/api/platform/tenants/" + t.tenantId() + "/quota", "{\"maxFileBytes\":0}")).hasStatus(422);
    }
}
