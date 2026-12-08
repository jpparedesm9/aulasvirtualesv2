package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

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
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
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
 * Class: RealtimeKitClient
 * Minimal client of the Cloudflare RealtimeKit REST API (spec 2026-11-03 section 2): Bearer with the API token, no redirects, time and
 * response-size limits. Errors are reduced to {@link RealtimeKitException} without body or secrets (only the validation {@code field:code});
 * this client writes no logs (the token and the inbox credentials travel in every request).
 */
@Component
public class RealtimeKitClient {

    /**
     * {@code recording_config.storage_config.type} for R2. The real API (verified on 2026-11-04 with the diagnostic script) only accepts
     * {@code aws|azure|digitalocean|gcs|sftp}: {@code cloudflare} gives 400 and {@code account_id} does not exist in that object. R2 speaks S3,
     * so {@code aws} is used with {@code region=auto} and {@code host} = the account's R2 endpoint. STILL TO VERIFY with a real recording that
     * {@code host} is used as the endpoint; if not, the recording stays in RealtimeKit's bucket for 7 days and the importer downloads it by URL.
     */
    public static final String STORAGE_TYPE = "aws";
    public static final String STORAGE_REGION = "auto";

    private static final int MAX_BODY = 256 * 1024;
    private static final int ERROR_BODY_MAX = 8 * 1024;
    private static final Pattern DETAIL_TOKEN = Pattern.compile("^[A-Za-z0-9_.\\[\\]-]{1,80}$");
    private static final Pattern ACCOUNT = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern UUID_FORM = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    /** {@code maxSeconds} already bounded by the caller (RealtimeKit accepts 60 to 86 400). */
    public record CreateMeeting(String title, int maxSeconds, String fileNamePrefix, String storagePath) { }

    public record AddParticipant(UUID meetingId, UUID userId, String name, String picture, String presetName, Instant expiresOn) { }

    /** State of a recording; everything except {@code id} and {@code status} may be missing until it is uploaded. */
    public record RecordingStatus(UUID id, String status, String outputFileName, Long fileSize, Integer durationSeconds, Instant startedTime,
                                  Instant stoppedTime, String downloadUrl, Instant downloadUrlExpiry) { }

    private final RealtimeKitProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final ExecutorService reader = Executors.newVirtualThreadPerTaskExecutor();

