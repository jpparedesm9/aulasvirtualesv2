package cloud.aulasvirtuales.lms.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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

/** API compatible con OpenAI simulada (uno por JVM). Estado global: reset() en cada @BeforeEach. */
public final class FakeDeepInfra {
    public static final String API_KEY = AiTestSettings.DEEPINFRA_KEY;

    public record Request(String path, String auth, JsonNode body) { }

    private static final FakeDeepInfra INSTANCE = new FakeDeepInfra();

    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger failNext = new AtomicInteger(0);
    private final AtomicInteger failAll = new AtomicInteger(0);
    private final AtomicLong delayMs = new AtomicLong(0);
    private final AtomicLong stallBodyMs = new AtomicLong(0);
    private final AtomicReference<String> content = new AtomicReference<>("OK");
    private final AtomicInteger embeddingSize = new AtomicInteger(8);

    private FakeDeepInfra() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeDeepInfra get() { return INSTANCE; }

    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    public void reset() { requests.clear(); failNext.set(0); failAll.set(0); delayMs.set(0); stallBodyMs.set(0); content.set("OK"); embeddingSize.set(8); }

    public List<Request> requests() { return new ArrayList<>(requests); }

    public void failNextWith(int status) { failNext.set(status); }

    public void failAllWith(int status) { failAll.set(status); }

    public void delayMs(long ms) { delayMs.set(ms); }

    /** Envía las cabeceras 200 enseguida, escribe unos bytes de un cuerpo más largo de lo declarado y se queda parado. */
    public void stallBodyMs(long ms) { stallBodyMs.set(ms); }

    public void respondWith(String text) { content.set(text); }

    /** Longitud de cada vector que devuelve /embeddings (8 por defecto). */
    public void embeddingSize(int n) { embeddingSize.set(n); }

    private void handle(HttpExchange ex) {
        try {
            serve(ex);
        } catch (IOException e) {
            // el cliente ya cerró (p. ej. por timeout): no hay a quién responder
        } finally {
            ex.close();
        }
    }

    private void serve(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        byte[] raw = ex.getRequestBody().readAllBytes();
        JsonNode body = raw.length == 0 ? json.nullNode() : json.readTree(raw);
        requests.add(new Request(path, auth, body));
        // Instantánea ANTES de la espera: un manejador rezagado no debe leer el estado del test siguiente tras reset().
        int fail = failNext.getAndSet(0);
        if (fail == 0) fail = failAll.get();
        String reply = content.get();
        int dims = embeddingSize.get();
        long stall = stallBodyMs.get();
        long d = delayMs.get();
        if (d > 0) {
            try { Thread.sleep(d); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        if (stall > 0 && fail == 0) { stallBody(ex, stall); return; }
        if (fail != 0) { reply(ex, fail, "{\"error\":{\"message\":\"simulated\"}}"); return; }
        if (!("Bearer " + API_KEY).equals(auth)) { reply(ex, 401, "{\"error\":{\"message\":\"unauthorized\"}}"); return; }
        switch (path) {
            case "/chat/completions" -> reply(ex, 200, json.writeValueAsString(Map.of(
                    "choices", List.of(Map.of("message", Map.of("role", "assistant", "content", reply))),
                    "usage", Map.of("prompt_tokens", 12, "completion_tokens", 3, "prompt_tokens_details", Map.of("cached_tokens", 4)))));
            case "/embeddings" -> {
                List<Map<String, Object>> data = new ArrayList<>();
                int n = body.path("input").size();
                for (int i = 0; i < n; i++) {
                    List<Float> v = new ArrayList<>();
                    for (int j = 0; j < dims; j++) v.add((float) i);
                    data.add(Map.of("index", i, "embedding", v));
                }
                reply(ex, 200, json.writeValueAsString(Map.of("data", data, "usage", Map.of("prompt_tokens", n * 3))));
            }
            case "/models" -> reply(ex, 200, "{\"data\":[{\"id\":\"deepseek-ai/DeepSeek-V3.2\"},{\"id\":\"BAAI/bge-m3\"}]}");
            default -> reply(ex, 404, "{\"error\":{\"message\":\"not found\"}}");
        }
    }

    private static void stallBody(HttpExchange ex, long ms) throws IOException {
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, 1000);
        OutputStream os = ex.getResponseBody();
        os.write("{\"choices\"".getBytes(StandardCharsets.UTF_8));
        os.flush();
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }
}
