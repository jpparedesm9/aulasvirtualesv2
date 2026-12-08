package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeRealtimeKit;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Class: PlatformRealtimeKitSettingsTest
 *
 * Platform console "Reuniones (RealtimeKit)": settings, secret masking, audit trail and the connection test (spec 2026-11-03 section 6).
 */
@Import(PlatformRealtimeKitSettingsTest.MemoryStorage.class)
class PlatformRealtimeKitSettingsTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    static final String BASE = "/api/platform/settings/realtimekit";
    static final String HOST = "aulasvirtuales.cloud";
    static final String ACCOUNT = "0123456789abcdef0123456789abcdef";
    static final String APP = "11111111-2222-3333-4444-555555555555";
    static final String TOKEN = "rtk_api_token_Secret9876";
    static final String ACCESS_KEY = "inbox_access_Key4321";
    static final String SECRET_KEY = "inbox_secret_Key5555";
    static final String BUCKET = "bandeja-test";

    static int ipSeq;

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;

    final FakeRealtimeKit fake = FakeRealtimeKit.get();
    String root;
    String ip;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        fake.reset();
        // one rate-limit counter per test: the tests share the JVM and the minute
        ip = "198.51.101." + (++ipSeq % 250 + 1);
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
    }

    @AfterEach
    void clear() {
        for (String k : SettingKeys.REALTIMEKIT) settings.clear(rootId, k);
    }

    MvcTestResult get() { return mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult send(String method, String uri, String json) {
        var req = method.equals("PUT") ? mvc.put().uri(uri) : mvc.post().uri(uri);
        return req.header("Host", HOST).header("Authorization", "Bearer " + root).header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    /** All the required fields (presets aside), pointing at the bucket {@code bucket}. */
    String all(String bucket) {
        return ("{\"accountId\":\"%s\",\"appId\":\"%s\",\"apiToken\":\"%s\",\"inboxBucket\":\"%s\",\"inboxAccessKey\":\"%s\","
                + "\"inboxSecretKey\":\"%s\"}").formatted(ACCOUNT, APP, TOKEN, bucket, ACCESS_KEY, SECRET_KEY);
    }

    String all() { return all(BUCKET); }

    String field(String key, String attr) { return "$.fields[?(@.key=='" + key + "')]." + attr; }

    @Test
    void getMasksSecrets() throws Exception {
        assertThat(send("PUT", BASE, all().replace("}", ",\"presetHost\":\"mi_host\"}"))).hasStatusOk();
        var g = get();
        assertThat(g).hasStatusOk().bodyJson().extractingPath("$.fields.length()").isEqualTo(8);
        for (String k : List.of(SettingKeys.REALTIMEKIT_API_TOKEN, SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY, SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY)) {
            assertThat(g).bodyJson().extractingPath(field(k, "secret")).isEqualTo(List.of(true));
            assertThat(g).bodyJson().extractingPath(field(k, "value")).isEqualTo(Arrays.asList((Object) null));
        }
        assertThat(g).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_API_TOKEN, "last4")).isEqualTo(List.of("9876"));
        assertThat(g).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY, "last4")).isEqualTo(List.of("4321"));
        assertThat(g).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY, "last4")).isEqualTo(List.of("5555"));
        // non-secrets are returned as they are
        assertThat(g).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_ACCOUNT_ID, "value")).isEqualTo(List.of(ACCOUNT));
        assertThat(g).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_APP_ID, "value")).isEqualTo(List.of(APP));
        assertThat(g).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_INBOX_BUCKET, "value")).isEqualTo(List.of(BUCKET));
        assertThat(g).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_PRESET_HOST, "value")).isEqualTo(List.of("mi_host"));
        String body = g.getResponse().getContentAsString();
        assertThat(body).doesNotContain(TOKEN).doesNotContain(ACCESS_KEY).doesNotContain(SECRET_KEY);
    }

    @Test
    void putValidatesAccountId() {
        var bad = send("PUT", BASE, "{\"accountId\":\"no-es-hexadecimal\"}");
        assertThat(bad).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(bad).bodyJson().extractingPath("$.field").isEqualTo(SettingKeys.REALTIMEKIT_ACCOUNT_ID);
        // nothing was saved: the rejection happens before writing
        assertThat(get()).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_ACCOUNT_ID, "set")).isEqualTo(List.of(false));
        // and an invalid value next to a valid one does not leave the valid one saved
        assertThat(send("PUT", BASE, "{\"inboxBucket\":\"" + BUCKET + "\",\"appId\":\"no-uuid\"}")).hasStatus(422)
                .bodyJson().extractingPath("$.field").isEqualTo(SettingKeys.REALTIMEKIT_APP_ID);
        assertThat(get()).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_INBOX_BUCKET, "set")).isEqualTo(List.of(false));
    }

    @Test
    void putWithBlankSecretKeepsTheSavedOne() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        var kept = send("PUT", BASE, "{\"apiToken\":\"\",\"inboxSecretKey\":\"   \"}");
        assertThat(kept).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(kept).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_API_TOKEN, "last4")).isEqualTo(List.of("9876"));
        assertThat(kept).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY, "last4")).isEqualTo(List.of("5555"));
        // a secret that is not sent does not change either; a new one does
        assertThat(send("PUT", BASE, "{\"appId\":\"" + APP + "\"}")).hasStatusOk()
                .bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY, "last4")).isEqualTo(List.of("4321"));
        assertThat(send("PUT", BASE, "{\"apiToken\":\"rtk_api_token_Nuevo0001\"}")).hasStatusOk()
                .bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_API_TOKEN, "last4")).isEqualTo(List.of("0001"));
    }

    @Test
    void putIsAudited() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        var entry = settings.recentAudit(50).stream().filter(e -> "calendar.realtimekit.update".equals(e.action())).findFirst().orElseThrow();
        assertThat(entry.actor()).isEqualTo(rootId);
        assertThat(entry.detail()).contains(SettingKeys.REALTIMEKIT_ACCOUNT_ID).contains(SettingKeys.REALTIMEKIT_API_TOKEN);
        for (var e : settings.recentAudit(50)) {
            String text = e.action() + " " + e.key() + " " + e.detail();
            assertThat(text).doesNotContain(TOKEN).doesNotContain(ACCESS_KEY).doesNotContain(SECRET_KEY);
        }
        // a PUT with only blank secrets changes nothing: the audit entry only names what was really sent
        assertThat(send("PUT", BASE, "{\"apiToken\":\"\"}")).hasStatusOk();
        assertThat(settings.recentAudit(50).stream().filter(e -> "calendar.realtimekit.update".equals(e.action())).findFirst().orElseThrow().id())
                .isEqualTo(entry.id());
    }

    @Test
    void configuredFlagTracksRequiredSettings() {
        assertThat(get()).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
        // the inbox is optional: account, app and token are enough
        assertThat(send("PUT", BASE, "{\"accountId\":\"" + ACCOUNT + "\",\"appId\":\"" + APP + "\",\"apiToken\":\"" + TOKEN + "\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        // but an inbox bucket needs both of its keys
        assertThat(send("PUT", BASE, "{\"inboxBucket\":\"" + BUCKET + "\",\"inboxAccessKey\":\"" + ACCESS_KEY + "\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
        // the presets are optional: with the last secret it is configured again
        assertThat(send("PUT", BASE, "{\"inboxSecretKey\":\"" + SECRET_KEY + "\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        // a blank bucket means no inbox: the keys are ignored and the rest is enough
        assertThat(send("PUT", BASE, "{\"inboxBucket\":\"\"}")).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
    }

    @Test
    void savingWithABlankInboxBucketLeavesItConfigured() {
        assertThat(send("PUT", BASE, all(""))).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(get()).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
    }

    @Test
    void testWithoutInboxReportsApiOnly() throws Exception {
        assertThat(send("PUT", BASE, all(""))).hasStatusOk();
        var r = send("POST", BASE + "/test", "");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.apiOk").isEqualTo(true);
        // null, not false: the inbox is not probed at all (a probe of the blank bucket would have produced a boolean)
        assertThat(r).bodyJson().extractingPath("$.inboxOk").isNull();
        assertThat(r).bodyJson().extractingPath("$.error").isNull();
        // pinned: the project's Jackson configuration writes the null explicitly (the frontend still treats absent the same way)
        assertThat(r.getResponse().getContentAsString()).contains("\"inboxOk\":null");
    }

    @Test
    void testReportsApiAndInbox() throws Exception {
        sendSetup();
        var r = send("POST", BASE + "/test", "");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.apiOk").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.inboxOk").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.error").isNull();
        assertThat(fake.requests()).anyMatch(q -> q.method().equals("GET") && q.path().endsWith("/presets")
                && ("Bearer " + TOKEN).equals(q.authorization()));
        assertThat(r.getResponse().getContentAsString()).doesNotContain(TOKEN).doesNotContain(fake.baseUrl());
    }

    @Test
    void testReportsApiUnreachableWithAFixedCode() throws Exception {
        sendSetup();
        fake.failNextWith(401);
        var r = send("POST", BASE + "/test", "");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.apiOk").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.inboxOk").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.error").isEqualTo("api-unreachable");
        assertThat(r.getResponse().getContentAsString()).doesNotContain("secret");
    }

    @Test
    void testReportsInboxUnreachableWithAFixedCode() {
        storage.unreachable("bandeja-rota");
        assertThat(send("PUT", BASE, all("bandeja-rota"))).hasStatusOk();
        var r = send("POST", BASE + "/test", "");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.apiOk").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.inboxOk").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.error").isEqualTo("inbox-unreachable");
    }

    @Test
    void testReportsNotConfiguredWhenEmpty() {
        var r = send("POST", BASE + "/test", "");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.apiOk").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.inboxOk").isNull();
        assertThat(r).bodyJson().extractingPath("$.error").isEqualTo("not-configured");
        assertThat(fake.requests()).isEmpty();
        // a partial body is not enough either
        assertThat(send("POST", BASE + "/test", "{\"accountId\":\"" + ACCOUNT + "\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.error").isEqualTo("not-configured");
    }

    @Test
    void testWithBodyDoesNotPersist() {
        var r = send("POST", BASE + "/test", all());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.apiOk").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.inboxOk").isEqualTo(true);
        assertThat(fake.requests()).anyMatch(q -> ("Bearer " + TOKEN).equals(q.authorization()));
        var g = get();
        assertThat(g).bodyJson().extractingPath("$.configured").isEqualTo(false);
        assertThat(g).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_API_TOKEN, "set")).isEqualTo(List.of(false));
        assertThat(g).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_ACCOUNT_ID, "set")).isEqualTo(List.of(false));
    }

    @Test
    void testWithBodyOverridesSavedAndABlankSecretKeepsTheSavedOne() {
        sendSetup();
        // a blank secret uses the stored one; the proposed (unreachable) bucket is tested without touching the stored one
        storage.unreachable("bandeja-rota");
        var r = send("POST", BASE + "/test", "{\"apiToken\":\"\",\"inboxBucket\":\"bandeja-rota\"}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.apiOk").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.error").isEqualTo("inbox-unreachable");
        assertThat(fake.requests()).anyMatch(q -> ("Bearer " + TOKEN).equals(q.authorization()));
        assertThat(get()).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_INBOX_BUCKET, "value")).isEqualTo(List.of(BUCKET));
        // an invalid value in the body is rejected just like in the PUT
        assertThat(send("POST", BASE + "/test", "{\"accountId\":\"zzz\"}")).hasStatus(422)
                .bodyJson().extractingPath("$.field").isEqualTo(SettingKeys.REALTIMEKIT_ACCOUNT_ID);
    }

    @Test
    void webhookUrlEndsWithPath() {
        assertThat(get()).hasStatusOk().bodyJson().extractingPath("$.webhookUrl").isEqualTo("https://api.aulasvirtuales.cloud/api/webhooks/realtimekit");
        assertThat(send("PUT", BASE, all())).hasStatusOk().bodyJson().extractingPath("$.webhookUrl").asString().endsWith("/api/webhooks/realtimekit");
    }

    @Test
    void nonPlatformUserGets403() {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("rtkset");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(admin, BASE)).hasStatus(403);
        assertThat(api.put(admin, BASE, all())).hasStatus(403);
        assertThat(api.post(admin, BASE + "/test", all())).hasStatus(403);
    }

    @Test
    void updateBodyToStringNeverPrintsTheSecrets() {
        var update = new PlatformRealtimeKitDtos.RealtimeKitUpdate("acct", "app-id", "TOKEN-SECRET-123", "bucket", "ACCESS-SECRET-456",
                "SECRET-SECRET-789", "host", "participant");

        String text = update.toString();

        assertThat(text).doesNotContain("TOKEN-SECRET-123", "ACCESS-SECRET-456", "SECRET-SECRET-789").contains("acct", "bucket");
    }

    @Test
    void testWithAClearedInboxBucketProbesNoInbox() {
        storage.unreachable("bandeja-rota");
        assertThat(send("PUT", BASE, all("bandeja-rota"))).hasStatusOk();
        // the form sends a cleared field as "": it means "no inbox", as it does on save, so the stored (unreachable) inbox is not probed
        var r = send("POST", BASE + "/test", "{\"inboxBucket\":\"\"}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.apiOk").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.inboxOk").isNull();
        assertThat(r).bodyJson().extractingPath("$.error").isNull();
        // nothing was saved
        assertThat(get()).bodyJson().extractingPath(field(SettingKeys.REALTIMEKIT_INBOX_BUCKET, "value")).isEqualTo(List.of("bandeja-rota"));
    }

    @Test
    void testWithoutAnInboxBucketInTheBodyProbesTheSavedInbox() {
        storage.unreachable("bandeja-rota");
        assertThat(send("PUT", BASE, all("bandeja-rota"))).hasStatusOk();
        var r = send("POST", BASE + "/test", "{\"apiToken\":\"\"}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.inboxOk").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.error").isEqualTo("inbox-unreachable");
    }

    @Test
    void testWithAClearedRequiredFieldIsNotConfigured() {
        sendSetup();
        fake.reset();
        // a cleared non-secret is empty, as after saving it: account and app are required
        for (String body : new String[] {"{\"accountId\":\"\"}", "{\"appId\":\" \"}"}) {
            assertThat(send("POST", BASE + "/test", body)).hasStatusOk().bodyJson().extractingPath("$.error").isEqualTo("not-configured");
        }
        assertThat(fake.requests()).isEmpty();
    }

    @Test
    void clearedPresetsFallBackToTheirDefaultsLikeASave() {
        var stored = new cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfig(ACCOUNT, APP, TOKEN, BUCKET, ACCESS_KEY,
                SECRET_KEY, "mi_host", "mi_participante");
        var update = new PlatformRealtimeKitDtos.RealtimeKitUpdate(null, null, "", null, " ", null, "", null);

        var proposed = update.applyTo(stored);

        assertThat(proposed.presetHost()).isEqualTo(cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfig.DEFAULT_PRESET_HOST);
        assertThat(proposed.presetParticipant()).isEqualTo("mi_participante");   // absent: kept
        assertThat(proposed.apiToken()).isEqualTo(TOKEN);                        // blank secret: kept
        assertThat(proposed.inboxAccessKey()).isEqualTo(ACCESS_KEY);
        assertThat(proposed.inboxBucket()).isEqualTo(BUCKET);
    }

    private void sendSetup() { assertThat(send("PUT", BASE, all())).hasStatusOk(); }
}
