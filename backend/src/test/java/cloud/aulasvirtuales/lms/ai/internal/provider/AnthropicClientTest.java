package cloud.aulasvirtuales.lms.ai.internal.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.ChatMessage;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.support.AiTestSettings;
import cloud.aulasvirtuales.lms.support.FakeAnthropic;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AnthropicClientTest {

    final FakeAnthropic fake = FakeAnthropic.get();
    final AnthropicClient client = new AnthropicClient(JsonMapper.builder().build());

    AiConfig cfg(Duration timeout) {
        return new AiConfig(null, null, null, null, null, AiTestSettings.ANTHROPIC_KEY, fake.baseUrl(), Duration.ofSeconds(1), Duration.ZERO,
                Duration.ZERO, Duration.ZERO, timeout, Duration.ZERO);
    }

    static AiModelSpec model(Map<String, Object> extra) {
        return new AiModelSpec(UUID.randomUUID(), AiProvider.ANTHROPIC, AiModelSpec.Kind.CHAT, "claude-test", "claude-test", null, null, null, 10, false, 8, extra, true, 1, null, null, null, null);
    }

    ProviderChat chat(List<ChatMessage> msgs, ChatParams p) { return client.chat(cfg(Duration.ofSeconds(2)), model(Map.of()), msgs, p); }

    JsonNode lastBody() { return fake.requests().get(fake.requests().size() - 1).body(); }

    @BeforeEach
    void reset() { fake.reset(); }

    @Test
    void chat_sendsHeadersAndBody() {
        client.chat(cfg(Duration.ofSeconds(2)), model(Map.of("top_p", 0.9)), List.of(ChatMessage.stableSystem("sys"), ChatMessage.user("hola")), new ChatParams(null, 0.2, false));
        var req = fake.requests().get(0);
        assertThat(req.method()).isEqualTo("POST");
        assertThat(req.path()).isEqualTo("/v1/messages");
        assertThat(req.apiKey()).isEqualTo(AiTestSettings.ANTHROPIC_KEY);
        assertThat(req.version()).isEqualTo("2023-06-01");
        assertThat(req.contentType()).isEqualTo("application/json");
        assertThat(req.body().path("model").asString()).isEqualTo("claude-test");
        assertThat(req.body().path("max_tokens").asInt()).isEqualTo(4096);
        assertThat(req.body().has("temperature")).isFalse();
        assertThat(req.body().path("top_p").asDouble()).isEqualTo(0.9);
        assertThat(req.body().path("system").asString()).isEqualTo("sys");
        assertThat(req.body().path("messages").size()).isEqualTo(1);
        assertThat(req.body().path("messages").get(0).path("role").asString()).isEqualTo("user");
        assertThat(req.body().path("messages").get(0).path("content").asString()).isEqualTo("hola");
    }

    @Test
    void chat_neverSendsTemperatureByDefault() {
        chat(List.of(ChatMessage.user("u")), new ChatParams(2000, 0.7, false));
        assertThat(lastBody().has("temperature")).isFalse();
    }

    @Test
    void chat_extraParamsTemperatureIsPassedThrough() {
        client.chat(cfg(Duration.ofSeconds(2)), model(Map.of("temperature", 1.0)), List.of(ChatMessage.user("u")), new ChatParams(2000, 0.7, false));
        assertThat(lastBody().path("temperature").asDouble()).isEqualTo(1.0);
    }

    @Test
    void chat_maxTokensHasAFloorOf1024() {
        chat(List.of(ChatMessage.user("u")), new ChatParams(8, 0.0, false));
        assertThat(lastBody().path("max_tokens").asInt()).isEqualTo(1024);
        chat(List.of(ChatMessage.user("u")), new ChatParams(5000, 0.0, false));
        assertThat(lastBody().path("max_tokens").asInt()).isEqualTo(5000);
    }

    @Test
    void chat_extraParamsCannotOverrideMaxTokensOrModel() {
        client.chat(cfg(Duration.ofSeconds(2)), model(Map.of("max_tokens", 1, "model", "evil")), List.of(ChatMessage.user("u")), new ChatParams(8, 0.0, false));
        assertThat(lastBody().path("max_tokens").asInt()).isEqualTo(1024);
        assertThat(lastBody().path("model").asString()).isEqualTo("claude-test");
    }

    @Test
    void chat_streamFromExtraParamsIsDropped() {
        client.chat(cfg(Duration.ofSeconds(2)), model(Map.of("stream", true)), List.of(ChatMessage.user("u")), new ChatParams(2000, 0.0, false));
        assertThat(lastBody().has("stream")).isFalse();
    }

    @Test
    void chat_explicitMaxTokensAndExtraParamsCannotOverrideFixedFields() {
        client.chat(cfg(Duration.ofSeconds(2)), model(Map.of("model", "evil", "max_tokens", 1, "system", "evil", "messages", List.of())),
                List.of(ChatMessage.system("s"), ChatMessage.user("u")), new ChatParams(2048, 0.0, false));
        JsonNode b = lastBody();
        assertThat(b.path("model").asString()).isEqualTo("claude-test");
        assertThat(b.path("max_tokens").asInt()).isEqualTo(2048);
        assertThat(b.path("system").asString()).isEqualTo("s");
        assertThat(b.path("messages").size()).isEqualTo(1);
    }

    @Test
    void chat_extractsSystemAndMergesRoles() {
        chat(List.of(ChatMessage.system("A"), ChatMessage.user("x"), ChatMessage.user("y"), ChatMessage.assistant("z")), new ChatParams(8, 0.0, false));
        JsonNode b = lastBody();
        assertThat(b.path("system").asString()).isEqualTo("A");
        assertThat(b.path("messages").size()).isEqualTo(2);
        assertThat(b.path("messages").get(0).path("role").asString()).isEqualTo("user");
        assertThat(b.path("messages").get(0).path("content").asString()).isEqualTo("x\n\ny");
        assertThat(b.path("messages").get(1).path("role").asString()).isEqualTo("assistant");
        assertThat(b.path("messages").get(1).path("content").asString()).isEqualTo("z");

        chat(List.of(ChatMessage.assistant("hola"), ChatMessage.user("q")), new ChatParams(8, 0.0, false));
        b = lastBody();
        assertThat(b.has("system")).isFalse();
        assertThat(b.path("messages").size()).isEqualTo(3);
        assertThat(b.path("messages").get(0).path("role").asString()).isEqualTo("user");
        assertThat(b.path("messages").get(0).path("content").asString()).isEqualTo("(continúa la conversación)");
        assertThat(b.path("messages").get(1).path("role").asString()).isEqualTo("assistant");

        chat(List.of(ChatMessage.system("A"), ChatMessage.system("B"), ChatMessage.user("q")), new ChatParams(8, 0.0, false));
        assertThat(lastBody().path("system").asString()).isEqualTo("A\n\nB");
    }

    @Test
    void chat_jsonMode_appendsInstructionToSystem() {
        chat(List.of(ChatMessage.system("A"), ChatMessage.user("q")), new ChatParams(8, 0.0, true));
        assertThat(lastBody().path("system").asString()).isEqualTo("A\n\nResponde únicamente con un objeto JSON válido.");
        chat(List.of(ChatMessage.user("q")), new ChatParams(8, 0.0, true));
        assertThat(lastBody().path("system").asString()).isEqualTo("Responde únicamente con un objeto JSON válido.");
    }

    @Test
    void chat_parsesContentAndUsage() {
        fake.respondRaw("{\"content\":[{\"type\":\"text\",\"text\":\"Hola \"},{\"type\":\"tool_use\",\"id\":\"t\"},{\"type\":\"text\",\"text\":\"mundo\"}],"
                + "\"usage\":{\"input_tokens\":12,\"output_tokens\":3,\"cache_read_input_tokens\":4}}");
        ProviderChat r = chat(List.of(ChatMessage.user("q")), new ChatParams(8, 0.0, false));
        assertThat(r.content()).isEqualTo("Hola mundo");
        assertThat(r.promptTokens()).isEqualTo(12);
        assertThat(r.completionTokens()).isEqualTo(3);
        assertThat(r.cachedTokens()).isEqualTo(4);
    }

    ProviderException failure() {
        return (ProviderException) org.junit.jupiter.api.Assertions.assertThrows(ProviderException.class,
                () -> chat(List.of(ChatMessage.user("q")), new ChatParams(8, 0.0, false)));
    }

    @Test
    void chat_errors() {
        fake.failNextWith(429);
        ProviderException e = failure();
        assertThat(e.transientFailure()).isTrue();
        assertThat(e.rateLimited()).isTrue();
        fake.failNextWith(529);
        e = failure();
        assertThat(e.status()).isEqualTo(529);
        assertThat(e.transientFailure()).isTrue();
        assertThat(e.rateLimited()).isFalse();
        fake.failNextWith(500);
        assertThat(failure().transientFailure()).isTrue();
        fake.failNextWith(400);
        e = failure();
        assertThat(e.status()).isEqualTo(400);
        assertThat(e.transientFailure()).isFalse();
        assertThatThrownBy(() -> client.chat(cfg(Duration.ofSeconds(2)).withAnthropicKey("sk-ant-wrong"), model(Map.of()), List.of(ChatMessage.user("q")), new ChatParams(8, 0.0, false)))
                .isInstanceOf(ProviderException.class).satisfies(x -> {
                    assertThat(((ProviderException) x).status()).isEqualTo(401);
                    assertThat(((ProviderException) x).transientFailure()).isFalse();
                    assertThat(x.getMessage()).doesNotContain("sk-ant");
                });
    }

    @Test
    void chat_timeout() {
        fake.delayMs(1500);
        assertThatThrownBy(() -> client.chat(cfg(Duration.ofMillis(300)), model(Map.of()), List.of(ChatMessage.user("q")), new ChatParams(8, 0.0, false)))
                .isInstanceOf(ProviderException.class).satisfies(x -> {
                    assertThat(((ProviderException) x).timeout()).isTrue();
                    assertThat(((ProviderException) x).transientFailure()).isTrue();
                });
    }

    @Test
    void chat_noTextBlocks() {
        fake.respondRaw("{\"content\":[{\"type\":\"tool_use\",\"id\":\"t\"}],\"usage\":{}}");
        ProviderException e = failure();
        assertThat(e.status()).isEqualTo(200);
        assertThat(e.transientFailure()).isFalse();
    }

    @Test
    void chat_429_exposesRetryAfter() {
        fake.failNextWith(429, "7");
        assertThat(failure().retryAfterSeconds()).isEqualTo(7);
        fake.failNextWith(529, "3");
        assertThat(failure().retryAfterSeconds()).isEqualTo(3);
        fake.failNextWith(429);
        assertThat(failure().retryAfterSeconds()).isNull();
        fake.failNextWith(429, "Wed, 21 Oct 2026 07:28:00 GMT");
        assertThat(failure().retryAfterSeconds()).isNull();
    }

    @Test
    void listModels_readsData() {
        assertThat(client.listModels(cfg(Duration.ofSeconds(2)))).containsExactly("claude-sonnet-4-5", "claude-haiku-4-5");
        var req = fake.requests().get(0);
        assertThat(req.method()).isEqualTo("GET");
        assertThat(req.path()).isEqualTo("/v1/models");
        assertThat(req.apiKey()).isEqualTo(AiTestSettings.ANTHROPIC_KEY);
    }
}
