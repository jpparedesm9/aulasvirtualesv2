package cloud.aulasvirtuales.lms.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Bedrock Runtime + Bedrock simulados (sin verificar SigV4). Estado global: reset() en cada @BeforeEach. */
public final class FakeBedrock {
    public record Request(String path, JsonNode body) { }

    private static final FakeBedrock INSTANCE = new FakeBedrock();
    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger failStatus = new AtomicInteger(0);
    private final AtomicInteger failAll = new AtomicInteger(0);
    private final AtomicReference<String> failType = new AtomicReference<>("");
    private final AtomicReference<String> content = new AtomicReference<>("OK");
    private final AtomicInteger invocations = new AtomicInteger(0);
    private final AtomicLong delayNextMs = new AtomicLong(0);
    private final AtomicLong delayAllMs = new AtomicLong(0);

    private FakeBedrock() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeBedrock get() { return INSTANCE; }
    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
    public void reset() { requests.clear(); failStatus.set(0); failAll.set(0); failType.set(""); content.set("OK"); invocations.set(0); delayNextMs.set(0); delayAllMs.set(0); }
    public List<Request> requests() { return new ArrayList<>(requests); }
    public void failNextWith(int status, String errorType) { failStatus.set(status); failType.set(errorType); }
    public void failAllWith(int status, String errorType) { failAll.set(status); failType.set(errorType); }
    public void respondWith(String text) { content.set(text); }
    /** La próxima petición responde tras esta demora (para probar el plazo del proveedor). */
    public void delayNextBy(Duration d) { delayNextMs.set(d.toMillis()); }
    /** Todas las peticiones responden tras esta demora (para saturar el cupo en pruebas de concurrencia). */
    public void delayAllBy(Duration d) { delayAllMs.set(d.toMillis()); }

    private void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        byte[] raw = ex.getRequestBody().readAllBytes();
        JsonNode body = raw.length == 0 ? json.nullNode() : json.readTree(raw);
        requests.add(new Request(path, body));
        // estado leído al entrar, antes de dormir: un manejador rezagado de una prueba anterior no consume el de la siguiente
        long delay = delayNextMs.getAndSet(0);
        if (delay == 0) delay = delayAllMs.get();
        int fail = failStatus.getAndSet(0);
        if (fail == 0) fail = failAll.get();
        String type = failType.get();
        String text = content.get();
        if (delay > 0) {
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (fail != 0) {
            ex.getResponseHeaders().add("x-amzn-ErrorType", type);
            reply(ex, fail, "{\"message\":\"simulated\"}");
            return;
        }
        if (path.endsWith("/converse")) {
            reply(ex, 200, json.writeValueAsString(Map.of(
                    "output", Map.of("message", Map.of("role", "assistant", "content", List.of(Map.of("text", text)))),
                    "stopReason", "end_turn",
                    "usage", Map.of("inputTokens", 12, "outputTokens", 3, "totalTokens", 15, "cacheReadInputTokens", 4))));
        } else if (path.endsWith("/invoke")) {
            if (body.path("texts").isArray()) {
                // Formato de Cohere: un vector por texto, en orden.
                List<List<Float>> vs = new ArrayList<>();
                for (int k = 0; k < body.path("texts").size(); k++) vs.add(List.of((float) k, 0f));
                reply(ex, 200, json.writeValueAsString(Map.of("embeddings", Map.of("float", vs))));
                return;
            }
            int i = invocations.getAndIncrement();
            List<Float> v = new ArrayList<>();
            for (int j = 0; j < 8; j++) v.add((float) i);
            reply(ex, 200, json.writeValueAsString(Map.of("embedding", v, "inputTextTokenCount", 3)));
        } else if (path.equals("/foundation-models")) {
            reply(ex, 200, "{\"modelSummaries\":[{\"modelId\":\"anthropic.claude-haiku-5-5\",\"modelName\":\"Claude Haiku 5.5\"}]}");
        } else {
            reply(ex, 404, "{\"message\":\"not found\"}");
        }
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        try {
            ex.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
        } catch (IOException e) {
            // el cliente ya cortó (plazo vencido): nada que responder
        }
    }
}
