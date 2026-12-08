package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.SessionInfo;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Class: FakeNexora
 * Nexora simulated in a local HttpServer (one per JVM), modelled on {@link FakeRealtimeKit}. Serves the REST routes of
 * Nexora/docs/api.md used by the client ({@code /v1/key}, meetings, participants, sessions, integration/connect) and requires
 * {@code Authorization: Bearer nx_...} (401 INVALID_KEY otherwise). Bodies are strict like the real ones: an unknown field is a 400.
 * The state is global to the JVM: consumers call {@link #reset()} in their {@code @BeforeEach}.
 * {@link #failNextWith(int, String)} applies to the next request and answers an error body whose message holds {@link #ERROR_MARKER},
 * so tests can check that the client does not leak it.
 */
public final class FakeNexora {

    /** Text that the fake puts in the {@code message} of every error it fabricates; it must never show up in an exception message. */
    public static final String ERROR_MARKER = "nexora-body-marker-do-not-leak";

    /** Request received (the body is the raw text). */
    public record Request(String method, String path, String authorization, String body) { }

    /** Participant registered: meeting of the path, the Authorization header and the parsed JSON body. */
    public record Participant(String meetingId, String authorization, JsonNode body) { }

    private static final String CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final Pattern MEETING = Pattern.compile("^/v1/meetings/(mtg_[0-9A-Z]{26})$");
    private static final Pattern END = Pattern.compile("^/v1/meetings/(mtg_[0-9A-Z]{26})/end$");
    private static final Pattern PARTICIPANTS = Pattern.compile("^/v1/meetings/(mtg_[0-9A-Z]{26})/participants$");
    private static final Pattern SESSIONS = Pattern.compile("^/v1/meetings/(mtg_[0-9A-Z]{26})/sessions$");
    private static final Set<String> CREATE_FIELDS = Set.of("title", "pageSize", "maxParticipants", "permissions", "metadata", "mediaProfile");
    private static final Set<String> MEDIA_PROFILES = Set.of("legacy", "eco", "standard", "premium", "classroom");
    private static final Set<String> PARTICIPANT_FIELDS = Set.of("role", "name", "externalId", "picture", "expiresAt");
    private static final FakeNexora INSTANCE = new FakeNexora();

    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final SecureRandom random = new SecureRandom();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final List<JsonNode> meetingBodies = new CopyOnWriteArrayList<>();
    private final List<Participant> participants = new CopyOnWriteArrayList<>();
    private final Map<String, String> meetingStatus = new ConcurrentHashMap<>();
    private final Map<String, String> participantIds = new ConcurrentHashMap<>();
    private final Map<String, List<SessionInfo>> sessions = new ConcurrentHashMap<>();
    private final AtomicInteger secretVersion = new AtomicInteger();
    private final AtomicInteger failNextStatus = new AtomicInteger();
    private final AtomicReference<String> failNextBody = new AtomicReference<>();
    private final AtomicReference<String> redirectNext = new AtomicReference<>();
    private volatile String secret = "";
    private volatile String webhookUrl;
    private volatile long createMeetingDelayMillis;
    private volatile boolean mediaProfilesEnabled = true;

    private FakeNexora() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
        reset();
    }

    public static FakeNexora get() { return INSTANCE; }

    /** Tenant key the tests store in {@code meetings.nexora.api_key}. */
    public static final String TEST_KEY = "nx_TestKeySecret9876abcd";

    /**
     * Function: connectedSettings
     * The platform settings of a Nexora that is CONNECTED (what saving the key and pressing "Conectar" leave stored): the test key, this
     * fake's base URL and its current webhook secret (so webhooks signed by {@link #signWebhook} verify).
     *
     * Returns:
     * The settings to pass to {@code PlatformSettings.update}.
     */
    public Map<String, String> connectedSettings() {
        return Map.of(SettingKeys.NEXORA_API_KEY, TEST_KEY, SettingKeys.NEXORA_BASE_URL, baseUrl(), SettingKeys.NEXORA_WEBHOOK_SECRET, secret);
    }

    /**
     * Function: keyOnlySettings
     * A Nexora with the key saved but "Conectar" never pressed: no webhook secret, so no webhook would ever arrive.
     *
     * Returns:
     * The settings to pass to {@code PlatformSettings.update}.
     */
    public Map<String, String> keyOnlySettings() {
        return Map.of(SettingKeys.NEXORA_API_KEY, TEST_KEY, SettingKeys.NEXORA_BASE_URL, baseUrl());
    }

    /** Value of {@code app.calendar.nexora.default-base-url}: the client appends {@code /v1/...} to it. */
    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    /** Clears requests, meetings, participants, sessions, webhook and the pending failure or redirect. The secret goes back to a fresh random one. */
    public synchronized void reset() {
        requests.clear();
        meetingBodies.clear();
        participants.clear();
        meetingStatus.clear();
        participantIds.clear();
        sessions.clear();
        failNextStatus.set(0);
        failNextBody.set(null);
        redirectNext.set(null);
        webhookUrl = null;
        createMeetingDelayMillis = 0;
        mediaProfilesEnabled = true;
        secretVersion.set(0);
        setSecret("whsec-fake-" + newBody(24));
    }

    public List<Request> requests() { return List.copyOf(requests); }

    /** Meetings created since the last {@link #reset()}. */
    public int meetingsCreated() { return meetingBodies.size(); }

    /** JSON body of the last {@code POST /v1/meetings} received, parsed; {@code null} if there was none. */
    public JsonNode lastCreateMeeting() { return meetingBodies.isEmpty() ? null : meetingBodies.getLast(); }

    public List<Participant> participants() { return List.copyOf(participants); }

    /** The next request to the API answers {@code status} with the Nexora error body {@code {"error":{"code":code,"message":...}}}. */
    public void failNextWith(int status, String code) {
        failNextBody.set("{\"error\":{\"code\":\"" + code + "\",\"message\":\"" + ERROR_MARKER + "\"}}");
        failNextStatus.set(status);
    }

    /** Like {@link #failNextWith(int, String)} but with a raw body (to test codes that are not UPPER_SNAKE or bodies that are not JSON). */
    public void failNextWithBody(int status, String body) {
        failNextBody.set(body);
        failNextStatus.set(status);
    }

    /** The next request to the API answers 302 with this {@code Location}; a client that follows it makes a second request. */
    public void redirectNextTo(String location) { redirectNext.set(location); }

    /** {@code POST /v1/meetings} waits this long before answering, so that concurrent first entries overlap with the creation. */
    public void setCreateMeetingDelayMillis(long millis) { createMeetingDelayMillis = millis; }

    /** {@code false}: like a Nexora environment without its "media_profiles" feature, any profile but "legacy" is refused (400). */
    public void setMediaProfilesEnabled(boolean enabled) { mediaProfilesEnabled = enabled; }

    /** Sessions that {@code GET /v1/meetings/{id}/sessions} returns for a meeting (with no attendances). */
    public void sessions(String meetingId, List<SessionInfo> list) { sessions.put(meetingId, List.copyOf(list)); }

    /** Sets the webhook secret that {@code connect} returns, and bumps {@code secretsVersion} (as a rotation does). */
    public void setSecret(String value) {
        secret = value;
        secretVersion.incrementAndGet();
    }

    /**
     * Function: signWebhook
     * Builds the real {@code Nexora-Signature} header: {@code t=<seconds>,v1=<HMAC-SHA256 hex of "t.body">}, keyed with the current
     * secret text (not decoded).
     *
     * Parameters:
     * body - The raw body, byte for byte.
     * t - Unix seconds of the attempt.
     *
     * Returns:
     * The header value.
     */
    public String signWebhook(byte[] body, long t) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((t + ".").getBytes(StandardCharsets.UTF_8));
            return "t=" + t + ",v1=" + HexFormat.of().formatHex(mac.doFinal(body));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }

    private String newId(String prefix) { return prefix + "_" + newBody(26); }

    private String newBody(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(CROCKFORD.charAt(random.nextInt(32)));
        return sb.toString();
    }

    private static void sleep(long millis) {
        if (millis <= 0) return;
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new Request(method, path, auth, body));
            String redirect = redirectNext.getAndSet(null);
            if (redirect != null) {
                ex.getResponseHeaders().add("Location", redirect);
                reply(ex, 302, "");
                return;
            }
            int fail = failNextStatus.getAndSet(0);
            if (fail != 0) {
                reply(ex, fail, failNextBody.getAndSet(null));
                return;
            }
            if (auth == null || !auth.startsWith("Bearer nx_") || auth.length() <= "Bearer nx_".length()) {
                error(ex, 401, "INVALID_KEY");
                return;
            }
            route(ex, method, path, auth, body);
        } finally {
            ex.close();
        }
    }

    private void route(HttpExchange ex, String method, String path, String auth, String body) throws IOException {
        if (path.equals("/v1/key") && method.equals("GET")) {
            reply(ex, 200, "{\"ok\":true,\"service\":\"meetings\"}");
            return;
        }
        if (path.equals("/v1/meetings") && method.equals("POST")) {
            JsonNode req = parseStrict(body, CREATE_FIELDS);
            // the real service: title up to 200 (counted in UTF-16 units, as zod does)
            if (req == null || req.path("title").asString("").length() > 200) {
                error(ex, 400, "VALIDATION_ERROR");
                return;
            }
            // the real service: an unknown profile is invalid, and so is any profile but "legacy" where the feature is off
            if (req.has("mediaProfile")) {
                String profile = req.path("mediaProfile").asString("");
                if (!MEDIA_PROFILES.contains(profile) || (!mediaProfilesEnabled && !profile.equals("legacy"))) {
                    error(ex, 400, "VALIDATION_ERROR");
                    return;
                }
            }
            sleep(createMeetingDelayMillis);
            String id = newId("mtg");
            meetingBodies.add(req);
            meetingStatus.put(id, "idle");
            reply(ex, 201, json.writeValueAsString(json.createObjectNode().put("id", id)));
            return;
        }
        Matcher m = MEETING.matcher(path);
        if (m.matches()) {
            String id = m.group(1);
            if (!meetingStatus.containsKey(id)) {
                error(ex, 404, "NOT_FOUND");
                return;
            }
            if (method.equals("GET")) {
                ObjectNode n = json.createObjectNode().put("id", id).put("status", meetingStatus.get(id));
                n.putNull("session");
                reply(ex, 200, json.writeValueAsString(n));
                return;
            }
            if (method.equals("DELETE")) {
                meetingStatus.remove(id);
                reply(ex, 204, null);
                return;
            }
        }
        m = END.matcher(path);
        if (m.matches() && method.equals("POST")) {
            if (!meetingStatus.containsKey(m.group(1))) {
                error(ex, 404, "NOT_FOUND");
                return;
            }
            reply(ex, 204, null);
            return;
        }
        m = PARTICIPANTS.matcher(path);
        if (m.matches() && method.equals("POST")) {
            String meetingId = m.group(1);
            JsonNode req = parseStrict(body, PARTICIPANT_FIELDS);
            if (!meetingStatus.containsKey(meetingId)) {
                error(ex, 404, "NOT_FOUND");
                return;
            }
            // the real service: name from 1 to 100 (counted in UTF-16 units, as zod does)
            int nameLength = req == null ? 0 : req.path("name").asString("").length();
            if (req == null || !req.hasNonNull("role") || nameLength < 1 || nameLength > 100 || !req.hasNonNull("externalId")
                    || !req.hasNonNull("expiresAt")) {
                error(ex, 400, "VALIDATION_ERROR");
                return;
            }
            participants.add(new Participant(meetingId, auth, req));
            // the same externalId in the same meeting is the same participant, with a new token
            String externalId = req.path("externalId").asString("");
            String pid = participantIds.computeIfAbsent(meetingId + "/" + externalId, k -> newId("ptc"));
            ObjectNode n = json.createObjectNode().put("id", pid).put("token", "fake-nexora-token-" + externalId);
            reply(ex, 201, json.writeValueAsString(n));
            return;
        }
        m = SESSIONS.matcher(path);
        if (m.matches() && method.equals("GET")) {
            if (!meetingStatus.containsKey(m.group(1))) {
                error(ex, 404, "NOT_FOUND");
                return;
            }
            ArrayNode arr = json.createArrayNode();
            for (SessionInfo s : sessions.getOrDefault(m.group(1), List.of())) {
                ObjectNode o = arr.addObject().put("id", s.id()).put("startedAt", s.startedAt().toString());
                if (s.endedAt() == null) o.putNull("endedAt");
                else o.put("endedAt", s.endedAt().toString());
                o.put("participantSeconds", s.participantSeconds());
                o.putArray("attendances");
            }
            reply(ex, 200, json.writeValueAsString(json.createObjectNode().set("sessions", arr)));
            return;
        }
        if (path.equals("/v1/integration/connect") && method.equals("POST")) {
            JsonNode req = parseStrict(body.isBlank() ? "{}" : body, Set.of("webhookUrl"));
            if (req == null) {
                error(ex, 400, "VALIDATION_ERROR");
                return;
            }
            if (req.hasNonNull("webhookUrl")) webhookUrl = req.path("webhookUrl").asString("");
            ObjectNode n = json.createObjectNode();
            ObjectNode w = n.putObject("webhook");
            if (webhookUrl == null) w.putNull("url");
            else w.put("url", webhookUrl);
            w.put("secret", secret);
            n.put("secretsVersion", "v" + secretVersion.get());
            reply(ex, 200, json.writeValueAsString(n));
            return;
        }
        error(ex, 404, "NOT_FOUND");
    }

    /** Parses a JSON object whose keys are all in {@code allowed}; {@code null} when it is not an object or has an unknown field. */
    private JsonNode parseStrict(String body, Set<String> allowed) {
        try {
            JsonNode n = body.isBlank() ? json.createObjectNode() : json.readTree(body);
            if (!n.isObject()) return null;
            for (String k : n.propertyNames()) if (!allowed.contains(k)) return null;
            return n;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void error(HttpExchange ex, int status, String code) throws IOException {
        reply(ex, status, "{\"error\":{\"code\":\"" + code + "\",\"message\":\"" + ERROR_MARKER + "\"}}");
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        if (body == null) {   // 204: no content
            ex.sendResponseHeaders(status, -1);
            return;
        }
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        if (b.length == 0) {
            ex.sendResponseHeaders(status, -1);
            return;
        }
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(b);
        }
    }
}
