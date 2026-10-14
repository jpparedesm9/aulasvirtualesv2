package cloud.aulasvirtuales.lms.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * API REST de Cloudflare (Email Sending y verificación de tokens) simulada en un HttpServer local (uno por JVM).
 * AbstractIntegrationTest apunta app.mail.cloudflare.api-base-url aquí: ningún test llama a Cloudflare de verdad. Atiende
 * {@code POST /client/v4/accounts/{ACCOUNT_ID}/email/sending/send}, {@code GET .../accounts/{ACCOUNT_ID}/tokens/verify} y
 * {@code GET .../user/tokens/verify}, y valida {@code Authorization: Bearer}. {@link #USER_TOKEN} solo pasa la verificación
 * de usuario (como un token de usuario real). El estado es global a la JVM: los consumidores llaman a {@link #reset()}.
 */
public final class FakeCloudflare {
    public static final String ACCOUNT_ID = "9f2195939eccc3a8be1a44f6f3427f83";
    public static final String API_TOKEN = "cf-account-token-0000000000000000";
    public static final String USER_TOKEN = "cf-user-token-00000000000000000000";
    private static final FakeCloudflare INSTANCE = new FakeCloudflare();

    /** Correo recibido; {@code fromName} y {@code replyTo} son null si no venían. */
    public record Sent(String from, String fromName, String to, String subject, String text, String replyTo, String html) { }

    /** Respuesta programada para el siguiente envío: HTTP, código de error de Cloudflare (0 = éxito) y cabecera Retry-After. */
    public record Scripted(int status, int code, String retryAfter) { }

    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private final Queue<Scripted> script = new ConcurrentLinkedQueue<>();
    private volatile int sendAttempts;
    private volatile boolean bounceAll;

    private FakeCloudflare() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeCloudflare get() { return INSTANCE; }

    /** Termina en {@code /client/v4}, como la URL real de la API. */
    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/client/v4"; }

    public void reset() { sent.clear(); script.clear(); sendAttempts = 0; bounceAll = false; }

    public List<Sent> sent() { return List.copyOf(sent); }

    /** Peticiones de envío recibidas, aceptadas o no. */
    public int sendAttempts() { return sendAttempts; }

    /** Las próximas peticiones de envío responden, en orden, lo programado; después vuelven a aceptarse. */
    public void script(Scripted... responses) { script.addAll(List.of(responses)); }

    /** Los envíos aceptados devuelven al destinatario en {@code permanent_bounces}. */
    public void bounceAll() { bounceAll = true; }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            byte[] body = ex.getRequestBody().readAllBytes();
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            String account = "/client/v4/accounts/" + ACCOUNT_ID;
            if (method.equals("POST") && path.equals(account + "/email/sending/send")) {
                sendAttempts++;
                Scripted next = script.poll();
                if (next != null && next.code() != 0) {
                    if (next.retryAfter() != null) ex.getResponseHeaders().set("Retry-After", next.retryAfter());
                    error(ex, next.status(), next.code(), "email.sending.error.simulated");
                } else if (!("Bearer " + API_TOKEN).equals(auth) && !("Bearer " + USER_TOKEN).equals(auth)) {
                    error(ex, 401, 10101, "email.sending.error.authentication.unauthorized");
                } else {
                    JsonNode n = json.readTree(body);
                    JsonNode from = n.path("from");
                    String to = n.path("to").asString(null);
                    sent.add(new Sent(from.isObject() ? from.path("address").asString(null) : from.asString(null),
                            from.isObject() ? from.path("name").asString(null) : null, to, n.path("subject").asString(null),
                            n.path("text").asString(null), n.path("reply_to").asString(null), n.path("html").asString(null)));
                    String result = bounceAll
                            ? "{\"delivered\":[],\"permanent_bounces\":[\"" + to + "\"],\"queued\":[]}"
                            : "{\"delivered\":[\"" + to + "\"],\"permanent_bounces\":[],\"queued\":[]}";
                    reply(ex, 200, "{\"success\":true,\"errors\":[],\"messages\":[],\"result\":" + result + "}");
                }
            } else if (method.equals("GET") && path.equals(account + "/tokens/verify")) {
                verify(ex, ("Bearer " + API_TOKEN).equals(auth));
            } else if (method.equals("GET") && path.equals("/client/v4/user/tokens/verify")) {
                verify(ex, ("Bearer " + USER_TOKEN).equals(auth));
            } else {
                error(ex, 404, 10000, "email.sending.error.not_found");
            }
        } catch (RuntimeException e) {
            error(ex, 400, 10001, "email.sending.error.invalid_request_schema");
        }
    }

    private static void verify(HttpExchange ex, boolean valid) throws IOException {
        if (valid) reply(ex, 200, "{\"success\":true,\"errors\":[],\"messages\":[],\"result\":{\"id\":\"t1\",\"status\":\"active\"}}");
        else error(ex, 401, 1000, "Invalid API Token");
    }

    private static void error(HttpExchange ex, int status, int code, String message) throws IOException {
        reply(ex, status, "{\"success\":false,\"errors\":[{\"code\":" + code + ",\"message\":\"" + message + "\"}],\"messages\":[],\"result\":null}");
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
        ex.close();
    }
}
