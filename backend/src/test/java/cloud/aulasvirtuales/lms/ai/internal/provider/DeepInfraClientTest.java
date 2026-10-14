package cloud.aulasvirtuales.lms.ai.internal.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.ChatMessage;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.support.AiTestSettings;
import cloud.aulasvirtuales.lms.support.FakeDeepInfra;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DeepInfraClientTest {

    final FakeDeepInfra fake = FakeDeepInfra.get();
    final DeepInfraClient client = new DeepInfraClient(JsonMapper.builder().build());

    AiConfig cfg(Duration timeout) {
        return new AiConfig(null, null, null, AiTestSettings.DEEPINFRA_KEY, fake.baseUrl(), null, null, Duration.ofSeconds(1), Duration.ZERO,
                Duration.ZERO, Duration.ZERO, timeout, Duration.ZERO);
    }

    static AiModelSpec model(String id, AiModelSpec.Kind kind, boolean json, Map<String, Object> extra) {
        return new AiModelSpec(UUID.randomUUID(), AiProvider.DEEPINFRA, kind, id, id, null, null, null, 10, json, 8, extra, true, 1, null, null, null, null);
    }

    @BeforeEach
    void reset() { fake.reset(); }

    @Test
    void sendsOpenAiCompatibleBodyAndParsesUsage() {
        ProviderChat r = client.chat(cfg(Duration.ofSeconds(2)), model("m", AiModelSpec.Kind.CHAT, true, Map.of("reasoning_effort", "low")),
                List.of(ChatMessage.stableSystem("sys"), ChatMessage.user("hola")), new ChatParams(64, 0.0, true));
        assertThat(r.content()).isEqualTo("OK");
        assertThat(r.promptTokens()).isEqualTo(12);
        assertThat(r.completionTokens()).isEqualTo(3);
        assertThat(r.cachedTokens()).isEqualTo(4);
        var req = fake.requests().get(0);
        assertThat(req.path()).isEqualTo("/chat/completions");
        assertThat(req.auth()).isEqualTo("Bearer " + AiTestSettings.DEEPINFRA_KEY);
        assertThat(req.body().path("model").asString()).isEqualTo("m");
        assertThat(req.body().path("max_tokens").asInt()).isEqualTo(64);
        assertThat(req.body().path("temperature").asDouble()).isEqualTo(0.0);
        assertThat(req.body().path("response_format").path("type").asString()).isEqualTo("json_object");
        assertThat(req.body().path("reasoning_effort").asString()).isEqualTo("low");
        assertThat(req.body().path("messages").get(0).path("role").asString()).isEqualTo("system");
        assertThat(req.body().path("messages").get(1).path("content").asString()).isEqualTo("hola");
    }

    @Test
    void jsonModeOnlyWhenModelSupportsIt() {
        client.chat(cfg(Duration.ofSeconds(2)), model("m", AiModelSpec.Kind.CHAT, false, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, true));
        assertThat(fake.requests().get(0).body().has("response_format")).isFalse();
    }

    @Test
    void mapsStatusesToTransientOrNot() {
        fake.failNextWith(429);
        assertThatThrownBy(() -> client.chat(cfg(Duration.ofSeconds(2)), model("m", AiModelSpec.Kind.CHAT, false, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, false)))
                .isInstanceOf(ProviderException.class).satisfies(e -> {
                    assertThat(((ProviderException) e).status()).isEqualTo(429);
                    assertThat(((ProviderException) e).transientFailure()).isTrue();
                });
        fake.failNextWith(400);
        assertThatThrownBy(() -> client.chat(cfg(Duration.ofSeconds(2)), model("m", AiModelSpec.Kind.CHAT, false, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, false)))
                .isInstanceOf(ProviderException.class).satisfies(e -> assertThat(((ProviderException) e).transientFailure()).isFalse());
        assertThatThrownBy(() -> client.chat(cfg(Duration.ofSeconds(2)).withKey("wrong-key-0000000000"), model("m", AiModelSpec.Kind.CHAT, false, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, false)))
                .isInstanceOf(ProviderException.class).satisfies(e -> assertThat(((ProviderException) e).status()).isEqualTo(401));
    }

    @Test
    void timeoutIsTransientWithStatusZero() {
        fake.delayMs(1500);
        assertThatThrownBy(() -> client.chat(cfg(Duration.ofMillis(300)), model("m", AiModelSpec.Kind.CHAT, false, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, false)))
                .isInstanceOf(ProviderException.class).satisfies(e -> {
                    assertThat(((ProviderException) e).status()).isZero();
                    assertThat(((ProviderException) e).transientFailure()).isTrue();
                });
    }

    @Test
    void embedsInOrderAndListsModels() {
        List<float[]> v = client.embed(cfg(Duration.ofSeconds(2)), model("e", AiModelSpec.Kind.EMBEDDING, false, Map.of()), List.of("a", "b", "c"));
        assertThat(v).hasSize(3);
        assertThat(v.get(2)[0]).isEqualTo(2f);
        assertThat(fake.requests().get(0).body().path("input").size()).isEqualTo(3);
        assertThat(client.listModels(cfg(Duration.ofSeconds(2)))).contains("deepseek-ai/DeepSeek-V3.2");
    }

    @Test
    void oversizedBodyIsRejectedAsNonTransient() {
        fake.respondWith("x".repeat(5 * 1024 * 1024));
        assertThatThrownBy(() -> client.chat(cfg(Duration.ofSeconds(10)), model("m", AiModelSpec.Kind.CHAT, false, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, false)))
                .isInstanceOf(ProviderException.class).hasMessageContaining("demasiado grande").satisfies(e -> {
                    assertThat(((ProviderException) e).status()).isEqualTo(200);
                    assertThat(((ProviderException) e).transientFailure()).isFalse();
                });
    }

    @Test
    void stalledBodyAfterHeadersTimesOutAsTransientStatusZero() {
        fake.stallBodyMs(3000);
        long t0 = System.nanoTime();
        assertThatThrownBy(() -> client.chat(cfg(Duration.ofMillis(300)), model("m", AiModelSpec.Kind.CHAT, false, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, false)))
                .isInstanceOf(ProviderException.class).satisfies(e -> {
                    assertThat(((ProviderException) e).status()).isZero();
                    assertThat(((ProviderException) e).transientFailure()).isTrue();
                });
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(1));
    }
}
