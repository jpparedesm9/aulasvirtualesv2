package cloud.aulasvirtuales.lms.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * API transaccional v3 de Brevo simulada en un HttpServer local (uno por JVM). AbstractIntegrationTest apunta
 * app.mail.brevo.api-base-url aquí: ningún test llama a Brevo de verdad. Atiende {@code GET /v3/account} y
 * {@code POST /v3/smtp/email}, y valida la cabecera {@code api-key}.
 * El estado es global a la JVM: los consumidores deben llamar a {@link #reset()} en su {@code @BeforeEach}.
 * {@link #failWith} se evalúa ANTES de comprobar la clave (el fallo simulado se devuelve aunque la clave sea otra).
 */
public final class FakeBrevo {
    public static final String API_KEY = "xkeysib-test-0000000000000000";
    private static final String DEFAULT_SEND_REPLY = "{\"messageId\":\"<fake@brevo.test>\"}";
    private static final FakeBrevo INSTANCE = new FakeBrevo();

    /** Correo recibido en {@code POST /smtp/email}; {@code fromName} y {@code replyTo} son null si no venían. */
    public record Sent(String from, String fromName, String to, String subject, String text, String replyTo, String html) { }

    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private volatile int failStatus;
    private volatile String sendReply = DEFAULT_SEND_REPLY;
    private volatile Duration delay = Duration.ZERO;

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

    /** Termina en {@code /v3}, como la URL real de Brevo. */
    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/v3"; }

    public void reset() { sent.clear(); failStatus = 0; sendReply = DEFAULT_SEND_REPLY; delay = Duration.ZERO; }

    public List<Sent> sent() { return List.copyOf(sent); }

    /** Responde {@code status} (con un error JSON de Brevo) a toda petición. */
    public void failWith(int status) { failStatus = status; }

    /** Cuerpo con el que responde 201 al envío (por defecto un {@code messageId}); puede ser vacío o no JSON. */
    public void replyToSendWith(String body) { sendReply = body; }

    /** Espera {@code d} y entonces cierra sin responder ni registrar nada, para toda petición (para probar el tiempo agotado); {@link #reset()} lo quita. */
    public void delayNextResponses(Duration d) { delay = d; }

    private void handle(HttpExchange ex) throws IOException {
        try {
            if (!delay.isZero()) {
                // el cliente ya se rindió: se descarta sin registrar nada, para no contaminar a otros tests con un envío tardío
                Thread.sleep(delay.toMillis());
                ex.close();
                return;
            }
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            byte[] body = ex.getRequestBody().readAllBytes();
            if (failStatus != 0) {
                reply(ex, failStatus, "{\"code\":\"simulated\",\"message\":\"fallo simulado\"}");
            } else if (!API_KEY.equals(ex.getRequestHeaders().getFirst("api-key"))) {
                reply(ex, 401, "{\"code\":\"unauthorized\",\"message\":\"Key not found\"}");
            } else if (method.equals("GET") && path.equals("/v3/account")) {
                reply(ex, 200, "{\"companyName\":\"Aulas Test\",\"email\":\"admin@aulas.test\"}");
            } else if (method.equals("POST") && path.equals("/v3/smtp/email")) {
                JsonNode n = json.readTree(body);
                sent.add(new Sent(n.path("sender").path("email").asString(null), n.path("sender").path("name").asString(null),
                        n.path("to").path(0).path("email").asString(null), n.path("subject").asString(null),
                        n.path("textContent").asString(null), n.path("replyTo").path("email").asString(null),
                        n.path("htmlContent").asString(null)));
                reply(ex, 201, sendReply);
            } else {
                reply(ex, 404, "{\"code\":\"not_found\",\"message\":\"Not found\"}");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ex.close();
        } catch (RuntimeException e) {
            reply(ex, 400, "{\"code\":\"invalid_parameter\",\"message\":\"cuerpo no válido\"}");
        }
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
        }
        ex.close();
    }
}
