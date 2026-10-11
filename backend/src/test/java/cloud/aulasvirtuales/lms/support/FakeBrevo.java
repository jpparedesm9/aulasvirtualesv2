package cloud.aulasvirtuales.lms.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * API transaccional de Brevo simulada en un HttpServer local (uno por JVM). AbstractIntegrationTest apunta
 * app.mail.brevo.api-base-url aquí: ningún test envía correo de verdad. Valida la cabecera api-key.
 * El estado es global a la JVM: los consumidores deben llamar a {@link #reset()} en su {@code @BeforeEach}.
 */
public final class FakeBrevo {
    public static final String API_KEY = "xkeysib-test-0000000000000000";

    public record Sent(String from, String fromName, String to, String subject, String text, String replyTo) { }

    private static final FakeBrevo INSTANCE = new FakeBrevo();

    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private volatile int failStatus;

    private FakeBrevo() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeBrevo get() { return INSTANCE; }

    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/v3"; }

    public void reset() { sent.clear(); failStatus = 0; }

    public List<Sent> sent() { return sent; }

    /** Las próximas peticiones responden este HTTP (0 = comportamiento normal). */
    public void failWith(int status) { failStatus = status; }

    private void handle(HttpExchange ex) throws IOException {
        try (ex) {
            String path = ex.getRequestURI().getPath();
            if (failStatus != 0) {
                respond(ex, failStatus, "{\"code\":\"simulated\",\"message\":\"fallo simulado\"}");
                return;
            }
            if (!API_KEY.equals(ex.getRequestHeaders().getFirst("api-key"))) {
                respond(ex, 401, "{\"code\":\"unauthorized\",\"message\":\"Key not found\"}");
                return;
            }
            if ("GET".equals(ex.getRequestMethod()) && "/v3/account".equals(path)) {
                respond(ex, 200, "{\"email\":\"ops@example.test\",\"companyName\":\"Aulas Test\"}");
                return;
            }
            if ("POST".equals(ex.getRequestMethod()) && "/v3/smtp/email".equals(path)) {
                JsonNode b = json.readTree(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String from = b.path("sender").path("email").asString("");
                if (from.isBlank()) {
                    respond(ex, 400, "{\"code\":\"missing_parameter\",\"message\":\"sender is missing\"}");
                    return;
                }
                sent.add(new Sent(from, b.path("sender").path("name").asString(null), b.path("to").path(0).path("email").asString(""),
                        b.path("subject").asString(""), b.path("textContent").asString(""), b.path("replyTo").path("email").asString(null)));
                respond(ex, 201, "{\"messageId\":\"<test-" + sent.size() + "@smtp-relay.mailin.fr>\"}");
                return;
            }
            respond(ex, 404, "{\"code\":\"not_found\",\"message\":\"not found\"}");
        }
    }

    private static void respond(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(b);
        }
    }
}