    public RealtimeKitClient(RealtimeKitProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    /**
     * Function: createMeeting
     * Creates the meeting and returns its id. It does NOT record on start: it records only when the host presses "record". With an inbox, the
     * files go to the inbox bucket; without one, no storage_config is sent and RealtimeKit keeps the recording itself.
     *
     * Parameters:
     * c - current settings.
     * m - meeting data.
     *
     * Returns:
     * the id of the new meeting.
     */
    public UUID createMeeting(RealtimeKitConfig c, CreateMeeting m) {
        ObjectNode body = mapper.createObjectNode();
        body.put("title", m.title());
        body.put("record_on_start", false);   // the host starts the recording from the room
        body.put("persist_chat", false);
        ObjectNode rec = body.putObject("recording_config");
        rec.put("file_name_prefix", m.fileNamePrefix());
        rec.put("max_seconds", m.maxSeconds());
        rec.putObject("video_config").put("codec", "H264");
        rec.putObject("audio_config").put("codec", "AAC").put("channel", "stereo");
        if (c.hasInbox()) {
            rec.putObject("storage_config").put("type", STORAGE_TYPE).put("access_key", c.inboxAccessKey()).put("secret", c.inboxSecretKey())
                    .put("bucket", c.inboxBucket()).put("path", m.storagePath()).put("region", STORAGE_REGION)
                    .put("host", c.accountId().toLowerCase(Locale.ROOT) + ".r2.cloudflarestorage.com");
        }
        rec.putObject("realtimekit_bucket_config").put("enabled", true);
        return uuidOf(send(c, "POST", "/meetings", body).path("data").path("id"));
    }

    /** Registers the participant and returns their client token. Registering the same user again is valid. */
    public String addParticipant(RealtimeKitConfig c, AddParticipant p) {
        ObjectNode body = mapper.createObjectNode();
        body.put("custom_participant_id", p.userId().toString());
        body.put("preset_name", p.presetName());
        body.put("name", p.name());
        if (p.picture() != null && !p.picture().isBlank()) body.put("picture", p.picture());
        body.putObject("token").put("expires_on", p.expiresOn().truncatedTo(ChronoUnit.SECONDS).toString());
        String token = send(c, "POST", "/meetings/" + p.meetingId() + "/participants", body).path("data").path("token").asString("");
        if (token.isBlank()) throw new RealtimeKitException(0, "invalid-response");
        return token;
    }

    /** State of a recording; 404 = empty. */
    public Optional<RecordingStatus> recording(RealtimeKitConfig c, UUID recordingId) {
        JsonNode d;
        try {
            d = send(c, "GET", "/recordings/" + recordingId, null).path("data");
        } catch (RealtimeKitException e) {
            if (e.status() == 404) return Optional.empty();
            throw e;
        }
        UUID id = d.path("id").isMissingNode() ? recordingId : uuidOf(d.path("id"));
        Integer duration = d.hasNonNull("recording_duration") ? Integer.valueOf(d.path("recording_duration").asInt()) : null;
        Long size = d.hasNonNull("file_size") ? Long.valueOf(d.path("file_size").asLong()) : null;
        return Optional.of(new RecordingStatus(id, d.path("status").asString(""), textOrNull(d, "output_file_name"), size, duration,
                instantOrNull(d, "started_time"), instantOrNull(d, "stopped_time"), textOrNull(d, "download_url"),
                instantOrNull(d, "download_url_expiry")));
    }

    /** "Probar conexión": the account, app and token exist and are authorized (200 on {@code GET .../presets}). Any failure = false. */
    public boolean probe(RealtimeKitConfig c) {
        try {
            send(c, "GET", "/presets", null);
            return true;
        } catch (RealtimeKitException e) {
            return false;
        }
    }

    private JsonNode send(RealtimeKitConfig c, String method, String path, Object body) {
        // account and app go in the path: only their real shape, never a value that could alter the URL
        if (!ACCOUNT.matcher(c.accountId()).matches() || !UUID_FORM.matcher(c.appId()).matches()) throw new RealtimeKitException(0, "bad-config");
        URI uri = URI.create(props.apiBaseUrl().replaceAll("/+$", "") + "/accounts/" + c.accountId() + "/realtime/kit/" + c.appId() + path);
        long deadline = System.nanoTime() + props.requestTimeout().toNanos();
        HttpRequest.Builder b;
        try {
            b = HttpRequest.newBuilder(uri).timeout(props.requestTimeout())
                    .header("Authorization", "Bearer " + c.apiToken()).header("Accept", "application/json");
        } catch (IllegalArgumentException e) {
            // token with control characters or invalid for an HTTP header: fixed reason, never the token
            throw new RealtimeKitException(0, "bad-config");
        }
        CompletableFuture<HttpResponse<InputStream>> pending = null;
        InputStream in = null;
        try {
            if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
            else b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
            pending = http.sendAsync(b.build(), HttpResponse.BodyHandlers.ofInputStream());
            // HttpRequest.timeout only covers up to the headers: the total deadline (headers + body) is enforced here
            HttpResponse<InputStream> r = pending.get(remaining(deadline), TimeUnit.NANOSECONDS);
            in = r.body();
            if (r.statusCode() < 200 || r.statusCode() >= 300) throw new RealtimeKitException(r.statusCode(), "http", errorDetail(in, deadline));
            InputStream stream = in;
            byte[] bytes = reader.submit(() -> stream.readNBytes(MAX_BODY + 1)).get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (bytes.length > MAX_BODY) throw new RealtimeKitException(0, "response-too-large");
            JsonNode n = bytes.length == 0 ? mapper.createObjectNode() : mapper.readTree(bytes);
            if (n.path("success").isBoolean() && !n.path("success").asBoolean()) throw new RealtimeKitException(r.statusCode(), "rejected");
            return n;
        } catch (TimeoutException e) {
            throw new RealtimeKitException(0, "timeout");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof HttpTimeoutException) throw new RealtimeKitException(0, "timeout");
            throw new RealtimeKitException(0, "unreachable");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RealtimeKitException(0, "interrupted");
        } catch (JacksonException e) {
            throw new RealtimeKitException(0, "invalid-response");
        } finally {
            if (pending != null) pending.cancel(true);
            if (in != null) {
                try { in.close(); } catch (IOException ignored) { /* the connection is discarded anyway */ }
            }
        }
    }

    /**
     * From an API error (e.g. a 400 validation error) it keeps only the {@code field:code} of each detail, with a bounded alphabet and
     * length: no messages or values, which could repeat what was sent (inbox keys). Any failure while reading = empty.
     */
    private String errorDetail(InputStream in, long deadline) {
        try {
            byte[] bytes = reader.submit(() -> in.readNBytes(ERROR_BODY_MAX)).get(remaining(deadline), TimeUnit.NANOSECONDS);
            JsonNode details = mapper.readTree(bytes).path("error").path("details");
            if (!details.isArray()) return "";
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (JsonNode d : details) {
                String field = d.path("field").asString(""), code = d.path("code").asString("");
                if (!DETAIL_TOKEN.matcher(field).matches() || !DETAIL_TOKEN.matcher(code).matches()) continue;
                if (n++ > 0) sb.append(", ");
                sb.append(field).append(':').append(code);
                if (n == 5) break;
            }
            return sb.toString();
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return "";
        }
    }

    private static long remaining(long deadline) { return Math.max(1, deadline - System.nanoTime()); }

    @PreDestroy
    void close() {
        reader.shutdownNow();
        http.close();
    }

    private static UUID uuidOf(JsonNode n) {
        String s = n.asString("");
        if (!UUID_FORM.matcher(s).matches()) throw new RealtimeKitException(0, "invalid-response");
        return UUID.fromString(s);
    }

    private static String textOrNull(JsonNode n, String field) {
        String s = n.path(field).asString("");
        return s.isBlank() ? null : s;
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
