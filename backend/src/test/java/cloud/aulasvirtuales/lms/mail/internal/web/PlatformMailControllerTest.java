package cloud.aulasvirtuales.lms.mail.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.mail.internal.RoutingEmailSender;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBrevo;
import cloud.aulasvirtuales.lms.support.FakeCloudflare;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import static org.awaitility.Awaitility.await;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformMailControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/mail";
    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;
    @Autowired RoutingEmailSender router;

    String root;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        FakeBrevo.get().reset();
        FakeCloudflare.get().reset();
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
    }

    @AfterEach
    void clear() {
        for (String k : SettingKeys.MAIL) settings.clear(rootId, k);
    }

    MvcTestResult get() { return mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult send(String method, String uri, String json) {
        var req = method.equals("PUT") ? mvc.put().uri(uri) : mvc.post().uri(uri);
        return req.header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    static String brevo() {
        return "{\"provider\":\"brevo\",\"fromAddress\":\"no-reply@aulasvirtuales.cloud\",\"fromName\":\"Aulas Virtuales\",\"replyTo\":\"\",\"brevoApiKey\":\"%s\"}"
                .formatted(FakeBrevo.API_KEY);
    }

    static String cloudflare(String provider) {
        return ("{%s\"fromAddress\":\"noreply@aulasvirtuales.cloud\",\"fromName\":\"Aulas Virtuales\",\"replyTo\":\"\","
                + "\"cloudflareAccountId\":\"%s\",\"cloudflareApiToken\":\"%s\"}")
                .formatted(provider == null ? "" : "\"provider\":\"" + provider + "\",", FakeCloudflare.ACCOUNT_ID, FakeCloudflare.API_TOKEN);
    }

    @Test
    void onlyPlatformAdmins() {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("mail");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(admin, BASE)).hasStatus(403);
    }

    @Test
    void startsInLogOnlyMode() {
        var r = get();
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.provider").isEqualTo("log");
        assertThat(r).bodyJson().extractingPath("$.configured").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.fields.length()").isEqualTo(7);
    }

    @Test
    void savesBrevoWithTheKeyEncryptedAndThenSendsThroughIt() throws Exception {
        var r = send("PUT", BASE, brevo());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.provider").isEqualTo("brevo");
        assertThat(r).bodyJson().extractingPath("$.fields[?(@.key=='mail.brevo.api_key')].last4").isEqualTo(List.of("0000"));
        assertThat(r.getResponse().getContentAsString()).doesNotContain(FakeBrevo.API_KEY);

        router.send(new EmailMessage("ana@example.test", "Hola", "Cuerpo"));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(FakeBrevo.get().sent()).singleElement().satisfies(s -> {
            assertThat(s.to()).isEqualTo("ana@example.test");
            assertThat(s.from()).isEqualTo("no-reply@aulasvirtuales.cloud");
            assertThat(s.fromName()).isEqualTo("Aulas Virtuales");
        }));
    }

    @Test
    void rejectsInvalidValuesAndAnIncompleteProvider() throws Exception {
        assertThat(send("PUT", BASE, "{\"provider\":\"smtp\"}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"fromAddress\":\"Aulas <no-reply@x.test>\"}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"fromName\":\"Aulas\\r\\nBcc: x@y.test\"}")).hasStatus(422);
        var incomplete = send("PUT", BASE, "{\"provider\":\"brevo\"}");
        assertThat(incomplete).hasStatus(422);
        assertThat(incomplete).bodyJson().extractingPath("$.missing").isEqualTo(List.of("mail.from_address", "mail.brevo.api_key"));
        assertThat(get()).bodyJson().extractingPath("$.provider").isEqualTo("log");
    }

    @Test
    void testVerifiesTheProposedKeyWithoutSavingOrSending() throws Exception {
        var ok = send("POST", BASE + "/test", "{\"settings\":" + brevo() + "}");
        assertThat(ok).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(FakeBrevo.get().sent()).isEmpty();
        assertThat(get()).bodyJson().extractingPath("$.provider").isEqualTo("log");

        var bad = send("POST", BASE + "/test", "{\"settings\":" + brevo().replace(FakeBrevo.API_KEY, "xkeysib-equivocada-1234567") + "}");
        assertThat(bad).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(bad).bodyJson().extractingPath("$.step").isEqualTo("verify");
        assertThat(bad.getResponse().getContentAsString()).doesNotContain("xkeysib-equivocada");
        assertThat(settings.recentAudit(10)).anyMatch(e -> "mail.test".equals(e.action()) && e.detail().contains("ok=false"));
        assertThat(settings.recentAudit(10)).noneMatch(e -> e.detail() != null && e.detail().contains("xkeysib"));
    }

    @Test
    void testCanSendARealTestMessage() {
        send("PUT", BASE, brevo());
        var r = send("POST", BASE + "/test", "{\"sendTo\":\"ops@example.test\"}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(FakeBrevo.get().sent()).singleElement().satisfies(s -> assertThat(s.to()).isEqualTo("ops@example.test"));
        assertThat(send("POST", BASE + "/test", "{\"sendTo\":\"no-es-correo\"}")).hasStatus(422);
    }

    /** R7: un sendTo con CR/LF (inyección de cabeceras) se rechaza antes de llegar al proveedor. */
    @Test
    void testRejectsASendToWithLineBreaksBeforeReachingTheProvider() {
        send("PUT", BASE, brevo());
        var r = send("POST", BASE + "/test", "{\"sendTo\":\"ops@example.test\\r\\nBcc: x@y.test\"}");
        assertThat(r).hasStatus(422);
        assertThat(r).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(FakeBrevo.get().sent()).isEmpty();
    }

    @Test
    void testReportsWhatIsMissing() {
        var r = send("POST", BASE + "/test", "{\"settings\":{\"provider\":\"brevo\"}}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.step").isEqualTo("config");
    }

    /** Regla PUT: un secreto en blanco conserva el vigente. */
    @Test
    void putWithABlankApiKeyKeepsTheSavedKey() {
        send("PUT", BASE, brevo());

        var r = send("PUT", BASE, "{\"fromName\":\"Otro nombre\",\"brevoApiKey\":\"\"}");

        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.fields[?(@.key=='mail.brevo.api_key')].last4").isEqualTo(List.of("0000"));
        assertThat(settings.fresh().values().get(SettingKeys.MAIL_FROM_NAME)).isEqualTo("Otro nombre");
        assertThat(settings.fresh().values().get(SettingKeys.MAIL_BREVO_API_KEY)).isEqualTo(FakeBrevo.API_KEY);
    }

    /** Regla PUT: un no secreto en blanco lo borra; si el proveedor elegido lo exige, 422 y no se cambia nada. */
    @Test
    void putBlankingARequiredFieldIsRejectedAndChangesNothing() {
        send("PUT", BASE, brevo());

        var r = send("PUT", BASE, "{\"fromAddress\":\"\",\"fromName\":\"No debe guardarse\"}");

        assertThat(r).hasStatus(422);
        assertThat(r).bodyJson().extractingPath("$.missing").isEqualTo(List.of("mail.from_address"));
        assertThat(settings.fresh().values().get(SettingKeys.MAIL_FROM_ADDRESS)).isEqualTo("no-reply@aulasvirtuales.cloud");
        assertThat(settings.fresh().values().get(SettingKeys.MAIL_FROM_NAME)).isEqualTo("Aulas Virtuales");
        assertThat(get()).bodyJson().extractingPath("$.configured").isEqualTo(true);
    }

    /** POST /test sin cuerpo (body == null): usa lo guardado, no envía nada y no cambia nada. */
    @Test
    void testWithNoBodyAtAllVerifiesTheSavedConfig() {
        send("PUT", BASE, brevo());
        var before = settings.fresh().values();

        var r = mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).exchange();

        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(FakeBrevo.get().sent()).isEmpty();
        assertThat(settings.fresh().values()).isEqualTo(before);
    }

    @Test
    void savesCloudflareWithTheTokenEncryptedAndThenSendsThroughIt() throws Exception {
        var r = send("PUT", BASE, cloudflare("cloudflare"));
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.provider").isEqualTo("cloudflare");
        assertThat(r.getResponse().getContentAsString()).doesNotContain(FakeCloudflare.API_TOKEN);
        assertThat(settings.fresh().values().get(SettingKeys.MAIL_CLOUDFLARE_API_TOKEN)).isEqualTo(FakeCloudflare.API_TOKEN);

        router.send(new EmailMessage("ana@example.test", "Hola", "Cuerpo"));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(FakeCloudflare.get().sent()).singleElement().satisfies(s -> {
            assertThat(s.to()).isEqualTo("ana@example.test");
            assertThat(s.from()).isEqualTo("noreply@aulasvirtuales.cloud");
            assertThat(s.fromName()).isEqualTo("Aulas Virtuales");
        }));
        assertThat(FakeBrevo.get().sent()).isEmpty();
    }

    /** Sin proveedor guardado, Cloudflare completo es el proveedor por defecto. */
    @Test
    void cloudflareIsTheDefaultWhenNoProviderIsStored() {
        var r = send("PUT", BASE, cloudflare(null));

        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.provider").isEqualTo("cloudflare");
        assertThat(r).bodyJson().extractingPath("$.configured").isEqualTo(true);
    }

    @Test
    void rejectsAnInvalidCloudflareAccountIdAndReportsWhatIsMissing() {
        assertThat(send("PUT", BASE, "{\"cloudflareAccountId\":\"../user\"}")).hasStatus(422);
        var incomplete = send("PUT", BASE, "{\"provider\":\"cloudflare\"}");
        assertThat(incomplete).hasStatus(422);
        assertThat(incomplete).bodyJson().extractingPath("$.missing")
                .isEqualTo(List.of("mail.from_address", "mail.cloudflare.account_id", "mail.cloudflare.api_token"));
    }

    @Test
    void testVerifiesTheCloudflareTokenAndCanSendATestMessage() {
        var ok = send("POST", BASE + "/test", "{\"settings\":" + cloudflare("cloudflare") + "}");
        assertThat(ok).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(FakeCloudflare.get().sent()).isEmpty();

        send("PUT", BASE, cloudflare("cloudflare"));
        var sent = send("POST", BASE + "/test", "{\"sendTo\":\"ops@example.test\"}");
        assertThat(sent).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(FakeCloudflare.get().sent()).singleElement().satisfies(s -> assertThat(s.to()).isEqualTo("ops@example.test"));
    }
}
