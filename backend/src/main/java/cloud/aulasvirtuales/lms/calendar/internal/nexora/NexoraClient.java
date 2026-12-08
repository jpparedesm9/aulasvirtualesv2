package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Class: NexoraClient
 * Minimal client of the Nexora REST API (Nexora/docs/api.md): Bearer with the tenant key, no redirects, time limits and a cap on the
 * response size. Failures are reduced to {@link NexoraException} (status and a short code, never bodies, keys or tokens). This client
 * writes no logs: the key travels on every request.
 */
@Component
public class NexoraClient {

    private static final int MAX_BODY = 256 * 1024;
    private static final int ERROR_BODY_MAX = 8 * 1024;
    /** Nexora ids: {@code <prefix>_<26 Crockford base32 characters>} (upper case, no I, L, O or U). */
    private static final String ID_BODY = "[0-9A-HJKMNP-TV-Z]{26}";
    private static final Pattern MEETING_ID = Pattern.compile("^mtg_" + ID_BODY + "$");
    private static final Pattern SESSION_ID = Pattern.compile("^rms_" + ID_BODY + "$");
    /** Only an UPPER_SNAKE code from the error body is kept; anything else could repeat what was sent. */
    private static final Pattern ERROR_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,59}$");

    /**
     * Parameters:
     * title - Room title.
     * metadata - Opaque text (up to 512) that comes back in the webhooks; null to omit it.
     * mediaProfile - Nexora media profile ("classroom", "standard"...); null or blank to omit it (Nexora then applies "legacy").
     */
    public record CreateMeeting(String title, String metadata, String mediaProfile) {
        /** A meeting with no media profile. */
        public CreateMeeting(String title, String metadata) { this(title, metadata, null); }
    }

    /**
     * Parameters:
     * role - "host" or "participant".
     * name - Display name (1 to 100).
     * externalId - The user's id in this system (1 to 128).
     * expiresAt - Token expiry: in the future and at most 7 days away.
     */
    public record AddParticipant(String role, String name, String externalId, Instant expiresAt) { }

    /** {@code status}: idle, live or ended. */
    public record MeetingState(String status) { }

    /** One room session; {@code endedAt} is null while it is still open. */
    public record SessionInfo(String id, Instant startedAt, Instant endedAt, int participantSeconds) { }

    /** Result of "connect": the registered webhook URL, the HMAC secret and its version. The secret is masked in toString(). */
    public record Connected(String webhookUrl, String secret, String secretsVersion) {
        @Override
        public String toString() { return "Connected[webhookUrl=" + webhookUrl + ", secret=****, secretsVersion=" + secretsVersion + "]"; }
    }

    private final NexoraProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final ExecutorService reader = Executors.newVirtualThreadPerTaskExecutor();

    public NexoraClient(NexoraProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    /**
     * Function: createMeeting
     * Creates a meeting with the title, the metadata and the media profile: the room cap and the permissions stay at Nexora's defaults.
     * A Nexora environment without its "media_profiles" feature refuses any profile but "legacy" with 400 VALIDATION_ERROR.
     *
     * Parameters:
     * c - Current settings.
     * m - Title, optional metadata and optional media profile.
     *
     * Returns:
     * The meeting id ("mtg_...").
     *
     * Throws:
     * NexoraException - On any failure.
     */
    public String createMeeting(NexoraConfig c, CreateMeeting m) {
        ObjectNode body = mapper.createObjectNode();
        if (m.title() != null) body.put("title", m.title());
        if (m.metadata() != null && !m.metadata().isEmpty()) body.put("metadata", m.metadata());
        if (m.mediaProfile() != null && !m.mediaProfile().isBlank()) body.put("mediaProfile", m.mediaProfile());
        String id = send(c, "POST", "/v1/meetings", body).path("id").asString("");
        if (!MEETING_ID.matcher(id).matches()) throw new NexoraException(0, "invalid-response");
        return id;
    }

    /**
     * Function: addParticipant
     * Registers a person in the meeting and returns the token that opens the room. Repeating it for the same {@code externalId} is valid
     * (same participant, new token).
     *
     * Parameters:
     * c - Current settings.
     * meetingRef - The meeting id.
     * p - Role, name, the user's id and the token expiry.
     *
     * Returns:
     * The participant token (a secret: never log it).
     *
     * Throws:
     * NexoraException - On any failure.
     */
    public String addParticipant(NexoraConfig c, String meetingRef, AddParticipant p) {
        ObjectNode body = mapper.createObjectNode();
        body.put("role", p.role());
        body.put("name", p.name());
        body.put("externalId", p.externalId());
        body.put("expiresAt", p.expiresAt().truncatedTo(ChronoUnit.SECONDS).toString());
        String token = send(c, "POST", "/v1/meetings/" + meetingId(meetingRef) + "/participants", body).path("token").asString("");
        if (token.isBlank()) throw new NexoraException(0, "invalid-response");
        return token;
    }

    /**
     * Function: endMeeting
     * Ends the session in progress and removes everybody. With no open session it does nothing.
     *
     * Parameters:
     * c - Current settings.
     * meetingRef - The meeting id.
     *
     * Throws:
     * NexoraException - On any failure.
     */
    public void endMeeting(NexoraConfig c, String meetingRef) {
        send(c, "POST", "/v1/meetings/" + meetingId(meetingRef) + "/end", null);
    }

    /**
     * Function: deleteMeeting
     * Closes the meeting for good: everybody is removed and every token stops working.
     *
     * Parameters:
     * c - Current settings.
     * meetingRef - The meeting id.
     *
     * Throws:
     * NexoraException - On any failure.
     */
    public void deleteMeeting(NexoraConfig c, String meetingRef) {
        send(c, "DELETE", "/v1/meetings/" + meetingId(meetingRef), null);
    }

    /**
     * Function: meeting
     * State of a meeting.
     *
     * Parameters:
     * c - Current settings.
     * meetingRef - The meeting id.
     *
     * Returns:
     * Its state, or empty when Nexora does not know it (404 NOT_FOUND: deleted, unknown or from another tenant).
     *
     * Throws:
     * NexoraException - On any other failure.
     */
    public Optional<MeetingState> meeting(NexoraConfig c, String meetingRef) {
        JsonNode d;
        try {
            d = send(c, "GET", "/v1/meetings/" + meetingId(meetingRef), null);
        } catch (NexoraException e) {
            if (isNotFound(e)) return Optional.empty();
            throw e;
        }
        String status = d.path("status").asString("");
        if (status.isBlank()) throw new NexoraException(0, "invalid-response");
        return Optional.of(new MeetingState(status));
    }

    /**
     * Function: sessions
     * Room sessions of a meeting (with the billed seconds), oldest first as Nexora returns them.
     *
     * Parameters:
     * c - Current settings.
     * meetingRef - The meeting id.
     *
     * Returns:
     * The sessions; empty when Nexora does not know the meeting.
     *
     * Throws:
     * NexoraException - On any other failure.
     */
    public List<SessionInfo> sessions(NexoraConfig c, String meetingRef) {
        JsonNode d;
        try {
            d = send(c, "GET", "/v1/meetings/" + meetingId(meetingRef) + "/sessions", null);
        } catch (NexoraException e) {
            if (isNotFound(e)) return List.of();
            throw e;
        }
        JsonNode arr = d.path("sessions");
        if (!arr.isArray()) throw new NexoraException(0, "invalid-response");
        List<SessionInfo> out = new ArrayList<>();
        for (JsonNode s : arr) {
            String id = s.path("id").asString("");
            Instant started = instantOrNull(s, "startedAt");
            if (!SESSION_ID.matcher(id).matches() || started == null || !s.path("participantSeconds").isIntegralNumber()) {
                throw new NexoraException(0, "invalid-response");
            }
            out.add(new SessionInfo(id, started, instantOrNull(s, "endedAt"), s.path("participantSeconds").asInt()));
        }
        return out;
    }

    /**
     * Function: checkKey
     * "Test connection": the key is valid for the meetings service and the tenant can do new work (200 on {@code GET /v1/key}).
     *
     * Parameters:
     * c - Current settings.
     *
     * Throws:
     * NexoraException - 401 INVALID_KEY, 402 TENANT_SUSPENDED or BUDGET_EXCEEDED, 403 KEY_SERVICE_MISMATCH or SERVICE_DISABLED, 429, or a
     *   transport failure. A 200 that is not Nexora's answer is {@code invalid-response}.
     */
    public void checkKey(NexoraConfig c) {
        JsonNode d = send(c, "GET", "/v1/key", null);
        if (!d.path("ok").asBoolean(false) || !"meetings".equals(d.path("service").asString(""))) throw new NexoraException(0, "invalid-response");
    }

    /**
     * Function: connect
     * Registers the URL that receives the webhooks and collects the signing secret. Idempotent: it does not rotate the secret.
     *
     * Parameters:
     * c - Current settings.
     * webhookUrl - Public https URL of this platform's webhook; null leaves the registered one untouched.
     *
     * Returns:
     * The registered URL, the secret and its version.
     *
     * Throws:
     * NexoraException - On any failure (429 when called more than 10 times per minute).
     */
    public Connected connect(NexoraConfig c, String webhookUrl) {
        ObjectNode body = mapper.createObjectNode();
        if (webhookUrl != null) body.put("webhookUrl", webhookUrl);
        JsonNode d = send(c, "POST", "/v1/integration/connect", body);
        JsonNode w = d.path("webhook");
        String secret = w.path("secret").asString("");
        if (secret.isBlank()) throw new NexoraException(0, "invalid-response");
        return new Connected(w.path("url").asString(""), secret, d.path("secretsVersion").asString(""));
    }

    /** Only Nexora's own {@code 404 NOT_FOUND} means "unknown meeting"; a 404 from a wrong URL, a proxy or an unknown route is a failure. */
    private static boolean isNotFound(NexoraException e) { return e.status() == 404 && "NOT_FOUND".equals(e.code()); }

    private static String meetingId(String ref) {
        // the id goes into the path: only its real shape, never a value that could alter the URL
        if (ref == null || !MEETING_ID.matcher(ref).matches()) throw new NexoraException(0, "bad-config");
        return ref;
    }

    private JsonNode send(NexoraConfig c, String method, String path, Object body) {
        if (!c.isConfigured()) throw new NexoraException(0, "bad-config");
        URI uri;
        HttpRequest.Builder b;
        try {
            uri = URI.create(c.baseUrl().replaceAll("/+$", "") + path);
            b = HttpRequest.newBuilder(uri).timeout(props.requestTimeout())
                    .header("Authorization", "Bearer " + c.apiKey()).header("Accept", "application/json");
        } catch (IllegalArgumentException e) {
            // a URL or key that is not valid for a request (control characters...): fixed reason, never the value
            throw new NexoraException(0, "bad-config");
        }
        long deadline = System.nanoTime() + props.requestTimeout().toNanos();
        CompletableFuture<HttpResponse<InputStream>> pending = null;
        InputStream in = null;
        try {
            if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
            else b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
            pending = http.sendAsync(b.build(), HttpResponse.BodyHandlers.ofInputStream());
            // HttpRequest.timeout only covers up to the headers: the total deadline (headers + body) is enforced here
            HttpResponse<InputStream> r = pending.get(remaining(deadline), TimeUnit.NANOSECONDS);
            in = r.body();
            if (r.statusCode() < 200 || r.statusCode() >= 300) throw new NexoraException(r.statusCode(), errorCode(in, deadline));
            InputStream stream = in;
            byte[] bytes = reader.submit(() -> stream.readNBytes(MAX_BODY + 1)).get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (bytes.length > MAX_BODY) throw new NexoraException(0, "response-too-large");
            return bytes.length == 0 ? mapper.createObjectNode() : mapper.readTree(bytes);
        } catch (TimeoutException e) {
            throw new NexoraException(0, "timeout");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof HttpTimeoutException) throw new NexoraException(0, "timeout");
            throw new NexoraException(0, "unreachable");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NexoraException(0, "interrupted");
        } catch (JacksonException e) {
            throw new NexoraException(0, "invalid-response");
        } finally {
            if (pending != null) pending.cancel(true);
            if (in != null) {
                try { in.close(); } catch (IOException ignored) { /* the connection is dropped anyway */ }
            }
        }
    }

    /**
     * Function: errorCode
     * Takes {@code error.code} from an error body and nothing else: no message, no other field. A code that is not UPPER_SNAKE, a body
     * that is not JSON, or any read failure gives the fixed {@code http}.
     */
    private String errorCode(InputStream in, long deadline) {
        try {
            byte[] bytes = reader.submit(() -> in.readNBytes(ERROR_BODY_MAX)).get(remaining(deadline), TimeUnit.NANOSECONDS);
            String code = mapper.readTree(bytes).path("error").path("code").asString("");
            return ERROR_CODE.matcher(code).matches() ? code : "http";
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return "http";
        }
    }

    private static long remaining(long deadline) { return Math.max(1, deadline - System.nanoTime()); }

    @PreDestroy
    void close() {
        reader.shutdownNow();
        http.close();
    }

    private static Instant instantOrNull(JsonNode n, String field) {
        String s = n.path(field).asString("");
        if (s.isBlank()) return null;
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
