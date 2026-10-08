package cloud.aulasvirtuales.lms.media.internal.web;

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
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformBunnyControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/bunny";
    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    String root;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        FakeBunny.get().reset();
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
    }

    @AfterEach
    void clear() { BunnyTestSettings.clear(settings, rootId); }

    MvcTestResult get() { return mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult send(String method, String uri, String json) {
        var req = method.equals("PUT") ? mvc.put().uri(uri) : mvc.post().uri(uri);
        return req.header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    String all() {
        return "{\"libraryId\":\"%s\",\"apiKey\":\"%s\",\"tokenKey\":\"%s\",\"readonlyKey\":\"%s\",\"cdnHost\":\"%s\"}"
                .formatted(FakeBunny.LIBRARY_ID, FakeBunny.API_KEY, FakeBunny.TOKEN_KEY, FakeBunny.READONLY_KEY, FakeBunny.CDN_HOST);
    }

    @Test
    void onlyPlatformAdmins() {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("bun");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(admin, BASE)).hasStatus(403);
    }

    @Test
    void showsTheWebhookUrlAndStartsUnconfigured() {
        var r = get();
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.webhookUrl").isEqualTo("https://api.aulasvirtuales.cloud/api/webhooks/bunny-stream");
        assertThat(r).bodyJson().extractingPath("$.fields.length()").isEqualTo(5);
    }

    @Test
    void savesSecretsEncryptedAndOnlyShowsTheirLastFourCharacters() throws Exception {
        var r = send("PUT", BASE, all());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.playbackReady").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.webhookReady").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.cdnOrigin").isEqualTo("https://vz-test.b-cdn.net");
        assertThat(r).bodyJson().extractingPath("$.fields[?(@.key=='media.bunny.api_key')].last4").isEqualTo(java.util.List.of("0000"));
        String body = r.getResponse().getContentAsString();
        assertThat(body).doesNotContain(FakeBunny.API_KEY).doesNotContain(FakeBunny.TOKEN_KEY).doesNotContain(FakeBunny.READONLY_KEY);
        assertThat(send("PUT", BASE, "{\"libraryId\":\"abc\"}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"cdnHost\":\"https://vz.b-cdn.net\"}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"cdnHost\":\"10.0.0.1\"}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"readonlyKey\":\"corta\"}")).hasStatus(422);
    }

    @Test
    void testConnectionQueriesCollectionsWithTheRealKeyAndIsAudited() throws Exception {
        assertThat(send("POST", BASE + "/test", all())).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        var bad = send("POST", BASE + "/test", all().replace(FakeBunny.API_KEY, "clave-equivocada-123"));
        assertThat(bad).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(bad).bodyJson().extractingPath("$.step").isEqualTo("collections");
        assertThat(bad.getResponse().getContentAsString()).doesNotContain("clave-equivocada-123");
        assertThat(FakeBunny.get().count("GET", "/collections")).isEqualTo(2);
        assertThat(send("POST", BASE + "/test", "{}")).hasStatusOk().bodyJson().extractingPath("$.step").isEqualTo("config");
        assertThat(settings.recentAudit(10)).anyMatch(e -> "bunny.test".equals(e.action()) && e.detail().contains("ok=false"));
        assertThat(settings.recentAudit(10)).noneMatch(e -> e.detail() != null && (e.detail().contains(FakeBunny.API_KEY) || e.detail().contains("clave-equivocada-123")));
    }

    @Test
    void testConnectionDoesNotPersistAnything() throws Exception {
        assertThat(send("POST", BASE + "/test", all())).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(get()).bodyJson().extractingPath("$.configured").isEqualTo(false);
    }

    @Test
    void testConnectionUsesTheProposedValuesOverTheSavedOnes() throws Exception {
        BunnyTestSettings.configure(settings, rootId);
        assertThat(send("POST", BASE + "/test", "{}")).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        var bad = send("POST", BASE + "/test", "{\"apiKey\":\"clave-equivocada-123\"}");
        assertThat(bad).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(send("POST", BASE + "/test", "{\"apiKey\":\"\"}")).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
    }

    @Test
    void partialUpdatesKeepSecretsAndBlankNonSecretsAreCleared() throws Exception {
        send("PUT", BASE, all());
        var kept = send("PUT", BASE, "{\"apiKey\":\"\"}");
        assertThat(kept).hasStatusOk().bodyJson().extractingPath("$.fields[?(@.key=='media.bunny.api_key')].last4").isEqualTo(java.util.List.of("0000"));
        var host = send("PUT", BASE, "{\"cdnHost\":\"x.b-cdn.net\"}");
        assertThat(host).bodyJson().extractingPath("$.cdnOrigin").isEqualTo("https://x.b-cdn.net");
        assertThat(host).bodyJson().extractingPath("$.fields[?(@.key=='media.bunny.token_key')].last4").isEqualTo(java.util.List.of("0000"));
        assertThat(host).bodyJson().extractingPath("$.configured").isEqualTo(true);
        var cleared = send("PUT", BASE, "{\"libraryId\":\"\"}");
        assertThat(cleared).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
    }

    @Test
    void testConnectionRejectsInvalidValues() throws Exception {
        assertThat(send("POST", BASE + "/test", "{\"libraryId\":\"abc\"}")).hasStatus(422);
        assertThat(send("POST", BASE + "/test", "{\"cdnHost\":\"https://vz.b-cdn.net\"}")).hasStatus(422);
    }

    @Test
    void anApiKeyWithControlCharactersFailsTheTestInsteadOfBreaking() throws Exception {
        var r = send("POST", BASE + "/test", all().replace(FakeBunny.API_KEY, "clave\\u0001invalida"));
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(r.getResponse().getContentAsString()).doesNotContain("invalida");
    }
}
