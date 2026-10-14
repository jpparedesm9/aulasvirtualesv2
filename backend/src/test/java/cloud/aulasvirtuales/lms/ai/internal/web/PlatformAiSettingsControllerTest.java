package cloud.aulasvirtuales.lms.ai.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfigProvider;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.AiTestSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeAnthropic;
import cloud.aulasvirtuales.lms.support.FakeBedrock;
import cloud.aulasvirtuales.lms.support.FakeDeepInfra;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformAiSettingsControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/ai";
    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;
    @Autowired JdbcTemplate jdbc;
    @Autowired AiProviderProbe probe;
    @Autowired AiConfigProvider configProvider;

    String root;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        FakeDeepInfra.get().reset();
        FakeAnthropic.get().reset();
        FakeBedrock.get().reset();
        jdbc.update("DELETE FROM platform_audit WHERE action IN ('ai.test', 'ai.settings.update')");
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
    }

    @AfterEach
    void clear() { AiTestSettings.clear(settings, rootId); }

    MvcTestResult get() { return mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult send(String method, String uri, String json) {
        var req = method.equals("PUT") ? mvc.put().uri(uri) : mvc.post().uri(uri);
        return req.header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    String all() {
        return """
                {"bedrockRegion":"us-east-1","bedrockAccessKey":"%s","bedrockSecretKey":"%s","deepInfraApiKey":"%s","deepInfraBaseUrl":"%s",
                 "queueMaxWaitMs":"20000"}""".formatted(AiTestSettings.AWS_ACCESS, AiTestSettings.AWS_SECRET, AiTestSettings.DEEPINFRA_KEY, FakeDeepInfra.get().baseUrl());
    }

    @Test
    void onlyPlatformAdmins() {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("ais");
        TenantApi api = new TenantApi(mvc, t.host());
        assertThat(api.get(api.login(t.adminEmail(), t.adminPassword()), BASE)).hasStatus(403);
    }

    @Test
    void startsUnconfiguredWithThirteenFields() {
        var r = get();
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.bedrockConfigured").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.deepInfraConfigured").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.fields.length()").isEqualTo(13);
    }

    @Test
    void savesSecretsEncryptedAndMasksThem() throws Exception {
        var r = send("PUT", BASE, all());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.bedrockConfigured").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.deepInfraConfigured").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.fields[?(@.key=='ai.deepinfra.api_key')].last4").isEqualTo(List.of("0000"));
        assertThat(r).bodyJson().extractingPath("$.fields[?(@.key=='ai.queue.max_wait_ms')].value").isEqualTo(List.of("20000"));
        String body = r.getResponse().getContentAsString();
        assertThat(body).doesNotContain(AiTestSettings.AWS_SECRET).doesNotContain(AiTestSettings.DEEPINFRA_KEY);
        assertThat(jdbc.queryForObject("SELECT value_plain FROM platform_setting WHERE key = 'ai.deepinfra.api_key'", String.class)).isNull();
        assertThat(send("PUT", BASE, "{\"bedrockRegion\":\"US East\"}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"queueMaxWaitMs\":\"100\"}")).hasStatus(422);
        // secreto en blanco conserva; no secreto en blanco borra
        assertThat(send("PUT", BASE, "{\"deepInfraApiKey\":\"\",\"bedrockRegion\":\"\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.bedrockConfigured").isEqualTo(false);
        assertThat(get()).bodyJson().extractingPath("$.deepInfraConfigured").isEqualTo(true);
    }

    @Test
    void testsProposedCredentialsWithoutSaving() throws Exception {
        var ok = send("POST", BASE + "/test/DEEPINFRA", "{\"deepInfraApiKey\":\"%s\",\"deepInfraBaseUrl\":\"%s\"}"
                .formatted(AiTestSettings.DEEPINFRA_KEY, FakeDeepInfra.get().baseUrl()));
        assertThat(ok).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(ok).bodyJson().extractingPath("$.message").asString().contains("modelo");
        assertThat(get()).bodyJson().extractingPath("$.deepInfraConfigured").isEqualTo(false);
        var bad = send("POST", BASE + "/test/DEEPINFRA", "{\"deepInfraApiKey\":\"wrong-key-00000000000\",\"deepInfraBaseUrl\":\"%s\"}".formatted(FakeDeepInfra.get().baseUrl()));
        assertThat(bad).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(bad).bodyJson().extractingPath("$.message").asString().contains("401");
        var none = send("POST", BASE + "/test/BEDROCK", "{}");
        assertThat(none).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(none).bodyJson().extractingPath("$.step").isEqualTo("config");
        var br = send("POST", BASE + "/test/BEDROCK", "{\"bedrockRegion\":\"us-east-1\",\"bedrockAccessKey\":\"%s\",\"bedrockSecretKey\":\"%s\"}"
                .formatted(AiTestSettings.AWS_ACCESS, AiTestSettings.AWS_SECRET));
        assertThat(br).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM platform_audit WHERE action = 'ai.test'", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForList("SELECT detail FROM platform_audit WHERE action = 'ai.test'", String.class)).noneMatch(d -> d.contains(AiTestSettings.AWS_SECRET));
    }

    @Test
    void doesNotSendStoredKeyToAnotherUrl() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        FakeDeepInfra.get().reset();
        var r = send("POST", BASE + "/test/DEEPINFRA", "{\"deepInfraBaseUrl\":\"https://attacker.example\"}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.step").isEqualTo("config");
        assertThat(FakeDeepInfra.get().requests()).isEmpty();
        // la misma URL guardada (con barra final) sí usa la clave vigente
        assertThat(send("POST", BASE + "/test/DEEPINFRA", "{\"deepInfraBaseUrl\":\"%s/\"}".formatted(FakeDeepInfra.get().baseUrl())))
                .hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        // otra URL con clave propuesta sondea normalmente
        FakeDeepInfra.get().reset();
        var both = send("POST", BASE + "/test/DEEPINFRA", "{\"deepInfraApiKey\":\"%s\",\"deepInfraBaseUrl\":\"%s/v1\"}"
                .formatted(AiTestSettings.DEEPINFRA_KEY, FakeDeepInfra.get().baseUrl()));
        assertThat(both).hasStatusOk().bodyJson().extractingPath("$.step").isNotEqualTo("config");
        assertThat(FakeDeepInfra.get().requests()).isNotEmpty();
    }

    @Test
    void savingAnotherUrlRequiresTheKeyToo() throws Exception {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        String stored = jdbc.queryForObject("SELECT value_plain FROM platform_setting WHERE key = 'ai.deepinfra.base_url'", String.class);
        jdbc.update("DELETE FROM platform_audit WHERE action = 'ai.settings.update'");

        var r = send("PUT", BASE, "{\"deepInfraBaseUrl\":\"https://attacker.example\",\"queueMaxWaitMs\":\"25000\"}");
        assertThat(r).hasStatus(422);
        assertThat(r).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(jdbc.queryForObject("SELECT value_plain FROM platform_setting WHERE key = 'ai.deepinfra.base_url'", String.class)).isEqualTo(stored);
        assertThat(jdbc.queryForObject("SELECT value_plain FROM platform_setting WHERE key = 'ai.queue.max_wait_ms'", String.class))
                .as("nada se guarda").isEqualTo("20000");

        // la misma URL (con barra final) sin clave sigue permitida y no deja auditoría de host
        assertThat(send("PUT", BASE, "{\"deepInfraBaseUrl\":\"%s/\"}".formatted(FakeDeepInfra.get().baseUrl()))).hasStatusOk();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM platform_audit WHERE action = 'ai.settings.update'", Integer.class)).isZero();

        // URL + clave: se guarda y la auditoría registra el host destino, nunca la clave
        var both = send("PUT", BASE, "{\"deepInfraApiKey\":\"%s\",\"deepInfraBaseUrl\":\"https://other.example/v1/openai\"}"
                .formatted(AiTestSettings.DEEPINFRA_KEY));
        assertThat(both).hasStatusOk();
        List<String> details = jdbc.queryForList("SELECT detail FROM platform_audit WHERE action = 'ai.settings.update'", String.class);
        assertThat(details).anyMatch(d -> d.contains("host=other.example"));
        assertThat(details).noneMatch(d -> d.contains(AiTestSettings.DEEPINFRA_KEY));
    }

    @Test
    void auditRecordsTargetHostWithoutKeyMaterial() {
        send("POST", BASE + "/test/DEEPINFRA", "{\"deepInfraApiKey\":\"%s\",\"deepInfraBaseUrl\":\"%s\"}"
                .formatted(AiTestSettings.DEEPINFRA_KEY, FakeDeepInfra.get().baseUrl()));
        send("POST", BASE + "/test/BEDROCK", "{\"bedrockRegion\":\"us-east-1\",\"bedrockAccessKey\":\"%s\",\"bedrockSecretKey\":\"%s\"}"
                .formatted(AiTestSettings.AWS_ACCESS, AiTestSettings.AWS_SECRET));
        List<String> details = jdbc.queryForList("SELECT detail FROM platform_audit WHERE action = 'ai.test'", String.class);
        assertThat(details).anyMatch(d -> d.contains("provider=DEEPINFRA") && d.contains("host=127.0.0.1"));
        assertThat(details).anyMatch(d -> d.contains("provider=BEDROCK") && d.contains("region=us-east-1"));
        assertThat(details).noneMatch(d -> d.contains(AiTestSettings.DEEPINFRA_KEY) || d.contains(AiTestSettings.AWS_SECRET) || d.contains(AiTestSettings.AWS_ACCESS));
    }

    @Test
    void getReportsAnthropicConfigured() throws Exception {
        assertThat(get()).bodyJson().extractingPath("$.anthropicConfigured").isEqualTo(false);
        assertThat(send("PUT", BASE, "{\"anthropicApiKey\":\"%s\"}".formatted(AiTestSettings.ANTHROPIC_KEY))).hasStatusOk()
                .bodyJson().extractingPath("$.anthropicConfigured").isEqualTo(true);
        assertThat(get()).bodyJson().extractingPath("$.anthropicConfigured").isEqualTo(true);
        assertThat(get().getResponse().getContentAsString()).doesNotContain(AiTestSettings.ANTHROPIC_KEY);
    }

    @Test
    void updateAnthropicBaseUrlWithoutKeyIsRejected() throws Exception {
        assertThat(send("PUT", BASE, "{\"anthropicApiKey\":\"%s\"}".formatted(AiTestSettings.ANTHROPIC_KEY))).hasStatusOk();
        var r = send("PUT", BASE, "{\"anthropicBaseUrl\":\"https://attacker.example\",\"queueMaxWaitMs\":\"25000\"}");
        assertThat(r).hasStatus(422);
        assertThat(r).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(jdbc.queryForList("SELECT value_plain FROM platform_setting WHERE key = 'ai.anthropic.base_url'", String.class)).isEmpty();
        var t = send("POST", BASE + "/test/ANTHROPIC", "{\"anthropicBaseUrl\":\"https://attacker.example\"}");
        assertThat(t).hasStatusOk().bodyJson().extractingPath("$.step").isEqualTo("config");
    }

    @Test
    void updateAnthropicBaseUrlWithKeyIsAudited() {
        jdbc.update("DELETE FROM platform_audit WHERE action = 'ai.settings.update'");
        assertThat(send("PUT", BASE, "{\"anthropicApiKey\":\"%s\",\"anthropicBaseUrl\":\"https://other.example\"}"
                .formatted(AiTestSettings.ANTHROPIC_KEY))).hasStatusOk();
        List<String> details = jdbc.queryForList("SELECT detail FROM platform_audit WHERE action = 'ai.settings.update'", String.class);
        assertThat(details).anyMatch(d -> d.contains("host=other.example"));
        assertThat(details).noneMatch(d -> d.contains(AiTestSettings.ANTHROPIC_KEY));
    }

    @Test
    void testAnthropicListsModels() {
        var ok = send("POST", BASE + "/test/ANTHROPIC", "{\"anthropicApiKey\":\"%s\",\"anthropicBaseUrl\":\"%s\"}"
                .formatted(AiTestSettings.ANTHROPIC_KEY, FakeAnthropic.get().baseUrl()));
        assertThat(ok).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(get()).bodyJson().extractingPath("$.anthropicConfigured").isEqualTo(false);
        var bad = send("POST", BASE + "/test/ANTHROPIC", "{\"anthropicApiKey\":\"sk-ant-wrong-0000000000\",\"anthropicBaseUrl\":\"%s\"}"
                .formatted(FakeAnthropic.get().baseUrl()));
        assertThat(bad).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(bad).bodyJson().extractingPath("$.message").isEqualTo("Anthropic rechazó las credenciales (HTTP 401)");
    }

    @Test
    void probeNeverThrowsOnUnexpectedFailures() {
        AiConfig bad = new AiConfig("us-east-1", AiTestSettings.AWS_ACCESS, AiTestSettings.AWS_SECRET, null, null, null, null, null, null, null, null, java.time.Duration.ofSeconds(-1), null);
        var r = probe.test(AiProvider.BEDROCK, bad);
        assertThat(r.ok()).isFalse();
        assertThat(r.step()).isEqualTo("list-models");
        assertThat(r.message()).startsWith("Fallo inesperado: ");
        assertThat(r.message()).doesNotContain(AiTestSettings.AWS_SECRET).doesNotContain(AiTestSettings.AWS_ACCESS);
    }
}
