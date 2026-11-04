package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.RecordingStatus;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.Signature;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Cloudflare RealtimeKit simulado en un HttpServer local (uno por JVM), calcado de {@link FakeVideoService}. Sirve la API REST bajo
 * {@code /accounts/{cuenta}/realtime/kit/{app}/…} (reuniones, participantes, presets, grabaciones) y la clave pública de firma de
 * webhooks en {@code /.well-known/webhooks.json}. Exige {@code Authorization: Bearer <cualquiera>} y guarda la cabecera recibida.
 * El estado es global a la JVM: los consumidores llaman a {@link #reset()} en su {@code @BeforeEach}.
 * {@link #failNextWith(int)} se aplica a la siguiente petición de la API (no a la de claves de webhook) y responde un cuerpo con
 * {@code "secret"} para que los tests comprueben que el cliente no lo filtra.
 */
public final class FakeRealtimeKit {

    /** Petición recibida por la API simulada (el cuerpo es el texto crudo). */
    public record Request(String method, String path, String authorization, String body) { }

    /** Alta de participante recibida: reunión de la ruta, cabecera Authorization y cuerpo JSON ya interpretado. */
    public record Participant(UUID meetingId, String authorization, JsonNode body) { }

    private static final Pattern MEETINGS = Pattern.compile("^/accounts/[^/]+/realtime/kit/[^/]+/meetings$");
    private static final Pattern PARTICIPANTS = Pattern.compile("^/accounts/[^/]+/realtime/kit/[^/]+/meetings/([^/]+)/participants$");
    private static final Pattern PRESETS = Pattern.compile("^/accounts/[^/]+/realtime/kit/[^/]+/presets$");
    private static final Pattern RECORDING = Pattern.compile("^/accounts/[^/]+/realtime/kit/[^/]+/recordings/([^/]+)$");
    private static final String KEYS_PATH = "/.well-known/webhooks.json";
    private static final FakeRealtimeKit INSTANCE = new FakeRealtimeKit();

    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final List<JsonNode> meetings = new CopyOnWriteArrayList<>();
    private final List<Participant> participants = new CopyOnWriteArrayList<>();
    private final Map<UUID, RecordingStatus> recordings = new ConcurrentHashMap<>();
    private final AtomicInteger keyFetches = new AtomicInteger();
    private volatile KeyPair keys = newKeys();
    private final AtomicInteger failNextStatus = new AtomicInteger();
    private final java.util.concurrent.atomic.AtomicReference<String> failNextBody = new java.util.concurrent.atomic.AtomicReference<>();
    private volatile long createMeetingDelayMillis;
    private volatile boolean failKeyFetch;

    private FakeRealtimeKit() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeRealtimeKit get() { return INSTANCE; }

    /** Valor de {@code app.calendar.realtimekit.api-base-url}: el cliente cuelga de aquí {@code /accounts/…}. */
    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    /** Valor de {@code app.calendar.realtimekit.webhook-keys-url}. */
    public String webhookKeysUrl() { return baseUrl() + KEYS_PATH; }

    /** Vacía peticiones, reuniones, participantes, grabaciones, contador de claves y fallo pendiente. Conserva el par de claves vigente. */
    public synchronized void reset() {
        requests.clear();
        meetings.clear();
        participants.clear();
        recordings.clear();
        keyFetches.set(0);
        failNextStatus.set(0);
        failNextBody.set(null);
        createMeetingDelayMillis = 0;
        failKeyFetch = false;
    }

    public List<Request> requests() { return List.copyOf(requests); }

    /** Reuniones creadas desde el último {@link #reset()}. */
    public int meetingsCreated() { return meetings.size(); }

    /** Cuerpo JSON de la última {@code POST …/meetings} recibida, ya interpretado; {@code null} si no hubo ninguna. */
    public JsonNode lastCreateMeeting() { return meetings.isEmpty() ? null : meetings.getLast(); }

    /** Cabecera Authorization de la última {@code POST …/meetings}; {@code null} si no hubo ninguna. */
    public String lastCreateAuthorization() {
        return requests.reversed().stream().filter(r -> r.method().equals("POST") && MEETINGS.matcher(r.path()).matches())
                .map(Request::authorization).findFirst().orElse(null);
    }

    public List<Participant> participants() { return List.copyOf(participants); }

    /** La siguiente petición a la API (no a las claves de webhook) responde {@code status} con un cuerpo que contiene «secret». */
    public void failNextWith(int status) { failNextStatus.set(status); }

    /** Como {@link #failNextWith(int)} pero con el cuerpo dado (p. ej. el 400 de validación de Cloudflare). */
    public void failNextWith(int status, String body) {
        failNextBody.set(body);
        failNextStatus.set(status);
    }

    /** Retardo artificial de cada {@code POST …/meetings} (para solapar peticiones concurrentes); {@link #reset()} lo quita. */
    public void setCreateMeetingDelayMillis(long millis) { createMeetingDelayMillis = millis; }

    /** Deja la grabación disponible para {@code GET …/recordings/{id}}; sin esto responde 404. */
    public void setRecording(UUID id, RecordingStatus r) { recordings.put(id, r); }

    /** Mientras esté activo, la clave pública de webhooks responde 500 (la petición cuenta en {@link #keyFetches()}); {@link #reset()} lo quita. */
    public void failKeyFetch(boolean fail) { failKeyFetch = fail; }

    /** Cuántas veces se pidió la clave pública de webhooks. */
    public int keyFetches() { return keyFetches.get(); }

    /** Genera un par RSA nuevo: lo firmado con el anterior deja de verificar (test de rotación). */
    public void rotateKeys() { keys = newKeys(); }

    /** {@code rtk-signature}: RSA-SHA256 con la privada vigente, en Base64, sobre los bytes crudos. */
    public String sign(byte[] body) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(keys.getPrivate());
            s.update(body);
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyPair newKeys() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String publicKeyPem() {
        String b64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(keys.getPublic().getEncoded());
        return "-----BEGIN PUBLIC KEY-----\n" + b64 + "\n-----END PUBLIC KEY-----\n";
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (path.equals(KEYS_PATH) && method.equals("GET")) {
                keyFetches.incrementAndGet();
                if (failKeyFetch) {
                    reply(ex, 500, "{\"success\":false}");
                    return;
                }
                ObjectNode n = json.createObjectNode();
                n.putObject("data").put("publicKey", publicKeyPem());
                reply(ex, 200, json.writeValueAsString(n));
                return;
            }
            requests.add(new Request(method, path, auth, body));
            int fail = failNextStatus.getAndSet(0);
            if (fail != 0) {
                String custom = failNextBody.getAndSet(null);
                reply(ex, fail, custom != null ? custom : "{\"secret\":\"x\"}");
                return;
            }
            if (auth == null || !auth.startsWith("Bearer ") || auth.length() <= 7) {
                reply(ex, 401, "{\"success\":false}");
                return;
            }
            route(ex, method, path, body);
        } finally {
            ex.close();
        }
    }

    private void route(HttpExchange ex, String method, String path, String body) throws IOException {
        Matcher m = MEETINGS.matcher(path);
        if (m.matches() && method.equals("POST")) {
            JsonNode req = json.readTree(body);
            sleep(createMeetingDelayMillis);
            meetings.add(req);
            ObjectNode n = json.createObjectNode().put("success", true);
            n.putObject("data").put("id", UUID.randomUUID().toString()).put("title", req.path("title").asString("")).put("status", "ACTIVE");
            reply(ex, 201, json.writeValueAsString(n));
            return;
        }
        m = PARTICIPANTS.matcher(path);
        if (m.matches() && method.equals("POST")) {
            JsonNode req = json.readTree(body);
            participants.add(new Participant(UUID.fromString(m.group(1)), ex.getRequestHeaders().getFirst("Authorization"), req));
            ObjectNode n = json.createObjectNode().put("success", true);
            n.putObject("data").put("id", UUID.randomUUID().toString()).put("token", "fake-client-token-" + req.path("custom_participant_id").asString(""))
                    .put("custom_participant_id", req.path("custom_participant_id").asString(""))
                    .put("expires_on", req.path("token").path("expires_on").asString(""));
            reply(ex, 201, json.writeValueAsString(n));
            return;
        }
        if (PRESETS.matcher(path).matches() && method.equals("GET")) {
            reply(ex, 200, "{\"success\":true,\"data\":[]}");
            return;
        }
        m = RECORDING.matcher(path);
        if (m.matches() && method.equals("GET")) {
            UUID id;
            try {
                id = UUID.fromString(m.group(1));
            } catch (IllegalArgumentException e) {
                reply(ex, 404, "{\"success\":false}");
                return;
            }
            RecordingStatus r = recordings.get(id);
            if (r == null) {
                reply(ex, 404, "{\"success\":false}");
                return;
            }
            ObjectNode root = json.createObjectNode().put("success", true);
            ObjectNode d = root.putObject("data");
            d.put("id", r.id().toString()).put("status", r.status());
            if (r.outputFileName() != null) d.put("output_file_name", r.outputFileName());
            if (r.fileSize() != null) d.put("file_size", r.fileSize());
            if (r.durationSeconds() != null) d.put("recording_duration", r.durationSeconds());
            if (r.startedTime() != null) d.put("started_time", r.startedTime().toString());
            if (r.stoppedTime() != null) d.put("stopped_time", r.stoppedTime().toString());
            if (r.downloadUrl() != null) d.put("download_url", r.downloadUrl());
            if (r.downloadUrlExpiry() != null) d.put("download_url_expiry", r.downloadUrlExpiry().toString());
            reply(ex, 200, json.writeValueAsString(root));
            return;
        }
        reply(ex, 404, "{\"success\":false}");
    }

    private static void sleep(long millis) {
        if (millis <= 0) return;
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(b);
        }
    }
}
