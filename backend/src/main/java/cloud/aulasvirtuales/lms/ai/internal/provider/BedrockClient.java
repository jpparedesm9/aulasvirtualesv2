package cloud.aulasvirtuales.lms.ai.internal.provider;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.ChatMessage;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrock.model.ListFoundationModelsRequest;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.BedrockRuntimeException;
import software.amazon.awssdk.services.bedrockruntime.model.CachePointBlock;
import software.amazon.awssdk.services.bedrockruntime.model.CachePointType;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.InferenceConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelRequest;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelResponse;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Bedrock Runtime: Converse (todos los modelos de chat por un mismo camino, cachePoint tras los bloques estables) e InvokeModel para
 * embeddings (Titan v2 / Cohere). Cliente reconstruido cuando cambian región, credenciales o plazo; endpoint alternativo solo en tests.
 * Cada llamada queda acotada por {@code providerTimeout} (lectura del socket y plazo total de la llamada) y el SDK no reintenta por su
 * cuenta: los reintentos, el breaker y la cola son del módulo.
 */
@Component
public class BedrockClient implements ChatProvider, EmbeddingProvider {

    private static final String JSON_INSTRUCTION = "Responde únicamente con un objeto JSON válido, sin texto antes ni después.";

    private record Key(String region, String access, String secret, Duration timeout) {
        /** Sin credenciales: un log accidental de la clave no debe filtrar ni el access key ni el secreto. */
        @Override
        public String toString() { return "Key[region=" + region + ", timeout=" + timeout + "]"; }
    }

    /** Clave y cliente publicados juntos: un lector nunca ve un cliente emparejado con la clave de otro. */
    private record Holder(Key key, BedrockRuntimeClient client) { }

    private final ObjectMapper json;
    private final String endpointOverride;
    private volatile Holder holder;

    public BedrockClient(ObjectMapper json, AiProperties props) {
        this.json = json;
        this.endpointOverride = props.bedrockEndpoint() == null || props.bedrockEndpoint().isBlank() ? null : props.bedrockEndpoint();
    }

    @Override
    public AiProvider provider() { return AiProvider.BEDROCK; }

    @Override
    public ProviderChat chat(AiConfig cfg, AiModelSpec model, List<ChatMessage> messages, ChatParams p) {
        // system: estables primero (en orden), UN cachePoint si hubo alguno, luego los no estables, luego la instrucción JSON.
        List<SystemContentBlock> system = new ArrayList<>();
        for (ChatMessage m : messages) if (m.role() == ChatMessage.Role.SYSTEM && m.stable()) system.add(SystemContentBlock.builder().text(m.content()).build());
        if (!system.isEmpty()) system.add(SystemContentBlock.builder().cachePoint(CachePointBlock.builder().type(CachePointType.DEFAULT).build()).build());
        for (ChatMessage m : messages) if (m.role() == ChatMessage.Role.SYSTEM && !m.stable()) system.add(SystemContentBlock.builder().text(m.content()).build());
        if (p.json()) system.add(SystemContentBlock.builder().text(JSON_INSTRUCTION).build());
        List<Message> turns = new ArrayList<>();
        for (ChatMessage m : messages) {
            if (m.role() == ChatMessage.Role.SYSTEM) continue;
            ConversationRole role = m.role() == ChatMessage.Role.USER ? ConversationRole.USER : ConversationRole.ASSISTANT;
            turns.add(Message.builder().role(role).content(ContentBlock.fromText(m.content())).build());
        }
        if (turns.isEmpty() || turns.get(0).role() != ConversationRole.USER) {
            turns.add(0, Message.builder().role(ConversationRole.USER).content(ContentBlock.fromText("(inicio)")).build());
        }
        InferenceConfiguration.Builder inf = InferenceConfiguration.builder().temperature((float) p.temperature());
        if (p.maxTokens() != null) inf.maxTokens(p.maxTokens());
        ConverseRequest.Builder req = ConverseRequest.builder().modelId(model.modelId()).system(system).messages(turns).inferenceConfig(inf.build());
        if (!model.extraParams().isEmpty()) req.additionalModelRequestFields(toDocument(model.extraParams()));
        ConverseResponse res = call(() -> client(cfg).converse(req.build()));
        String text = res.output() == null || res.output().message() == null ? "" : res.output().message().content().stream()
                .filter(c -> c.text() != null).map(ContentBlock::text).reduce("", String::concat);
        var u = res.usage();
        return new ProviderChat(text, u == null ? 0 : nz(u.inputTokens()), u == null ? 0 : nz(u.outputTokens()),
                u == null ? 0 : nz(u.cacheReadInputTokens()));
    }

    @Override
    public List<float[]> embed(AiConfig cfg, AiModelSpec model, List<String> texts) {
        boolean cohere = model.modelId().startsWith("cohere.");
        if (cohere) {
            JsonNode n = invoke(cfg, model.modelId(), Map.of("texts", texts, "input_type", "search_document", "embedding_types", List.of("float"),
                    // Sin esto, un texto por encima del límite de tokens hace fallar el lote entero.
                    "truncate", "END"));
            JsonNode arr = n.path("embeddings").path("float");
            if (!arr.isArray()) arr = n.path("embeddings");
            if (arr.size() != texts.size()) throw new ProviderException(200, false, "embeddings incompletos");
            List<float[]> out = new ArrayList<>();
            for (JsonNode e : arr) out.add(floats(e));
            return out;
        }
        List<float[]> out = new ArrayList<>();
        for (String t : texts) {
            JsonNode n = invoke(cfg, model.modelId(), model.dimensions() == null ? Map.of("inputText", t)
                    : Map.of("inputText", t, "dimensions", model.dimensions(), "normalize", true));
            out.add(floats(n.path("embedding")));
        }
        return out;
    }

