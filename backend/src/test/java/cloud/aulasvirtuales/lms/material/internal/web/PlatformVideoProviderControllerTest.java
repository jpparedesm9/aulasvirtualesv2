package cloud.aulasvirtuales.lms.material.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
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

/** Proveedor de vídeo por institución: solo el superadmin, endpoint propio y auditado (ADR-0028, spec §3.2). */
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
    void clearProviders() { BunnyTestSettings.clear(settings, rootId); VideoServiceTestSettings.clear(settings, rootId); }

    MvcTestResult get(String u) { return mvc.get().uri(u).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult put(String u, String json) {
        return mvc.put().uri(u).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void onlyPlatformAdminsChangeTheVideoProvider() {
        assertThat(mvc.get().uri(uri).header("Host", HOST)).hasStatus(401);
        assertThat(mvc.put().uri(uri).header("Host", HOST).contentType(MediaType.APPLICATION_JSON).content("{\"videoProvider\":\"BUNNY\"}")).hasStatus(401);
        TenantApi api = new TenantApi(mvc, t.host());
        String tenantAdmin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(tenantAdmin, uri)).hasStatus(403);
        assertThat(api.put(tenantAdmin, uri, "{\"videoProvider\":\"BUNNY\"}")).hasStatus(403);
    }

    @Test
    void defaultsToS3WithoutAnythingConfiguredAndTheChangeIsAudited() {
        var r = get(uri);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.videoProvider").isNull();
        assertThat(r).bodyJson().extractingPath("$.effectiveProvider").isEqualTo("S3");
        assertThat(r).bodyJson().extractingPath("$.bunnyConfigured").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.videoServiceConfigured").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.s3MaxVideoBytes").isEqualTo(1_073_741_824);
        assertThat(r).bodyJson().extractingPath("$.videoServiceMaxVideoBytes").isEqualTo(1_073_741_824);

        var on = put(uri, "{\"videoProvider\":\"BUNNY\"}");
        assertThat(on).hasStatusOk().bodyJson().extractingPath("$.videoProvider").isEqualTo("BUNNY");
        assertThat(on).bodyJson().extractingPath("$.effectiveProvider").isEqualTo("S3");   // asignado sin Bunny configurado: S3
        assertThat(settings.recentAudit(20)).anyMatch(e -> "material.video_provider.update".equals(e.action())
                && e.detail().contains("tenant=" + t.tenantId()) && e.detail().contains("provider=BUNNY"));

        BunnyTestSettings.configure(settings, rootId);
        var configured = get(uri);
        assertThat(configured).bodyJson().extractingPath("$.bunnyConfigured").isEqualTo(true);
        assertThat(configured).bodyJson().extractingPath("$.effectiveProvider").isEqualTo("BUNNY");
    }

    @Test
    void nullGoesBackToThePlatformDefaultAndIsAudited() {
        FakeVideoService.get().reset();
        VideoServiceTestSettings.configure(settings, rootId, FakeVideoService.get().baseUrl());
        assertThat(put(uri, "{\"videoProvider\":\"S3\"}")).hasStatusOk().bodyJson().extractingPath("$.effectiveProvider").isEqualTo("S3");
        var back = put(uri, "{\"videoProvider\":null}");
        assertThat(back).hasStatusOk().bodyJson().extractingPath("$.videoProvider").isNull();
        assertThat(back).bodyJson().extractingPath("$.effectiveProvider").isEqualTo("VIDEO_SERVICE");
        assertThat(back).bodyJson().extractingPath("$.videoServiceConfigured").isEqualTo(true);
        assertThat(back).bodyJson().extractingPath("$.videoServiceMaxVideoBytes").isEqualTo(1_073_741_824);
        assertThat(settings.recentAudit(20)).anyMatch(e -> "material.video_provider.update".equals(e.action())
                && e.detail().contains("tenant=" + t.tenantId()) && e.detail().contains("provider=default"));
    }

    @Test
    void youtubeIsNotAnInstitutionProvider() {
        assertThat(put(uri, "{\"videoProvider\":\"YOUTUBE\"}")).hasStatus(422);
        assertThat(get(uri)).bodyJson().extractingPath("$.videoProvider").isNull();
    }

    @Test
    void theQuotaPutNeverTouchesTheProvider() {
        assertThat(put(uri, "{\"videoProvider\":\"BUNNY\"}")).hasStatusOk();
        assertThat(put("/api/platform/tenants/" + t.tenantId() + "/quota",
                "{\"fileBytesLimit\":1000,\"maxFileBytes\":500,\"videoBytesLimit\":2000,\"maxVideoBytes\":700}")).hasStatusOk();
        assertThat(get(uri)).bodyJson().extractingPath("$.videoProvider").isEqualTo("BUNNY");
    }

    @Test
    void unknownInstitutionsAreRejected() {
        assertThat(get("/api/platform/tenants/" + UUID.randomUUID() + "/video-provider")).hasStatus(404);
        assertThat(put("/api/platform/tenants/" + UUID.randomUUID() + "/video-provider", "{\"videoProvider\":\"S3\"}")).hasStatus(404);
    }
}
