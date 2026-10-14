package cloud.aulasvirtuales.lms.ai.internal.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.ChatMessage;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.support.AiTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBedrock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class BedrockClientTest {

    final FakeBedrock fake = FakeBedrock.get();
    final BedrockClient client = new BedrockClient(JsonMapper.builder().build(), new AiProperties(fake.baseUrl(), true, 1000));

    AiConfig cfg() { return cfg(Duration.ofSeconds(2)); }

    AiConfig cfg(Duration providerTimeout) {
        return new AiConfig("us-east-1", AiTestSettings.AWS_ACCESS, AiTestSettings.AWS_SECRET, null, null, null, null, Duration.ofSeconds(1), Duration.ZERO,
                Duration.ZERO, Duration.ZERO, providerTimeout, Duration.ZERO);
    }

    static AiModelSpec model(String id, AiModelSpec.Kind kind, Map<String, Object> extra) {
        return new AiModelSpec(UUID.randomUUID(), AiProvider.BEDROCK, kind, id, id, null, null, null, 10, false, 8, extra, true, 1, null, null, null, null);
    }

    @BeforeEach
    void reset() { fake.reset(); }

    @Test
    void converseWithStableSystemAsCachePointAndJsonInstruction() {
        ProviderChat r = client.chat(cfg(), model("anthropic.claude-haiku-5-5", AiModelSpec.Kind.CHAT, Map.of("top_k", 5)),
                List.of(ChatMessage.stableSystem("Eres tutor"), ChatMessage.system("Hoy es lunes"), ChatMessage.user("hola"), ChatMessage.assistant("¿sí?"), ChatMessage.user("dime")),
                new ChatParams(64, 0.2, true));
        assertThat(r.content()).isEqualTo("OK");
        assertThat(r.promptTokens()).isEqualTo(12);
        assertThat(r.completionTokens()).isEqualTo(3);
        assertThat(r.cachedTokens()).isEqualTo(4);
        var req = fake.requests().get(0);
        assertThat(req.path()).isEqualTo("/model/anthropic.claude-haiku-5-5/converse");
        var system = req.body().path("system");
        assertThat(system.get(0).path("text").asString()).isEqualTo("Eres tutor");
        assertThat(system.get(1).has("cachePoint")).isTrue();
        assertThat(system.get(2).path("text").asString()).isEqualTo("Hoy es lunes");
        assertThat(system.get(3).path("text").asString()).contains("JSON");
        assertThat(req.body().path("messages").size()).isEqualTo(3);
        assertThat(req.body().path("messages").get(0).path("role").asString()).isEqualTo("user");
        assertThat(req.body().path("inferenceConfig").path("maxTokens").asInt()).isEqualTo(64);
        assertThat(req.body().path("additionalModelRequestFields").path("top_k").asInt()).isEqualTo(5);
    }

    @Test
    void throttlingIsTransientValidationIsNot() {
        fake.failNextWith(429, "ThrottlingException");
        assertThatThrownBy(() -> client.chat(cfg(), model("m", AiModelSpec.Kind.CHAT, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, false)))
                .isInstanceOf(ProviderException.class).satisfies(e -> {
                    assertThat(((ProviderException) e).status()).isEqualTo(429);
                    assertThat(((ProviderException) e).transientFailure()).isTrue();
                });
        fake.failNextWith(400, "ValidationException");
        assertThatThrownBy(() -> client.chat(cfg(), model("m", AiModelSpec.Kind.CHAT, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, false)))
                .isInstanceOf(ProviderException.class).satisfies(e -> assertThat(((ProviderException) e).transientFailure()).isFalse());
    }

    @Test
    void titanEmbeddingsOnePerTextInOrderAndListModels() {
        List<float[]> v = client.embed(cfg(), model("amazon.titan-embed-text-v2:0", AiModelSpec.Kind.EMBEDDING, Map.of()), List.of("a", "b"));
        assertThat(v).hasSize(2);
        assertThat(v.get(0)[0]).isEqualTo(0f);
        assertThat(v.get(1)[0]).isEqualTo(1f);
        assertThat(fake.requests().get(0).body().path("inputText").asString()).isEqualTo("a");
        assertThat(client.listModels(cfg())).contains("anthropic.claude-haiku-5-5");
    }

    @Test
    void cohereEmbeddingsAreOneBatchAndAskTheProviderToTruncateLongTexts() {
        List<float[]> v = client.embed(cfg(), model("cohere.embed-multilingual-v3", AiModelSpec.Kind.EMBEDDING, Map.of()), List.of("a", "b"));
        assertThat(v).hasSize(2);
        assertThat(v.get(1)[0]).isEqualTo(1f);
        assertThat(fake.requests()).hasSize(1);
        var body = fake.requests().get(0).body();
        assertThat(body.path("texts").size()).isEqualTo(2);
        assertThat(body.path("truncate").asString()).isEqualTo("END");
    }

    @Test
    void slowProviderIsBoundedByProviderTimeoutAndIsTransient() {
        fake.delayNextBy(Duration.ofSeconds(3));
        long t0 = System.nanoTime();
        assertThatThrownBy(() -> client.chat(cfg(Duration.ofMillis(300)), model("m", AiModelSpec.Kind.CHAT, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, false)))
                .isInstanceOf(ProviderException.class).satisfies(e -> {
                    assertThat(((ProviderException) e).status()).isZero();
                    assertThat(((ProviderException) e).transientFailure()).isTrue();
                });
        // sin reintentos del SDK que lo alarguen: acotado por el plazo del proveedor, no por la lentitud del servidor
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofMillis(2500));
    }

    @Test
    void changedProviderTimeoutRebuildsTheClient() {
        fake.delayNextBy(Duration.ofMillis(1200));
        // plazo amplio: la respuesta lenta se acepta
        assertThat(client.chat(cfg(Duration.ofSeconds(5)), model("m", AiModelSpec.Kind.CHAT, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, false)).content()).isEqualTo("OK");
        fake.delayNextBy(Duration.ofMillis(1200));
        // plazo reducido: el cliente se reconstruye con el nuevo plazo y la misma demora ahora vence
        assertThatThrownBy(() -> client.chat(cfg(Duration.ofMillis(300)), model("m", AiModelSpec.Kind.CHAT, Map.of()), List.of(ChatMessage.user("x")), new ChatParams(8, 0.3, false)))
                .isInstanceOf(ProviderException.class).satisfies(e -> assertThat(((ProviderException) e).transientFailure()).isTrue());
    }
}
