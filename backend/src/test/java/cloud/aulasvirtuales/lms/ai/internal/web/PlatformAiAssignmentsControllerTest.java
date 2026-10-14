package cloud.aulasvirtuales.lms.ai.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog.ModelInput;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.resilience.AiCircuitBreaker;
import cloud.aulasvirtuales.lms.ai.internal.usage.AiCallRecord;
import cloud.aulasvirtuales.lms.ai.internal.usage.AiCallRecorder;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.AiTestSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.util.Map;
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

class PlatformAiAssignmentsControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/ai";
    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired AiCatalog catalog;
    @Autowired AiCallRecorder recorder;
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;
    @Autowired AiCircuitBreaker breaker;

    String root;
    UUID rootId;
    UUID chat;
    UUID chat2;
    UUID emb;

    @BeforeEach
    void setUp() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(), "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
        recorder.flush();
        jdbc.update("DELETE FROM ai_call");
        jdbc.update("DELETE FROM platform_audit WHERE action = 'ai.assignment.update'");
        chat = catalog.create(model(AiModelSpec.Kind.CHAT, "test/c1"));
        chat2 = catalog.create(model(AiModelSpec.Kind.CHAT, "test/c2"));
        emb = catalog.create(model(AiModelSpec.Kind.EMBEDDING, "test/e1"));
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM ai_assignment_model");
        jdbc.update("UPDATE ai_assignment SET primary_model_id = NULL, temperature = 0.30, max_tokens = NULL");
        jdbc.update("DELETE FROM ai_model WHERE model_id LIKE 'test/%'");
        catalog.invalidate();
        AiTestSettings.clear(settings, rootId);
    }

    static ModelInput model(AiModelSpec.Kind kind, String id) {
        return new ModelInput(AiProvider.DEEPINFRA, kind, id, id, new BigDecimal("1"), new BigDecimal("1"), null, 5, true,
                kind == AiModelSpec.Kind.EMBEDDING ? 1024 : null, Map.of(), true, 1, null);
    }

    MvcTestResult get(String uri) { return mvc.get().uri(uri).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult put(String uri, String json) {
        return mvc.put().uri(uri).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void listsThreeSlotsAndAssignsWithValidation() {
        var r = get(BASE + "/assignments");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$[*].slot").isEqualTo(java.util.List.of("TEACHER", "STUDENT", "EMBEDDING"));
        assertThat(r).bodyJson().extractingPath("$[0].ready").isEqualTo(false);

        assertThat(put(BASE + "/assignments/STUDENT", "{\"primaryModelId\":\"%s\",\"fallbackModelIds\":[\"%s\"],\"temperature\":0.2,\"maxTokens\":512}".formatted(chat, chat2)))
                .hasStatusOk().bodyJson().extractingPath("$.fallbacks[0].modelId").isEqualTo("test/c2");
        assertThat(put(BASE + "/assignments/STUDENT", "{\"primaryModelId\":\"%s\",\"fallbackModelIds\":[\"%s\"],\"temperature\":0.2}".formatted(chat, chat))).hasStatus(422);
        assertThat(put(BASE + "/assignments/STUDENT", "{\"primaryModelId\":\"%s\",\"temperature\":0.2}".formatted(emb))).hasStatus(422);
        assertThat(put(BASE + "/assignments/EMBEDDING", "{\"primaryModelId\":\"%s\",\"temperature\":0}".formatted(chat))).hasStatus(422);
        // Embeddings no admite respaldo: 422 y sin fila de auditoría
        assertThat(put(BASE + "/assignments/EMBEDDING", "{\"primaryModelId\":\"%s\",\"fallbackModelIds\":[\"%s\"],\"temperature\":0}".formatted(emb, chat2))).hasStatus(422);
        assertThat(put(BASE + "/assignments/EMBEDDING", "{\"primaryModelId\":\"%s\",\"temperature\":0}".formatted(emb))).hasStatusOk().bodyJson().extractingPath("$.fallbacks").isEqualTo(java.util.List.of());
        assertThat(get(BASE + "/assignments")).bodyJson().extractingPath("$[2].fallbacks").isEqualTo(java.util.List.of());
        assertThat(put(BASE + "/assignments/TEACHER", "{\"primaryModelId\":null,\"temperature\":0.5}")).hasStatusOk().bodyJson().extractingPath("$.primary").isEqualTo(null);

        // ready exige credenciales del proveedor
        assertThat(get(BASE + "/assignments")).bodyJson().extractingPath("$[1].ready").isEqualTo(false);
        AiTestSettings.configure(settings, rootId);
        assertThat(get(BASE + "/assignments")).bodyJson().extractingPath("$[1].ready").isEqualTo(true);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM platform_audit WHERE action = 'ai.assignment.update'", Integer.class)).isEqualTo(3);   // solo los PUT que pasaron
    }

    @Test
    void usageAggregatesAndShowsInFlight() {
        recorder.record(new AiCallRecord(UUID.randomUUID(), AiSlot.STUDENT, AiProvider.DEEPINFRA, "test/c1", false, false, 10, 5, 0, 100, 10,
                AiCallRecord.Outcome.OK, new BigDecimal("0.000010")));
        recorder.record(new AiCallRecord(UUID.randomUUID(), AiSlot.STUDENT, AiProvider.DEEPINFRA, "test/c1", true, false, 10, 5, 0, 200, 0,
                AiCallRecord.Outcome.OK, new BigDecimal("0.000010")));
        recorder.flush();
        jdbc.update("INSERT INTO ai_lease (id, model_key, expires_at) VALUES (?, 'DEEPINFRA:test/c1', now() + interval '1 minute')", UUID.randomUUID());
        var r = get(BASE + "/usage?days=7");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.days").isEqualTo(7);
        assertThat(r).bodyJson().extractingPath("$.models[0].calls").isEqualTo(2);
        assertThat(r).bodyJson().extractingPath("$.models[0].spilloverCalls").isEqualTo(1);
        assertThat(r).bodyJson().extractingPath("$.topTenants.length()").isEqualTo(2);
        assertThat(r).bodyJson().extractingPath("$.inFlight['DEEPINFRA:test/c1']").isEqualTo(1);
        assertThat(get(BASE + "/usage?days=9999")).hasStatusOk().bodyJson().extractingPath("$.days").isEqualTo(365);
        jdbc.update("DELETE FROM ai_lease WHERE model_key = 'DEEPINFRA:test/c1'");
    }

    @Test
    void usage_reportsSpilloverAndCircuitState() throws Exception {
        recorder.record(new AiCallRecord(UUID.randomUUID(), AiSlot.STUDENT, AiProvider.DEEPINFRA, "test/c1", false, false, 10, 5, 0, 100, 0,
                AiCallRecord.Outcome.OK, new BigDecimal("0.000010")));
        recorder.record(new AiCallRecord(UUID.randomUUID(), AiSlot.STUDENT, AiProvider.DEEPINFRA, "test/c2", true, false, 10, 5, 0, 100, 0,
                AiCallRecord.Outcome.OK, new BigDecimal("0.000010")));
        recorder.flush();
        breaker.reset("DEEPINFRA:test/c1");
        breaker.reset("DEEPINFRA:test/c2");
        for (int i = 0; i < 5; i++) breaker.record("DEEPINFRA:test/c1", false);
        try {
            var r = get(BASE + "/usage?days=7");
            assertThat(r).hasStatusOk();
            String body = r.getResponse().getContentAsString();
            assertThat(JsonPath.<java.util.List<Integer>>read(body, "$.models[?(@.modelId=='test/c2')].spilloverCalls")).containsExactly(1);
            assertThat(JsonPath.<java.util.List<Boolean>>read(body, "$.models[?(@.modelId=='test/c2')].circuitOpen")).containsExactly(false);
            assertThat(JsonPath.<java.util.List<Integer>>read(body, "$.models[?(@.modelId=='test/c1')].spilloverCalls")).containsExactly(0);
            assertThat(JsonPath.<java.util.List<Boolean>>read(body, "$.models[?(@.modelId=='test/c1')].circuitOpen")).containsExactly(true);
        } finally {
            breaker.reset("DEEPINFRA:test/c1");
        }
    }
}
