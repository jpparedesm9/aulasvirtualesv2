package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraSecretRefresher;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeNexora;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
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

/**
 * Platform console "Reuniones (Nexora)": key, base URL and provider settings, no secrets in any response, audit, "Probar conexión" and
 * "Conectar" against the Nexora fake (spec 2026-12-06 §4.6 and §4.7).
 */
class PlatformNexoraSettingsTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/nexora";
    static final String HOST = "aulasvirtuales.cloud";
    static final String KEY = "nx_TestKeySecret9876abcd";
    static final String OTHER_KEY = "nx_OtherKeySecret5555wxyz";
    static final String WEBHOOK_URL = "https://api.aulasvirtuales.cloud/api/webhooks/nexora";

    static int ipSeq;

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;
    @Autowired NexoraSecretRefresher refresher;

    final FakeNexora fake = FakeNexora.get();
    String root;
    String ip;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        fake.reset();
        // one rate-limit counter per test: the tests share the JVM and the minute
        ip = "198.51.102." + (++ipSeq % 250 + 1);
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
    }

    @AfterEach
    void clear() {
        for (String k : SettingKeys.NEXORA) settings.clear(rootId, k);
    }

    MvcTestResult get() { return mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult send(String method, String uri, String json) {
        var req = method.equals("PUT") ? mvc.put().uri(uri) : mvc.post().uri(uri);
        return req.header("Host", HOST).header("Authorization", "Bearer " + root).header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    void saveKey() { assertThat(send("PUT", BASE, "{\"apiKey\":\"" + KEY + "\"}")).hasStatusOk(); }

    String stored(String key) { return settings.fresh().values().get(key); }

    @Test
    void getNeverReturnsSecrets() throws Exception {
        assertThat(get()).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
        saveKey();
        fake.setSecret("whsec-test-secret-00001111");
        assertThat(send("POST", BASE + "/connect", "")).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);

        var g = get();
        assertThat(g).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(g).bodyJson().extractingPath("$.apiKeySet").isEqualTo(true);
        assertThat(g).bodyJson().extractingPath("$.connected").isEqualTo(true);
        assertThat(g).bodyJson().extractingPath("$.provider").isEqualTo("REALTIMEKIT");
        assertThat(g).bodyJson().extractingPath("$.baseUrl").isEqualTo("");
        assertThat(g).bodyJson().extractingPath("$.webhookUrl").isEqualTo(WEBHOOK_URL);
        String body = g.getResponse().getContentAsString();
        assertThat(body).doesNotContain(KEY).doesNotContain("9876abcd").doesNotContain("whsec-test-secret").doesNotContain("whsec");
        // the PUT answer is the same view
        String put = send("PUT", BASE, "{\"provider\":\"NEXORA\"}").getResponse().getContentAsString();
        assertThat(put).doesNotContain(KEY).doesNotContain("whsec");
    }

    @Test
    void putStoresKeyEncryptedAndRejectsMalformed() {
        var ok = send("PUT", BASE, "{\"apiKey\":\"" + KEY + "\",\"baseUrl\":\"" + fake.baseUrl() + "\"}");
        assertThat(ok).hasStatusOk().bodyJson().extractingPath("$.apiKeySet").isEqualTo(true);
        assertThat(ok).bodyJson().extractingPath("$.baseUrl").isEqualTo(fake.baseUrl());
        JdbcClient jdbc = JdbcClient.create(dataSource);
        byte[] cipher = jdbc.sql("select value_cipher from platform_setting where key = :k").param("k", SettingKeys.NEXORA_API_KEY)
                .query(byte[].class).single();
        assertThat(new String(cipher, StandardCharsets.ISO_8859_1)).doesNotContain(KEY);
        assertThat(jdbc.sql("select value_plain from platform_setting where key = :k").param("k", SettingKeys.NEXORA_API_KEY)
                .query(String.class).optional()).isEmpty();
        assertThat(stored(SettingKeys.NEXORA_API_KEY)).isEqualTo(KEY);

        var badKey = send("PUT", BASE, "{\"apiKey\":\"sin-prefijo\"}");
        assertThat(badKey).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(badKey).bodyJson().extractingPath("$.field").isEqualTo(SettingKeys.NEXORA_API_KEY);
        assertThat(send("PUT", BASE, "{\"baseUrl\":\"http://nexora.example.com\"}")).hasStatus(422)
                .bodyJson().extractingPath("$.field").isEqualTo(SettingKeys.NEXORA_BASE_URL);
        assertThat(send("PUT", BASE, "{\"provider\":\"ZOOM\"}")).hasStatus(422)
                .bodyJson().extractingPath("$.field").isEqualTo(SettingKeys.MEETINGS_PROVIDER);
        // a valid value next to an invalid one is not stored either
        assertThat(send("PUT", BASE, "{\"provider\":\"NEXORA\",\"apiKey\":\"mal formada\"}")).hasStatus(422);
        assertThat(get()).bodyJson().extractingPath("$.provider").isEqualTo("REALTIMEKIT");
        assertThat(stored(SettingKeys.NEXORA_API_KEY)).isEqualTo(KEY);
    }

    @Test
    void putBlankKeepsTheKeyAndBlankBaseUrlAndProviderAreCleared() {
        send("PUT", BASE, "{\"apiKey\":\"" + KEY + "\",\"baseUrl\":\"" + fake.baseUrl() + "\",\"provider\":\"NEXORA\"}");
        assertThat(get()).bodyJson().extractingPath("$.provider").isEqualTo("NEXORA");

        var r = send("PUT", BASE, "{\"apiKey\":\"  \",\"baseUrl\":\"\",\"provider\":\"\"}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.apiKeySet").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.baseUrl").isEqualTo("");
        assertThat(r).bodyJson().extractingPath("$.provider").isEqualTo("REALTIMEKIT");
        assertThat(stored(SettingKeys.NEXORA_API_KEY)).isEqualTo(KEY);
        assertThat(stored(SettingKeys.MEETINGS_PROVIDER)).isNull();
        // an absent field changes nothing
        assertThat(send("PUT", BASE, "{\"provider\":\"NEXORA\"}")).hasStatusOk().bodyJson().extractingPath("$.apiKeySet").isEqualTo(true);
    }

    @Test
    void changingTheKeyForgetsTheWebhookSecretButSavingTheSameKeyDoesNot() {
        saveKey();
        assertThat(send("POST", BASE + "/connect", "")).hasStatusOk();
        assertThat(get()).bodyJson().extractingPath("$.connected").isEqualTo(true);

        assertThat(send("PUT", BASE, "{\"apiKey\":\"" + KEY + "\"}")).hasStatusOk().bodyJson().extractingPath("$.connected").isEqualTo(true);
        assertThat(send("PUT", BASE, "{\"apiKey\":\"" + OTHER_KEY + "\"}")).hasStatusOk().bodyJson().extractingPath("$.connected").isEqualTo(false);
        assertThat(stored(SettingKeys.NEXORA_WEBHOOK_SECRET)).isNull();
    }

    @Test
    void theRefreshAfterAKeyChangeDoesNotMakeItConnected() {
        saveKey();
        assertThat(send("POST", BASE + "/connect", "")).hasStatusOk();
        assertThat(send("PUT", BASE, "{\"apiKey\":\"" + OTHER_KEY + "\"}")).hasStatusOk().bodyJson().extractingPath("$.connected").isEqualTo(false);
        fake.reset();

        refresher.refresh();

        // the URL was never registered for the new key's tenant: only "Conectar" can make it connected
        assertThat(fake.requests()).isEmpty();
        assertThat(get()).bodyJson().extractingPath("$.connected").isEqualTo(false);
        assertThat(stored(SettingKeys.NEXORA_WEBHOOK_SECRET)).isNull();
    }

    @Test
    void putIsAuditedWithoutValues() {
        saveKey();
        var entry = settings.recentAudit(50).stream().filter(e -> "setting.update".equals(e.action())).findFirst().orElseThrow();
        assertThat(entry.actor()).isEqualTo(rootId);
        assertThat(entry.detail()).contains(SettingKeys.NEXORA_API_KEY);
        for (var e : settings.recentAudit(50)) assertThat(e.action() + " " + e.key() + " " + e.detail()).doesNotContain(KEY);
    }

    @Test
    void testReportsOkAgainstFake() throws Exception {
        saveKey();
        var r = send("POST", BASE + "/test", "");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.error").isNull();
        assertThat(fake.requests()).anyMatch(q -> q.method().equals("GET") && q.path().equals("/v1/key") && ("Bearer " + KEY).equals(q.authorization()));
        assertThat(r.getResponse().getContentAsString()).doesNotContain(KEY).doesNotContain(fake.baseUrl());
        var audit = settings.recentAudit(50).stream().filter(e -> "calendar.nexora.test".equals(e.action())).findFirst().orElseThrow();
        assertThat(audit.actor()).isEqualTo(rootId);
        assertThat(audit.detail()).contains("ok=true").doesNotContain(KEY);
    }

    @Test
    void testNamesSuspendedBudgetAndWrongService() throws Exception {
        saveKey();
        fake.failNextWith(402, "TENANT_SUSPENDED");
        var suspended = send("POST", BASE + "/test", "");
        assertThat(suspended).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(suspended).bodyJson().extractingPath("$.error").isEqualTo("TENANT_SUSPENDED");

        fake.failNextWith(402, "BUDGET_EXCEEDED");
        assertThat(send("POST", BASE + "/test", "")).hasStatusOk().bodyJson().extractingPath("$.error").isEqualTo("BUDGET_EXCEEDED");

        fake.failNextWith(403, "KEY_SERVICE_MISMATCH");
        var wrong = send("POST", BASE + "/test", "");
        assertThat(wrong).hasStatusOk().bodyJson().extractingPath("$.error").isEqualTo("KEY_SERVICE_MISMATCH");
        // never the body or message of Nexora's answer
        assertThat(wrong.getResponse().getContentAsString()).doesNotContain(FakeNexora.ERROR_MARKER).doesNotContain(KEY);

        fake.failNextWith(401, "INVALID_KEY");
        assertThat(send("POST", BASE + "/test", "")).hasStatusOk().bodyJson().extractingPath("$.error").isEqualTo("INVALID_KEY");
        // an answer that is not Nexora's gives a fixed reason
        fake.failNextWithBody(502, "<html>proxy error</html>");
        assertThat(send("POST", BASE + "/test", "")).hasStatusOk().bodyJson().extractingPath("$.error").isEqualTo("http");
    }

    @Test
    void testReportsNotConfiguredWhenThereIsNoKey() {
        var r = send("POST", BASE + "/test", "");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.error").isEqualTo("not-configured");
        assertThat(fake.requests()).isEmpty();
    }

    @Test
    void testWithBodyUsesTheProposedKeyAndDoesNotPersist() {
        saveKey();
        var r = send("POST", BASE + "/test", "{\"apiKey\":\"" + OTHER_KEY + "\"}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(fake.requests()).anyMatch(q -> ("Bearer " + OTHER_KEY).equals(q.authorization()));
        assertThat(stored(SettingKeys.NEXORA_API_KEY)).isEqualTo(KEY);
        // a blank key falls back to the saved one; an invalid value is rejected like in the PUT
        fake.reset();
        assertThat(send("POST", BASE + "/test", "{\"apiKey\":\"\"}")).hasStatusOk();
        assertThat(fake.requests()).anyMatch(q -> ("Bearer " + KEY).equals(q.authorization()));
        assertThat(send("POST", BASE + "/test", "{\"apiKey\":\"mal\"}")).hasStatus(422)
                .bodyJson().extractingPath("$.field").isEqualTo(SettingKeys.NEXORA_API_KEY);
    }

    @Test
    void connectRegistersWebhookUrlAndStoresSecret() throws Exception {
        saveKey();
        fake.setSecret("whsec-connect-secret-0001");
        var r = send("POST", BASE + "/connect", "");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.error").isNull();

        var req = fake.requests().stream().filter(q -> q.path().equals("/v1/integration/connect")).findFirst().orElseThrow();
        assertThat(req.method()).isEqualTo("POST");
        assertThat(req.authorization()).isEqualTo("Bearer " + KEY);
        assertThat(JsonPath.<String>read(req.body(), "$.webhookUrl")).isEqualTo(WEBHOOK_URL).endsWith("/api/webhooks/nexora");
        assertThat(stored(SettingKeys.NEXORA_WEBHOOK_SECRET)).isEqualTo("whsec-connect-secret-0001");
        assertThat(get()).bodyJson().extractingPath("$.connected").isEqualTo(true);
        assertThat(r.getResponse().getContentAsString()).doesNotContain("whsec").doesNotContain(KEY);
        var audit = settings.recentAudit(50).stream().filter(e -> "calendar.nexora.connect".equals(e.action())).findFirst().orElseThrow();
        assertThat(audit.actor()).isEqualTo(rootId);
        assertThat(audit.detail()).contains("ok=true").doesNotContain("whsec");
    }

    @Test
    void connectIsIdempotent() {
        saveKey();
        fake.setSecret("whsec-connect-secret-0002");
        assertThat(send("POST", BASE + "/connect", "")).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(send("POST", BASE + "/connect", "")).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(stored(SettingKeys.NEXORA_WEBHOOK_SECRET)).isEqualTo("whsec-connect-secret-0002");
        assertThat(fake.requests().stream().filter(q -> q.path().equals("/v1/integration/connect"))).hasSize(2)
                .allSatisfy(q -> assertThat(JsonPath.<String>read(q.body(), "$.webhookUrl")).isEqualTo(WEBHOOK_URL));
        assertThat(get()).bodyJson().extractingPath("$.connected").isEqualTo(true);
    }

    @Test
    void connectReportsNotConfiguredAndNamesFailuresWithoutStoringAnything() throws Exception {
        var none = send("POST", BASE + "/connect", "");
        assertThat(none).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(none).bodyJson().extractingPath("$.error").isEqualTo("not-configured");
        assertThat(fake.requests()).isEmpty();

        saveKey();
        fake.failNextWith(429, "RATE_LIMITED");
        var limited = send("POST", BASE + "/connect", "");
        assertThat(limited).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(limited).bodyJson().extractingPath("$.error").isEqualTo("RATE_LIMITED");
        assertThat(limited.getResponse().getContentAsString()).doesNotContain(FakeNexora.ERROR_MARKER);
        assertThat(stored(SettingKeys.NEXORA_WEBHOOK_SECRET)).isNull();
        assertThat(get()).bodyJson().extractingPath("$.connected").isEqualTo(false);
    }

    @Test
    void nonPlatformUserGets403() {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("nxset");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(admin, BASE)).hasStatus(403);
        assertThat(api.put(admin, BASE, "{\"apiKey\":\"" + KEY + "\"}")).hasStatus(403);
        assertThat(api.post(admin, BASE + "/test", "")).hasStatus(403);
        assertThat(api.post(admin, BASE + "/connect", "")).hasStatus(403);
        assertThat(fake.requests()).isEmpty();
        assertThat(stored(SettingKeys.NEXORA_API_KEY)).isNull();
    }

    @Test
    void updateBodyToStringNeverPrintsTheKey() {
        var update = new PlatformNexoraDtos.NexoraUpdate("nx_SECRET-KEY-123", "https://nexora.example.com", "NEXORA");

        String text = update.toString();

        assertThat(text).doesNotContain("nx_SECRET-KEY-123").contains("https://nexora.example.com", "NEXORA");
    }
}