    /** «Probar conexión»: ListFoundationModels (1 página) con las credenciales propuestas. */
    public List<String> listModels(AiConfig cfg) {
        var b = software.amazon.awssdk.services.bedrock.BedrockClient.builder().region(Region.of(cfg.bedrockRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(cfg.bedrockAccessKey(), cfg.bedrockSecretKey())))
                .httpClientBuilder(UrlConnectionHttpClient.builder().socketTimeout(cfg.providerTimeout()).connectionTimeout(Duration.ofSeconds(5)))
                .overrideConfiguration(bounded(cfg.providerTimeout()));
        if (endpointOverride != null) b.endpointOverride(URI.create(endpointOverride));
        try (var control = b.build()) {
            return call(() -> control.listFoundationModels(ListFoundationModelsRequest.builder().build()).modelSummaries().stream()
                    .map(s -> s.modelId()).toList());
        }
    }

    private JsonNode invoke(AiConfig cfg, String modelId, Map<String, Object> body) {
        InvokeModelRequest req = InvokeModelRequest.builder().modelId(modelId).contentType("application/json").accept("application/json")
                .body(SdkBytes.fromUtf8String(json.writeValueAsString(body))).build();
        InvokeModelResponse res = call(() -> client(cfg).invokeModel(req));
        try {
            return json.readTree(res.body().asByteArray());
        } catch (RuntimeException e) {
            throw new ProviderException(200, false, "respuesta ilegible");
        }
    }

    private <T> T call(java.util.function.Supplier<T> action) {
        try {
            return action.get();
        } catch (BedrockRuntimeException | software.amazon.awssdk.services.bedrock.model.BedrockException e) {
            int s = e.statusCode();
            String type = e.awsErrorDetails() == null ? "" : String.valueOf(e.awsErrorDetails().errorCode());
            boolean transientFailure = s == 429 || s >= 500 || type.contains("Throttling") || type.contains("ServiceUnavailable")
                    || type.contains("ModelNotReady");
            throw new ProviderException(s, transientFailure, "Bedrock " + type + " HTTP " + s);
        } catch (SdkClientException e) {
            // incluye ApiCallTimeoutException / ApiCallAttemptTimeoutException (plazo del proveedor vencido): estado 0, transitorio
            throw new ProviderException(0, true, e.getClass().getSimpleName());
        }
    }

    private BedrockRuntimeClient client(AiConfig cfg) {
        Key k = new Key(cfg.bedrockRegion(), cfg.bedrockAccessKey(), cfg.bedrockSecretKey(), cfg.providerTimeout());
        Holder h = holder;
        if (h != null && k.equals(h.key())) return h.client();
        synchronized (this) {
            h = holder;
            if (h != null && k.equals(h.key())) return h.client();
            var b = BedrockRuntimeClient.builder().region(Region.of(k.region()))
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(k.access(), k.secret())))
                    .httpClientBuilder(UrlConnectionHttpClient.builder().socketTimeout(k.timeout()).connectionTimeout(Duration.ofSeconds(5)))
                    .overrideConfiguration(bounded(k.timeout()));
            if (endpointOverride != null) b.endpointOverride(URI.create(endpointOverride));
            Holder fresh = new Holder(k, b.build());
            holder = fresh;
            if (h != null) h.client().close();
            return fresh.client();
        }
    }

    /** Plazo total de la llamada y de cada intento = el del proveedor; sin reintentos propios del SDK. */
    private static ClientOverrideConfiguration bounded(Duration timeout) {
        return ClientOverrideConfiguration.builder().apiCallTimeout(timeout).apiCallAttemptTimeout(timeout)
                .retryStrategy(AwsRetryStrategy.doNotRetry()).build();
    }

    private static Document toDocument(Map<String, Object> m) {
        Map<String, Document> out = new java.util.LinkedHashMap<>();
        m.forEach((k, v) -> out.put(k, toDocument(v)));
        return Document.fromMap(out);
    }

    private static Document toDocument(Object v) {
        if (v == null) return Document.fromNull();
        if (v instanceof Boolean b) return Document.fromBoolean(b);
        if (v instanceof Integer i) return Document.fromNumber(i);
        if (v instanceof Long l) return Document.fromNumber(l);
        if (v instanceof Number n) return Document.fromNumber(n.doubleValue());
        if (v instanceof Map<?, ?> map) {
            Map<String, Document> out = new java.util.LinkedHashMap<>();
            map.forEach((k, x) -> out.put(String.valueOf(k), toDocument(x)));
            return Document.fromMap(out);
        }
        if (v instanceof List<?> list) return Document.fromList(list.stream().map(BedrockClient::toDocument).toList());
        return Document.fromString(String.valueOf(v));
    }

    private static float[] floats(JsonNode arr) {
        if (!arr.isArray()) throw new ProviderException(200, false, "embedding ausente");
        float[] v = new float[arr.size()];
        for (int i = 0; i < v.length; i++) v[i] = (float) arr.get(i).asDouble();
        return v;
    }

    private static int nz(Integer i) { return i == null ? 0 : i; }
}
