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

/** Messages API de Anthropic: /v1/messages y /v1/models. Solo JSON, sin streaming; sin embeddings. */
@Component
public class AnthropicClient implements ChatProvider {

    private static final int MAX_BODY = 4 * 1024 * 1024;
    private static final int DEFAULT_MAX_TOKENS = 4096;
    /** Los modelos Claude 5.5 usan «adaptive thinking» por defecto (en Opus no se puede desactivar): con un max_tokens diminuto
     * (la prueba del portal usa 8) pueden gastarlo todo pensando y no devolver bloque de texto. */
    static final int MIN_MAX_TOKENS = 1024;
    private static final String API_VERSION = "2023-06-01";
    private static final String CONTINUE = "(continúa la conversación)";
    private static final String JSON_INSTRUCTION = "Responde únicamente con un objeto JSON válido.";

    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();

    private final ExecutorService readers = Executors.newVirtualThreadPerTaskExecutor();

    public AnthropicClient(ObjectMapper json) { this.json = json; }

    @PreDestroy
    void shutdown() { readers.shutdownNow(); }

    @Override
    public AiProvider provider() { return AiProvider.ANTHROPIC; }

    @Override
    public ProviderChat chat(AiConfig cfg, AiModelSpec model, List<ChatMessage> messages, ChatParams p) {
        List<String> system = new ArrayList<>();
        List<Map<String, String>> msgs = new ArrayList<>();
        for (ChatMessage m : messages) {
            if (m.role() == ChatMessage.Role.SYSTEM) {
                if (!m.content().isEmpty()) system.add(m.content());
                continue;
            }
            String role = m.role() == ChatMessage.Role.ASSISTANT ? "assistant" : "user";
            if (!msgs.isEmpty() && msgs.get(msgs.size() - 1).get("role").equals(role)) {
                Map<String, String> last = msgs.get(msgs.size() - 1);
                msgs.set(msgs.size() - 1, Map.of("role", role, "content", last.get("content") + "\n\n" + m.content()));
            } else {
                msgs.add(Map.of("role", role, "content", m.content()));
            }
        }
        if (!msgs.isEmpty() && msgs.get(0).get("role").equals("assistant")) msgs.add(0, Map.of("role", "user", "content", CONTINUE));
        if (p.json()) system.add(JSON_INSTRUCTION);
        // extraParams primero: los campos fijos de abajo no pueden ser sobrescritos por ellos.
        Map<String, Object> body = new LinkedHashMap<>(model.extraParams());
        body.remove("stream");   // solo se soporta la respuesta completa (sin streaming)
        body.put("model", model.modelId());
        body.put("max_tokens", Math.max(MIN_MAX_TOKENS, p.maxTokens() != null ? p.maxTokens() : DEFAULT_MAX_TOKENS));
        // Sin «temperature»: Opus 5.5 rechaza todo parámetro de muestreo y Sonnet/Haiku 5.5 rechazan valores distintos del
        // predeterminado (HTTP 400). ChatParams.temperature() se ignora aquí; un admin puede fijarla en extraParams.
        if (system.isEmpty()) body.remove("system"); else body.put("system", String.join("\n\n", system));
        body.put("messages", msgs);
        JsonNode n = send(cfg, HttpRequest.newBuilder(uri(cfg, "/v1/messages")).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))), cfg.providerTimeout());
        StringBuilder text = new StringBuilder();
        boolean any = false;
        for (JsonNode block : n.path("content")) {
            if ("text".equals(block.path("type").asString(""))) {
                text.append(block.path("text").asString(""));
                any = true;
            }
        }
        if (!any) throw new ProviderException(200, false, "respuesta sin bloques de texto");
        JsonNode usage = n.path("usage");
        return new ProviderChat(text.toString(), usage.path("input_tokens").asInt(0), usage.path("output_tokens").asInt(0),
                usage.path("cache_read_input_tokens").asInt(0));
    }

    /** «Probar conexión»: GET /v1/models con la clave. */
    public List<String> listModels(AiConfig cfg) {
        JsonNode n = send(cfg, HttpRequest.newBuilder(uri(cfg, "/v1/models")).GET(), cfg.providerTimeout());
        List<String> ids = new ArrayList<>();
        for (JsonNode m : n.path("data")) ids.add(m.path("id").asString(""));
        return ids;
    }

    private JsonNode send(AiConfig cfg, HttpRequest.Builder b, Duration timeout) {
        HttpRequest req = b.header("x-api-key", cfg.anthropicApiKey()).header("anthropic-version", API_VERSION).header("Accept", "application/json").timeout(timeout).build();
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
            Integer retryAfter = (s == 429 || s == 529) ? parseRetryAfter(res.headers().firstValue("Retry-After").orElse(null)) : null;
            throw new ProviderException(s, s == 429 || s >= 500, "Anthropic HTTP " + s, retryAfter);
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

    private static Integer parseRetryAfter(String v) {
        if (v == null) return null;
        try {
            int n = Integer.parseInt(v.trim());
            return n >= 0 ? n : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void closeQuietly(InputStream in) {
        try { in.close(); } catch (IOException ignored) { }
    }

    private static URI uri(AiConfig cfg, String path) {
        String base = cfg.anthropicBaseUrl().endsWith("/") ? cfg.anthropicBaseUrl().substring(0, cfg.anthropicBaseUrl().length() - 1) : cfg.anthropicBaseUrl();
        return URI.create(base + path);
    }
}
