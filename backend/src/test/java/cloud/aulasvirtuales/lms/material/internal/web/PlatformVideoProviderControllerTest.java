package cloud.aulasvirtuales.lms.material.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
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

/** Permiso de Bunny por institución: solo el superadmin, endpoint propio y auditado (ADR-0028). */
class PlatformVideoProviderControllerTest extends AbstractIntegrationTest {

    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    String root;
    UUID rootId;
    TestFixtures.ProvisionedTenant t;
    String uri;

    @BeforeEach
    void login() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
        t = fixtures.provision("pvp");
        uri = "/api/platform/tenants/" + t.tenantId() + "/video-provider";
    }

    @AfterEach
    void clearBunny() { BunnyTestSettings.clear(settings, rootId); }

    MvcTestResult get(String u) { return mvc.get().uri(u).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult put(String u, String json) {
        return mvc.put().uri(u).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void onlyPlatformAdminsChangeTheVideoProvider() {
        assertThat(mvc.get().uri(uri).header("Host", HOST)).hasStatus(401);
        assertThat(mvc.put().uri(uri).header("Host", HOST).contentType(MediaType.APPLICATION_JSON).content("{\"bunnyEnabled\":true}")).hasStatus(401);
        TenantApi api = new TenantApi(mvc, t.host());
        String tenantAdmin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(tenantAdmin, uri)).hasStatus(403);
        assertThat(api.put(tenantAdmin, uri, "{\"bunnyEnabled\":true}")).hasStatus(403);
    }

    @Test
    void bunnyIsOffByDefaultAndTheSwitchIsAudited() {
        var r = get(uri);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.bunnyEnabled").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.bunnyConfigured").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");
        assertThat(r).bodyJson().extractingPath("$.s3MaxVideoBytes").isEqualTo(1_073_741_824);   // tope técnico de un PUT, para el texto de la ficha

        var on = put(uri, "{\"bunnyEnabled\":true}");
        assertThat(on).hasStatusOk().bodyJson().extractingPath("$.bunnyEnabled").isEqualTo(true);
        assertThat(on).bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");      // permiso sin Bunny configurado: S3
        assertThat(settings.recentAudit(20)).anyMatch(e -> "material.video_provider.update".equals(e.action())
                && e.detail().contains(t.tenantId().toString()) && e.detail().contains("bunnyEnabled=true"));

        FakeBunny.get().reset();
        BunnyTestSettings.configure(settings, rootId);
        var configured = get(uri);
        assertThat(configured).bodyJson().extractingPath("$.bunnyConfigured").isEqualTo(true);
        assertThat(configured).bodyJson().extractingPath("$.videoProvider").isEqualTo("BUNNY");
        assertThat(put(uri, "{\"bunnyEnabled\":false}")).hasStatusOk().bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");
    }

    @Test
    void theQuotaPutNeverTouchesTheSwitch() {
        assertThat(put(uri, "{\"bunnyEnabled\":true}")).hasStatusOk();
        assertThat(put("/api/platform/tenants/" + t.tenantId() + "/quota",
                "{\"fileBytesLimit\":1000,\"maxFileBytes\":500,\"videoBytesLimit\":2000,\"maxVideoBytes\":700}")).hasStatusOk();
        assertThat(get(uri)).bodyJson().extractingPath("$.bunnyEnabled").isEqualTo(true);
    }

    @Test
    void unknownInstitutionsAndIncompleteBodiesAreRejected() {
        assertThat(get("/api/platform/tenants/" + UUID.randomUUID() + "/video-provider")).hasStatus(404);
        assertThat(put("/api/platform/tenants/" + UUID.randomUUID() + "/video-provider", "{\"bunnyEnabled\":true}")).hasStatus(404);
        assertThat(put(uri, "{}")).hasStatus(422);
    }
}
