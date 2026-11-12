package cloud.aulasvirtuales.lms.auth.internal.sso.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.auth.SsoProviders;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeOidc;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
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

class SsoSettingsControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/sso";
    static final String HOST = "aulasvirtuales.cloud";
    static final String GOOGLE_SECRET = "GOCSPX-test-secret-0001";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired SsoProviders providers;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    String root;
    UUID rootId;
    /** IP propia de cada test: el límite de /test es por IP y minuto. */
    String ip;

    @BeforeEach
    void login() throws Exception {
        FakeOidc.get().reset();
        ip = "10.79." + (java.util.concurrent.ThreadLocalRandom.current().nextInt(250) + 1) + "." + (java.util.concurrent.ThreadLocalRandom.current().nextInt(250) + 1);
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
    }

    @AfterEach
    void clear() {
        FakeOidc.get().reset();
        for (String k : SettingKeys.AUTH_SSO) settings.clear(rootId, k);
    }

    MvcTestResult get() { return mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult send(String method, String uri, String json) {
        var req = method.equals("PUT") ? mvc.put().uri(uri) : mvc.post().uri(uri);
        return req.header("Host", HOST).header("Authorization", "Bearer " + root).header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    static String google() {
        return "{\"google\":{\"clientId\":\"1234567890-abc.apps.googleusercontent.com\",\"clientSecret\":\"" + GOOGLE_SECRET + "\"}}";
    }

    static String microsoft(String expires) {
        return "{\"microsoft\":{\"clientId\":\"6731de76-14a6-49ae-97bc-6eba6914391e\",\"clientSecret\":\"Ms~secret-value-0002\",\"secretExpiresAt\":\""
                + expires + "\"}}";
    }

    @Test
    void onlyPlatformAdmins() {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("sso");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(admin, BASE)).hasStatus(403);
        assertThat(api.post(admin, BASE + "/test", "{\"provider\":\"google\"}")).hasStatus(403);
    }

    @Test
    void startsEmpty() {
        var r = get();
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.google.secretSet").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.microsoft.secretExpiresAt").isNull();
        assertThat(r).bodyJson().extractingPath("$.microsoft.expiresSoon").isEqualTo(false);
        assertThat(providers.configured("google")).isFalse();
    }

    @Test
    void savesTheSecretEncryptedAndNeverReturnsIt() throws Exception {
        var r = send("PUT", BASE, google());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.google.secretSet").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.google.clientId").isEqualTo("1234567890-abc.apps.googleusercontent.com");
        assertThat(get().getResponse().getContentAsString()).doesNotContain(GOOGLE_SECRET);
        byte[] cipher = JdbcClient.create(dataSource).sql("select value_cipher from platform_setting where key = 'auth.google.client_secret'")
                .query(byte[].class).single();
        assertThat(new String(cipher)).doesNotContain(GOOGLE_SECRET);
        assertThat(providers.configured("google")).isTrue();
        assertThat(providers.credentials("google")).hasValueSatisfying(c -> {
            assertThat(c.clientId()).isEqualTo("1234567890-abc.apps.googleusercontent.com");
            assertThat(c.clientSecret()).isEqualTo(GOOGLE_SECRET);
        });
        assertThat(providers.configured("microsoft")).isFalse();
        assertThat(providers.credentials("github")).isEmpty();
    }

    @Test
    void aBlankSecretKeepsTheSavedOneAndABlankIdClearsIt() {
        send("PUT", BASE, google());
        var r = send("PUT", BASE, "{\"google\":{\"clientId\":\"9999999999-new.apps.googleusercontent.com\",\"clientSecret\":\"\"}}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.google.secretSet").isEqualTo(true);
        assertThat(providers.credentials("google")).hasValueSatisfying(c -> assertThat(c.clientSecret()).isEqualTo(GOOGLE_SECRET));
        var cleared = send("PUT", BASE, "{\"google\":{\"clientId\":\"\"}}");
        assertThat(cleared).bodyJson().extractingPath("$.google.clientId").isEqualTo("");
        assertThat(providers.configured("google")).isFalse();
    }

    @Test
    void warnsThirtyDaysBeforeTheMicrosoftSecretExpires() {
        LocalDate today = LocalDate.now(java.time.ZoneOffset.UTC);
        var in30 = send("PUT", BASE, microsoft(today.plusDays(30).toString()));
        assertThat(in30).hasStatusOk().bodyJson().extractingPath("$.microsoft.expiresSoon").isEqualTo(true);
        assertThat(in30).bodyJson().extractingPath("$.microsoft.secretExpiresAt").isEqualTo(today.plusDays(30).toString());
        var in31 = send("PUT", BASE, microsoft(today.plusDays(31).toString()));
        assertThat(in31).bodyJson().extractingPath("$.microsoft.expiresSoon").isEqualTo(false);
        var expired = send("PUT", BASE, microsoft(today.minusDays(1).toString()));
        assertThat(expired).bodyJson().extractingPath("$.microsoft.expiresSoon").isEqualTo(true);
        assertThat(send("PUT", BASE, "{\"microsoft\":{\"secretExpiresAt\":\"\"}}")).bodyJson().extractingPath("$.microsoft.secretExpiresAt").isNull();
    }

    @Test
    void rejectsInvalidValues() {
        assertThat(send("PUT", BASE, "{\"microsoft\":{\"secretExpiresAt\":\"31/12/2027\"}}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"google\":{\"clientId\":\"con espacios y mas\"}}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"google\":{\"clientSecret\":\"corto\"}}")).hasStatus(422);
        assertThat(send("POST", BASE + "/test", "{\"provider\":\"github\"}")).hasStatus(422);
    }

    @Test
    void testChecksTheCredentialsAndTheDiscovery() throws Exception {
        var incomplete = send("POST", BASE + "/test", "{\"provider\":\"google\"}");
        assertThat(incomplete).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);

        send("PUT", BASE, google());
        send("PUT", BASE, microsoft(LocalDate.now(java.time.ZoneOffset.UTC).plusDays(300).toString()));
        assertThat(send("POST", BASE + "/test", "{\"provider\":\"google\"}")).bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(send("POST", BASE + "/test", "{\"provider\":\"microsoft\"}")).bodyJson().extractingPath("$.ok").isEqualTo(true);

        FakeOidc.get().failWith(503);
        var down = send("POST", BASE + "/test", "{\"provider\":\"google\"}");
        assertThat(down).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(down.getResponse().getContentAsString()).doesNotContain(GOOGLE_SECRET);
    }

    @Test
    void exposesTheRedirectUrisBuiltFromTheCallbackBaseUrl() {
        var r = get();
        assertThat(r).bodyJson().extractingPath("$.redirectUris.google").isEqualTo("https://aulasvirtuales.cloud/sso/callback/google");
        assertThat(r).bodyJson().extractingPath("$.redirectUris.microsoft").isEqualTo("https://aulasvirtuales.cloud/sso/callback/microsoft");
    }

    @Test
    void limitsTheTestEndpointToTenCallsPerMinutePerIp() {
        for (int i = 0; i < 10; i++) assertThat(send("POST", BASE + "/test", "{\"provider\":\"google\"}")).hasStatusOk();
        assertThat(send("POST", BASE + "/test", "{\"provider\":\"google\"}")).hasStatus(429);
    }

    @Test
    void auditEntriesHoldKeyNamesNeverTheSecret() throws Exception {
        send("PUT", BASE, google());
        send("POST", BASE + "/test", "{\"provider\":\"google\"}");
        var details = JdbcClient.create(dataSource)
                .sql("select action, detail from platform_audit where actor = :a and action in ('setting.update','sso.test') order by at desc limit 2")
                .param("a", rootId).query((rs, i) -> rs.getString(1) + "|" + rs.getString(2)).list();
        assertThat(details).hasSize(2);
        assertThat(details).anyMatch(d -> d.startsWith("setting.update|") && d.contains("auth.google.client_secret"));
        assertThat(details).anyMatch(d -> d.startsWith("sso.test|") && d.contains("provider=google"));
        assertThat(String.join(" ", details)).doesNotContain(GOOGLE_SECRET).doesNotContain("1234567890-abc");
    }
}
