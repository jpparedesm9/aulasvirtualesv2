package cloud.aulasvirtuales.lms.media.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.DocumentsTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformDocumentsSettingsControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/video-service/documents";
    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    final FakeVideoService fake = FakeVideoService.get();
    String root;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        fake.reset();
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
        settings.update(rootId, Map.of(SettingKeys.VIDEO_SERVICE_API_BASE_URL, fake.baseUrl()));
        fake.keyScope(DocumentsTestSettings.API_KEY, FakeVideoService.PROJECT_ID, List.of("documents"));
    }

    @AfterEach
    void clear() {
        DocumentsTestSettings.clear(settings, rootId);
    }

    MvcTestResult get() { return mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult put(String json) {
        return mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void startsUnconfiguredWithOcrOn() {
        var r = get();
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.apiKeySet").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.ocr").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.webhookUrl").isEqualTo("https://api.aulasvirtuales.cloud/api/webhooks/video-service");
    }

    @Test
    void savesTheKeyAndNeverReturnsIt() throws Exception {
        var r = put("{\"apiKey\":\"%s\"}".formatted(DocumentsTestSettings.API_KEY));

        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.apiKeySet").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.projectId").isEqualTo(FakeVideoService.PROJECT_ID);
        assertThat(r).bodyJson().extractingPath("$.webhookReady").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.webhookRegistered").isEqualTo(true);
        assertThat(get().getResponse().getContentAsString())
                .doesNotContain(DocumentsTestSettings.API_KEY).doesNotContain(FakeVideoService.WEBHOOK_SECRET);

        assertThat(put("{\"ocr\":\"off\"}")).hasStatusOk().bodyJson().extractingPath("$.ocr").isEqualTo(false);

        assertThat(mvc.delete().uri(BASE + "/connection").header("Host", HOST).header("Authorization", "Bearer " + root).exchange())
                .hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
    }

    @Test
    void rejectsAKeyThatIsNotForDocuments() {
        fake.keyScope(DocumentsTestSettings.API_KEY, FakeVideoService.PROJECT_ID, List.of("video"));

        assertThat(put("{\"apiKey\":\"%s\"}".formatted(DocumentsTestSettings.API_KEY)))
                .hasStatus(422).bodyJson().extractingPath("$.detail").asString().contains("no es del servicio de documentos");
    }

    @Test
    void rejectsAnUnknownOcrValue() {
        assertThat(put("{\"ocr\":\"auto\"}")).hasStatus(422);
    }

    @Test
    void onlyPlatformAdmins() {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("docset");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(admin, BASE)).hasStatus(403);
    }
}
