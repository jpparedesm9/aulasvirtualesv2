package cloud.aulasvirtuales.lms.ai.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.ai.internal.capacity.AiCapacity;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog;
import cloud.aulasvirtuales.lms.ai.internal.resilience.AiCircuitBreaker;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.AiTestSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeAnthropic;
import cloud.aulasvirtuales.lms.support.FakeDeepInfra;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformAiModelsControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/ai/models";
    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired AiCatalog catalog;
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean AiCapacity capacity;
    @MockitoSpyBean AiCircuitBreaker breaker;

    String root;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        FakeDeepInfra.get().reset();
        FakeAnthropic.get().reset();
        jdbc.update("DELETE FROM platform_audit WHERE action LIKE 'ai.model.%'");
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(), "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
        AiTestSettings.configure(settings, rootId);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM ai_assignment_model");
        jdbc.update("UPDATE ai_assignment SET primary_model_id = NULL");
        jdbc.update("DELETE FROM ai_model WHERE model_id LIKE 'test/%'");
        catalog.invalidate();
        AiTestSettings.clear(settings, rootId);
    }

    MvcTestResult send(String method, String uri, String json) {
        var req = switch (method) { case "PUT" -> mvc.put().uri(uri); case "DELETE" -> mvc.delete().uri(uri); case "POST" -> mvc.post().uri(uri); default -> mvc.get().uri(uri); };
        var b = req.header("Host", HOST).header("Authorization", "Bearer " + root);
        return json == null ? b.exchange() : b.contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    String model(String id, String kind, boolean active) {
        return """
                {"provider":"DEEPINFRA","kind":"%s","modelId":"%s","label":"Test","priceIn":0.1,"priceOut":0.2,"maxConcurrency":3,
                 "supportsJson":true,"dimensions":null,"extraParams":{"reasoning_effort":"low"},"active":%s,"sortOrder":1,"notes":"n"}"""
                .formatted(kind, id, active);
    }

    @Test
    void listsSeedAndCreatesUpdatesDeletes() throws Exception {
        assertThat(send("GET", BASE, null)).hasStatusOk().bodyJson().extractingPath("$.length()").asNumber().satisfies(n -> assertThat(n.intValue()).isGreaterThanOrEqualTo(8));
        var created = send("POST", BASE, model("test/x", "CHAT", true));
        assertThat(created).hasStatus(201);
        String id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
        assertThat(created).bodyJson().extractingPath("$.extraParams.reasoning_effort").isEqualTo("low");
        assertThat(created).bodyJson().extractingPath("$.assigned").isEqualTo(false);
        assertThat(send("POST", BASE, model("test/x", "CHAT", true))).hasStatus(409);
        assertThat(send("PUT", BASE + "/" + id, model("test/x", "CHAT", false))).hasStatusOk().bodyJson().extractingPath("$.active").isEqualTo(false);
        assertThat(send("POST", BASE, "{\"provider\":\"DEEPINFRA\",\"kind\":\"CHAT\",\"modelId\":\"\",\"label\":\"x\",\"maxConcurrency\":1,\"sortOrder\":1}")).hasStatus(422);
        assertThat(send("DELETE", BASE + "/" + id, null)).hasStatus(204);
        assertThat(send("DELETE", BASE + "/" + id, null)).hasStatus(404);
        assertThat(jdbc.queryForList("SELECT action FROM platform_audit WHERE action LIKE 'ai.model.%' ORDER BY at", String.class))
                .containsSubsequence("ai.model.create", "ai.model.update", "ai.model.delete");
    }

    @Test
    void assignedModelCannotBeDeletedOrDeactivated() throws Exception {
        String id = JsonPath.read(send("POST", BASE, model("test/a", "CHAT", true)).getResponse().getContentAsString(), "$.id");
        catalog.assign(AiSlot.STUDENT, UUID.fromString(id), List.of(), 0.3, null);
        assertThat(send("DELETE", BASE + "/" + id, null)).hasStatus(409);
        assertThat(send("PUT", BASE + "/" + id, model("test/a", "CHAT", false))).hasStatus(409);
        assertThat(send("PUT", BASE + "/" + id, model("test/a", "CHAT", true))).hasStatusOk().bodyJson().extractingPath("$.assigned").isEqualTo(true);
    }

    @Test
    void deleteModelInChainReturns409() throws Exception {
        String p = JsonPath.read(send("POST", BASE, model("test/cp", "CHAT", true)).getResponse().getContentAsString(), "$.id");
        String f = JsonPath.read(send("POST", BASE, model("test/cf", "CHAT", true)).getResponse().getContentAsString(), "$.id");
        catalog.assign(AiSlot.STUDENT, UUID.fromString(p), List.of(UUID.fromString(f)), 0.3, null);
        var del = send("DELETE", BASE + "/" + f, null);
        assertThat(del).hasStatus(409);
        assertThat(del).bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
        assertThat(send("PUT", BASE + "/" + f, model("test/cf", "CHAT", false))).hasStatus(409);
        assertThat(send("GET", BASE, null)).bodyJson().extractingPath("$[?(@.id=='" + f + "')].assigned").isEqualTo(List.of(true));
        catalog.assign(AiSlot.STUDENT, UUID.fromString(p), List.of(), 0.3, null);
        assertThat(send("DELETE", BASE + "/" + f, null)).hasStatus(204);
    }

    @Test
    void probeCallsProviderMinimallyAndStoresResult() throws Exception {
        String id = JsonPath.read(send("POST", BASE, model("test/p", "CHAT", false)).getResponse().getContentAsString(), "$.id");
        FakeDeepInfra.get().respondWith("{\"ok\":true}");
        var r = send("POST", BASE + "/" + id + "/test", null);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.jsonHonored").isEqualTo(true);
        assertThat(FakeDeepInfra.get().requests().get(0).body().path("max_tokens").asInt()).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT last_test_ok FROM ai_model WHERE id = ?::uuid", Boolean.class, id)).isTrue();
        assertThat(jdbc.queryForObject("SELECT active FROM ai_model WHERE id = ?::uuid", Boolean.class, id)).isFalse();
        FakeDeepInfra.get().failAllWith(404);
        var bad = send("POST", BASE + "/" + id + "/test", null);
        assertThat(bad).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(bad).bodyJson().extractingPath("$.message").asString().contains("404");
        assertThat(jdbc.queryForObject("SELECT last_test_ok FROM ai_model WHERE id = ?::uuid", Boolean.class, id)).isFalse();
        String emb = JsonPath.read(send("POST", BASE, model("test/e", "EMBEDDING", false)).getResponse().getContentAsString(), "$.id");
        FakeDeepInfra.get().reset();
        assertThat(send("POST", BASE + "/" + emb + "/test", null)).hasStatusOk().bodyJson().extractingPath("$.message").asString().contains("8 dimensiones");
    }

    @Test
    void createAnthropicEmbeddingIsRejected() throws Exception {
        String body = model("test/ae", "EMBEDDING", false).replace("DEEPINFRA", "ANTHROPIC");
        var r = send("POST", BASE, body);
        assertThat(r).hasStatus(422);
        assertThat(r).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_model WHERE model_id = 'test/ae'", Integer.class)).isZero();
    }

    @Test
    void testClaudeModelRunsOneChatCall() throws Exception {
        settings.update(rootId, java.util.Map.of(
                cloud.aulasvirtuales.lms.settings.SettingKeys.AI_ANTHROPIC_API_KEY, AiTestSettings.ANTHROPIC_KEY,
                cloud.aulasvirtuales.lms.settings.SettingKeys.AI_ANTHROPIC_BASE_URL, FakeAnthropic.get().baseUrl()));
        String id = JsonPath.read(send("POST", BASE, model("test/claude", "CHAT", false).replace("DEEPINFRA", "ANTHROPIC").replace("\"supportsJson\":true", "\"supportsJson\":false"))
                .getResponse().getContentAsString(), "$.id");
        var r = send("POST", BASE + "/" + id + "/test", null);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.promptTokens").asNumber().satisfies(n -> assertThat(n.intValue()).isGreaterThan(0));
        assertThat(r).bodyJson().extractingPath("$.completionTokens").asNumber().satisfies(n -> assertThat(n.intValue()).isGreaterThan(0));
        assertThat(FakeAnthropic.get().requests()).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT last_test_ok FROM ai_model WHERE id = ?::uuid", Boolean.class, id)).isTrue();
    }

    @Test
    void probeWithoutCredentialsFailsSoftly() throws Exception {
        AiTestSettings.clear(settings, rootId);
        String id = JsonPath.read(send("POST", BASE, model("test/q", "CHAT", false)).getResponse().getContentAsString(), "$.id");
        assertThat(send("POST", BASE + "/" + id + "/test", null)).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
    }

    @Test
    void editingConcurrencyOrKeyResetsCapacityAndBreakerButOtherEditsDoNot() throws Exception {
        String id = JsonPath.read(send("POST", BASE, model("test/r", "CHAT", true)).getResponse().getContentAsString(), "$.id");
        send("PUT", BASE + "/" + id, model("test/r", "CHAT", true).replace("\"label\":\"Test\"", "\"label\":\"Otro\""));
        verify(capacity, never()).reset("DEEPINFRA:test/r");
        send("PUT", BASE + "/" + id, model("test/r", "CHAT", true).replace("\"maxConcurrency\":3", "\"maxConcurrency\":5"));
        verify(capacity).reset("DEEPINFRA:test/r");
        verify(breaker).reset("DEEPINFRA:test/r");
        send("PUT", BASE + "/" + id, model("test/r2", "CHAT", true).replace("\"maxConcurrency\":3", "\"maxConcurrency\":5"));
        verify(capacity, org.mockito.Mockito.times(2)).reset("DEEPINFRA:test/r");
        verify(breaker, org.mockito.Mockito.times(2)).reset("DEEPINFRA:test/r");
    }

    @Test
    void rejectsNegativePricesOutOfRangeSortOrderAndTooManyExtraParams() throws Exception {
        assertThat(send("POST", BASE, model("test/n", "CHAT", true).replace("\"priceIn\":0.1", "\"priceIn\":-1"))).hasStatus(422);
        assertThat(send("POST", BASE, model("test/n", "CHAT", true).replace("\"sortOrder\":1", "\"sortOrder\":-1"))).hasStatus(422);
        assertThat(send("POST", BASE, model("test/n", "CHAT", true).replace("\"sortOrder\":1", "\"sortOrder\":100001"))).hasStatus(422);
        var many = new StringBuilder("{");
        for (int i = 0; i < 21; i++) many.append(i == 0 ? "" : ",").append("\"p").append(i).append("\":1");
        many.append("}");
        assertThat(send("POST", BASE, model("test/n", "CHAT", true).replace("{\"reasoning_effort\":\"low\"}", many))).hasStatus(422);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_model WHERE model_id = 'test/n'", Integer.class)).isZero();
    }

    @Test
    void assignedChatModelCannotChangeKindButMayChangeModelId() throws Exception {
        String id = JsonPath.read(send("POST", BASE, model("test/k", "CHAT", true)).getResponse().getContentAsString(), "$.id");
        catalog.assign(AiSlot.STUDENT, UUID.fromString(id), List.of(), 0.3, null);
        assertThat(send("PUT", BASE + "/" + id, model("test/k", "EMBEDDING", true))).hasStatus(409);
        assertThat(send("PUT", BASE + "/" + id, model("test/k2", "CHAT", true))).hasStatusOk().bodyJson().extractingPath("$.modelId").isEqualTo("test/k2");
        assertThat(jdbc.queryForObject("SELECT kind FROM ai_model WHERE id = ?::uuid", String.class, id)).isEqualTo("CHAT");
    }

    @Test
    void assignedEmbeddingModelKeepsProviderModelIdAndDimensions() throws Exception {
        String base = model("test/emb", "EMBEDDING", true).replace("\"dimensions\":null", "\"dimensions\":64");
        String id = JsonPath.read(send("POST", BASE, base).getResponse().getContentAsString(), "$.id");
        catalog.assign(AiSlot.EMBEDDING, UUID.fromString(id), null, 0.0, null);
        assertThat(send("PUT", BASE + "/" + id, base.replace("test/emb", "test/emb2"))).hasStatus(409);
        assertThat(send("PUT", BASE + "/" + id, base.replace("DEEPINFRA", "BEDROCK"))).hasStatus(409);
        assertThat(send("PUT", BASE + "/" + id, base.replace("\"dimensions\":64", "\"dimensions\":128"))).hasStatus(409);
        assertThat(send("PUT", BASE + "/" + id, base.replace("\"dimensions\":64", "\"dimensions\":null"))).hasStatus(409);
        assertThat(send("PUT", BASE + "/" + id, base.replace("\"label\":\"Test\"", "\"label\":\"Otro\"").replace("\"notes\":\"n\"", "\"notes\":\"m\"")
                .replace("\"priceIn\":0.1", "\"priceIn\":0.5")))
                .hasStatusOk().bodyJson().extractingPath("$.label").isEqualTo("Otro");
        assertThat(jdbc.queryForObject("SELECT model_id || ':' || dimensions FROM ai_model WHERE id = ?::uuid", String.class, id)).isEqualTo("test/emb:64");
    }
}
