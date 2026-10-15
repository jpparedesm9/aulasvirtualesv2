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

/** API Messages de Anthropic simulada (uno por JVM). Estado global: reset() en cada @BeforeEach. */
public final class FakeAnthropic {
    public static final String API_KEY = AiTestSettings.ANTHROPIC_KEY;

    public record Request(String method, String path, String apiKey, String version, String contentType, JsonNode body) { }

    private static final FakeAnthropic INSTANCE = new FakeAnthropic();

    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger failNext = new AtomicInteger(0);
    private final AtomicReference<String> retryAfter = new AtomicReference<>();
    private final AtomicLong delayMs = new AtomicLong(0);
    private final AtomicReference<String> text = new AtomicReference<>("OK");
    private final AtomicReference<String> rawResponse = new AtomicReference<>();

    private FakeAnthropic() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeAnthropic get() { return INSTANCE; }

    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    public void reset() { requests.clear(); failNext.set(0); retryAfter.set(null); delayMs.set(0); text.set("OK"); rawResponse.set(null); }

    public List<Request> requests() { return new ArrayList<>(requests); }

    public void failNextWith(int status) { retryAfter.set(null); failNext.set(status); }

    /** Como failNextWith, con cabecera Retry-After. */
    public void failNextWith(int status, String retryAfterHeader) { retryAfter.set(retryAfterHeader); failNext.set(status); }

    public void delayMs(long ms) { delayMs.set(ms); }

    public void respondWith(String t) { text.set(t); }

    /** Cuerpo JSON 200 literal para /v1/messages (p. ej. sin bloques de texto). */
    public void respondRaw(String jsonBody) { rawResponse.set(jsonBody); }

    private void handle(HttpExchange ex) {
        try {
            serve(ex);
        } catch (IOException e) {
            // el cliente ya cerró (p. ej. por timeout)
        } finally {
            ex.close();
        }
    }

    private void serve(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String key = ex.getRequestHeaders().getFirst("x-api-key");
        byte[] raw = ex.getRequestBody().readAllBytes();
        JsonNode body = raw.length == 0 ? json.nullNode() : json.readTree(raw);
        requests.add(new Request(ex.getRequestMethod(), path, key, ex.getRequestHeaders().getFirst("anthropic-version"),
                ex.getRequestHeaders().getFirst("content-type"), body));
        int fail = failNext.getAndSet(0);
        String ra = retryAfter.get();
        String reply = text.get();
        String rawBody = rawResponse.get();
        long d = delayMs.get();
        if (d > 0) {
            try { Thread.sleep(d); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        if (fail != 0) {
            if (ra != null) ex.getResponseHeaders().add("Retry-After", ra);
            reply(ex, fail, "{\"type\":\"error\",\"error\":{\"type\":\"simulated_error\",\"message\":\"simulated\"}}");
            return;
        }
        if (!API_KEY.equals(key)) { reply(ex, 401, "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"unauthorized\"}}"); return; }
        switch (path) {
            case "/v1/messages" -> reply(ex, 200, rawBody != null ? rawBody : json.writeValueAsString(Map.of(
                    "type", "message", "role", "assistant",
                    "content", List.of(Map.of("type", "text", "text", reply)),
                    "usage", Map.of("input_tokens", 12, "output_tokens", 3, "cache_read_input_tokens", 4))));
            case "/v1/models" -> reply(ex, 200, "{\"data\":[{\"id\":\"claude-sonnet-4-5\"},{\"id\":\"claude-haiku-4-5\"}]}");
            default -> reply(ex, 404, "{\"error\":{\"message\":\"not found\"}}");
        }
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }
}
