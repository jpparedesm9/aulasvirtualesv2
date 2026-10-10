package cloud.aulasvirtuales.lms.ai.internal.provider;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.ChatMessage;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** API compatible con OpenAI de DeepInfra: /chat/completions, /embeddings, /models. Solo JSON, sin streaming. */
@Component
public class DeepInfraClient implements ChatProvider, EmbeddingProvider {

    private static final int MAX_BODY = 4 * 1024 * 1024;

    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();

    private final ExecutorService readers = Executors.newVirtualThreadPerTaskExecutor();

    public DeepInfraClient(ObjectMapper json) { this.json = json; }

    @PreDestroy
    void shutdown() { readers.shutdownNow(); }

    @Override
    public AiProvider provider() { return AiProvider.DEEPINFRA; }

    @Override
    public ProviderChat chat(AiConfig cfg, AiModelSpec model, List<ChatMessage> messages, ChatParams p) {
        Map<String, Object> body = new LinkedHashMap<>(model.extraParams());
        body.put("model", model.modelId());
        List<Map<String, String>> msgs = new ArrayList<>();
        for (ChatMessage m : messages) msgs.add(Map.of("role", m.role().name().toLowerCase(Locale.ROOT), "content", m.content()));
        body.put("messages", msgs);
        if (p.maxTokens() != null) body.put("max_tokens", p.maxTokens());
        body.put("temperature", p.temperature());
        if (p.json() && model.supportsJson()) body.put("response_format", Map.of("type", "json_object"));
        JsonNode n = post(cfg, "/chat/completions", body);
        JsonNode choice = n.path("choices").path(0).path("message");
        if (choice.isMissingNode()) throw new ProviderException(200, false, "respuesta sin choices");
        JsonNode usage = n.path("usage");
        return new ProviderChat(choice.path("content").asString(""), usage.path("prompt_tokens").asInt(0),
                usage.path("completion_tokens").asInt(0), usage.path("prompt_tokens_details").path("cached_tokens").asInt(0));
    }

    @Override
    public List<float[]> embed(AiConfig cfg, AiModelSpec model, List<String> texts) {
        JsonNode n = post(cfg, "/embeddings", Map.of("model", model.modelId(), "input", texts, "encoding_format", "float"));
        JsonNode data = n.path("data");
        if (!data.isArray() || data.size() != texts.size()) throw new ProviderException(200, false, "respuesta de embeddings incompleta");
        float[][] out = new float[texts.size()][];
        for (JsonNode item : data) {
            int idx = item.path("index").asInt(-1);
            JsonNode emb = item.path("embedding");
            if (idx < 0 || idx >= out.length || !emb.isArray()) throw new ProviderException(200, false, "embedding fuera de orden");
            float[] v = new float[emb.size()];
            for (int i = 0; i < v.length; i++) v[i] = (float) emb.get(i).asDouble();
            out[idx] = v;
        }
        return List.of(out);
    }

    /** «Probar conexión»: GET /models con la clave. */
    public List<String> listModels(AiConfig cfg) {
        JsonNode n = send(cfg, HttpRequest.newBuilder(uri(cfg, "/models")).GET(), cfg.providerTimeout());
        List<String> ids = new ArrayList<>();
        for (JsonNode m : n.path("data")) ids.add(m.path("id").asString(""));
        return ids;
    }

    private JsonNode post(AiConfig cfg, String path, Object body) {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(cfg, path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return send(cfg, b, cfg.providerTimeout());
    }

    private JsonNode send(AiConfig cfg, HttpRequest.Builder b, Duration timeout) {
        HttpRequest req = b.header("Authorization", "Bearer " + cfg.deepInfraApiKey()).header("Accept", "application/json").timeout(timeout).build();
        long deadline = System.nanoTime() + timeout.toNanos();
        HttpResponse<InputStream> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException e) {
            throw new ProviderException(0, true, "timeout");
        } catch (IOException e) {
            throw new ProviderException(0, true, e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderException(0, true, "interrumpido");
        }
        int s = res.statusCode();
        if (s < 200 || s >= 300) {
            closeQuietly(res.body());
            throw new ProviderException(s, s == 429 || s >= 500, "DeepInfra HTTP " + s);
        }
        // HttpRequest.timeout solo cubre hasta las cabeceras: la lectura del cuerpo tiene su propio plazo (el mismo desde el inicio).
        // Se lee como máximo MAX_BODY + 1 bytes: el tope acota la memoria y no solo el parseo.
        InputStream in = res.body();
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            closeQuietly(in);
            throw new ProviderException(0, true, "timeout");
        }
        Future<byte[]> read = readers.submit(() -> in.readNBytes(MAX_BODY + 1));
        byte[] body;
        try {
            body = read.get(remaining, TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            closeQuietly(in);
            read.cancel(true);
            throw new ProviderException(0, true, "timeout");
        } catch (ExecutionException e) {
            closeQuietly(in);
            throw new ProviderException(0, true, e.getCause() == null ? "error de lectura" : e.getCause().getClass().getSimpleName());
        } catch (InterruptedException e) {
            closeQuietly(in);
            read.cancel(true);
            Thread.currentThread().interrupt();
            throw new ProviderException(0, true, "interrumpido");
        }
        closeQuietly(in);
        if (body.length > MAX_BODY) throw new ProviderException(s, false, "respuesta demasiado grande");
        try {
            return json.readTree(body);
        } catch (RuntimeException e) {
            throw new ProviderException(s, false, "respuesta ilegible");
        }
    }

    private static void closeQuietly(InputStream in) {
        try { in.close(); } catch (IOException ignored) { }
    }

    private static URI uri(AiConfig cfg, String path) {
        String base = cfg.deepInfraBaseUrl().endsWith("/") ? cfg.deepInfraBaseUrl().substring(0, cfg.deepInfraBaseUrl().length() - 1) : cfg.deepInfraBaseUrl();
        return URI.create(base + path);
    }
}
