package cloud.aulasvirtuales.lms.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Simulated own video service (VIDEO_SERVICE) on a local HttpServer (one per JVM), modeled on {@link FakeBunny}.
 * AbstractIntegrationTest does not wire it: the tests point it with {@link VideoServiceTestSettings#configure}. It validates
 * {@code Authorization: Bearer API_KEY}, the strict body of {@code POST /v1/videos} (unknown field → 400) and the
 * {@code contentType} in lowercase. The state is global to the JVM: consumers call {@link #reset()} in their {@code @BeforeEach}.
 * {@link #failWith} and {@link #rejectAnalysis} are evaluated BEFORE checking the key. The paths of {@code failWith}/{@code count}
 * are exact unless they end in {@code *} (prefix); the query ({@code ?deleteFiles=true}) is not part of the path.
 * The fake's «presigned» URLs ({@code /bucket/{id}}, {@code /artifacts/...}) do not require Authorization, like the real ones.
 */
public final class FakeVideoService {
    public static final String API_KEY = "vp_test_key_fake_AAAAAAAAAAAAAAAAAAAAAAAA";
    public static final String PROJECT_ID = "prj_01J9ZX4Y7Q8R2K5M3N6P0T1V2W";
    public static final String PLAYBACK_SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    public static final String WEBHOOK_SECRET = "whsec_test_fake_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    /** Video of the service. Mutable fields only under the fake's lock; tests read through {@link #video}. */
    public static final class Video {
        public final String id;
        public final String externalId;
        public final String collection;
        public final String title;
        public final String filename;
        public final long sizeBytes;
        public final String contentType;
        public final JsonNode createBody;
        public volatile String status = "awaiting_upload";
        public volatile Double durationSec;
        public volatile Long bytes;
        public volatile String errorCode;
        public volatile boolean uploaded;
        public volatile String uploadedContentType;
        public volatile long uploadedBytes;
        public volatile String analysisStatus;   // null = no analysis
        public volatile Integer analysisArev;
        public volatile String analysisErrorCode;
        public volatile String knowledge;
        public volatile String chunks;
        public volatile String markdown;
        public volatile List<String> subtitleLanguages;   // null = the gateway does not report subtitles
        public volatile boolean storyboard;

        Video(String id, JsonNode body) {
            JsonNode up = body.path("source").path("upload");
            this.id = id;
            this.externalId = body.path("externalId").asString("");
            this.collection = body.path("collection").asString("");
            this.title = body.path("title").asString("");
            this.filename = up.path("filename").asString("");
            this.sizeBytes = up.path("sizeBytes").asLong(0);
            this.contentType = up.path("contentType").asString("");
            this.createBody = body;
            if (body.path("analysis").path("enabled").asBoolean(false)) {
                this.analysisStatus = "queued";
                this.analysisArev = 1;
            }
        }
    }

    /** A document of the service. Mutable fields change under the fake's lock; tests read through {@link #document}. */
    public static final class FakeDocument {
        public final String id;
        public final JsonNode createBody;
        public volatile String status = "awaiting_upload";
        public volatile byte[] uploaded;
        public volatile Map<String, String> uploadHeaders = Map.of();
        public volatile boolean deleted;
        public volatile boolean filesDeleted;
        public volatile Integer pages;
        public volatile String errorCode;
        public volatile String errorMessage;
        public volatile String json;
        public volatile String markdown;
        public volatile List<String> imageNames = List.of();
        public volatile List<byte[]> imageBytes = List.of();

        FakeDocument(String id, JsonNode createBody) {
            this.id = id;
            this.createBody = createBody;
        }
    }

    public record Request(String method, String path, String query, String authorization, String body, String userAgent) { }
    /** {@code rawBody} null → the contract's error body with {@code code}; otherwise, that body as is (e.g. a 2xx with broken JSON). */
    private record Failure(int status, String code, String rawBody) {
        Failure(int status, String code) { this(status, code, null); }
    }

    private static final Pattern VIDEOS = Pattern.compile("^/v1/videos$");
    private static final Pattern VIDEO = Pattern.compile("^/v1/videos/([^/]+)$");
    private static final Pattern UPLOAD_ACTION = Pattern.compile("^/v1/videos/([^/]+)/upload/(complete|renew)$");
    private static final Pattern ANALYSIS = Pattern.compile("^/v1/videos/([^/]+)/analysis$");
    private static final Pattern BUCKET = Pattern.compile("^/bucket/([^/]+)$");
    private static final Pattern ARTIFACT = Pattern.compile("^/artifacts/([^/]+)/(knowledge\\.json|chunks\\.jsonl|knowledge\\.md)$");
    private static final Set<String> TOP_FIELDS = Set.of("externalId", "collection", "title", "source", "retainOriginal", "autoProcess",
            "uploadTtlSec", "durationSec", "metadata", "analysis");
    private static final Set<String> UPLOAD_FIELDS = Set.of("filename", "sizeBytes", "contentType", "profile");
    private static final Pattern EXTERNAL_ID = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");
    private static final Pattern CONTENT_TYPE = Pattern.compile("^video/[a-z0-9.+-]+$");
    private static final String CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final Pattern DOCUMENTS = Pattern.compile("^/v1/documents$");
    private static final Pattern DOCUMENT = Pattern.compile("^/v1/documents/([^/]+)$");
    private static final Pattern DOCUMENT_COMPLETE = Pattern.compile("^/v1/documents/([^/]+)/upload/complete$");
    private static final Pattern DOCUMENT_ARTIFACTS = Pattern.compile("^/v1/documents/([^/]+)/runs/1/artifacts$");
    private static final Pattern DOCUMENT_FILE = Pattern.compile("^/doc-artifacts/([^/]+)/(json|md|\\d+)$");
    private static final Pattern DOCUMENT_PUT = Pattern.compile("^/upload/([^/]+)$");
    private static final FakeVideoService INSTANCE = new FakeVideoService();

    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Video> videos = new ConcurrentHashMap<>();
    private final Map<String, FakeDocument> documents = new ConcurrentHashMap<>();
    private volatile String uploadOrigin;
    private final Map<String, Failure> failures = new ConcurrentHashMap<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile List<String> origins = List.of();
    private volatile List<String> profiles = List.of("r2-test");
    private volatile Failure analysisRejection;
    private volatile Failure analysisRequestRejection;
    private volatile String acceptedStatus = "queued";
    private volatile Runnable afterCreate;
    private volatile long artifactDelayMs;

    private FakeVideoService() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    /** Project and services of one extra API key (see {@link #keyScope}). */
    private record Scope(String projectId, List<String> services) { }

    private final Map<String, Scope> scopes = new ConcurrentHashMap<>();
    private volatile String webhookSecret = WEBHOOK_SECRET;
    private volatile String projectId = PROJECT_ID;
    private volatile String playbackSecret = PLAYBACK_SECRET;
    private volatile String secretsVersion = "a".repeat(64);
    private volatile String webhookUrl;
    private volatile boolean rejectWebhookUrl;

    /** The key now belongs to another project. */
    public void setProjectId(String id) { projectId = id; }

    /** Like a rotation in the console: new playback secret and new fingerprint. */
    public void rotatePlayback(String secret) {
        playbackSecret = secret;
        secretsVersion = "b".repeat(64);
    }

    public void rejectWebhookUrl() { rejectWebhookUrl = true; }

    /**
     * Function: keyScope
     *
     * Registers (or redefines) an API key with its own project and services: {@code GET /v1/integration} and
     * {@code POST /v1/integration/connect} answer according to the {@code Authorization} header, with {@code services} and with
     * {@code playback: null} when {@code video} is missing.
     *
     * Parameters:
     *
     *    apiKey    - Bearer key.
     *    projectId - Project of that key.
     *    services  - Services of that key.
     */
    public void keyScope(String apiKey, String projectId, List<String> services) {
        scopes.put(apiKey, new Scope(projectId, List.copyOf(services)));
    }

    /** As a webhook secret rotation in the console: new secret and new fingerprint. */
    public void rotateWebhookSecret(String secret) {
        webhookSecret = secret;
        secretsVersion = "c".repeat(64);
    }

    public String webhookUrl() { return webhookUrl; }

    /** Another installation with the same key registers its URL. */
    public void setWebhookUrl(String url) { webhookUrl = url; }

    public static FakeVideoService get() { return INSTANCE; }

    public Optional<FakeDocument> document(String id) { return Optional.ofNullable(documents.get(id)); }

    /** All the documents created since the last {@link #reset()}, deleted ones included. */
    public List<FakeDocument> documents() { return new ArrayList<>(documents.values()); }

    private volatile Runnable documentArtifactHook;

    /**
     * Function: setDocument
     *
     * Sets the state and output of a document. {@code images} is name (as in the artifact list) to bytes; its path is
     * {@code vp-docs/<id>/r1/<name>}.
     */
    public synchronized void setDocument(String id, String status, int pages, String json, String md, Map<String, byte[]> images) {
        FakeDocument d = documents.get(id);
        d.status = status;
        d.pages = pages;
        d.json = json;
        d.markdown = md;
        d.imageNames = List.copyOf(images.keySet());
        d.imageBytes = d.imageNames.stream().map(images::get).toList();
    }

    /** The run of the document failed with that error. */
    public synchronized void failDocument(String id, String code, String message) {
        FakeDocument d = documents.get(id);
        d.status = "failed";
        d.errorCode = code;
        d.errorMessage = message;
    }

    public boolean documentDeleted(String id) { return documents.get(id).deleted; }

    /** Runs once, before serving the next document artifact: something that happens while it is being downloaded. */
    public void onNextDocumentArtifact(Runnable hook) { documentArtifactHook = hook; }

    /** Origin the upload URLs are signed with; {@code null} means the API's own. */
    public void uploadOrigin(String origin) { uploadOrigin = origin; }

    /** Bodies of every {@code POST /v1/documents}, oldest first. */
    public List<JsonNode> documentCreateBodies() {
        return requests.stream().filter(r -> r.method().equals("POST") && r.path().equals("/v1/documents"))
                .map(r -> json.readTree(r.body())).toList();
    }

    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    public synchronized void reset() {
        videos.clear();
        documents.clear();
        uploadOrigin = null;
        documentArtifactHook = null;
        artifactOrigin = null;
        failures.clear();
        requests.clear();
        origins = List.of();
        profiles = List.of("r2-test");
        projectId = PROJECT_ID;
        playbackSecret = PLAYBACK_SECRET;
        secretsVersion = "a".repeat(64);
        webhookUrl = null;
        rejectWebhookUrl = false;
        scopes.clear();
        webhookSecret = WEBHOOK_SECRET;
        analysisRejection = null;
        analysisRequestRejection = null;
        acceptedStatus = "queued";
        afterCreate = null;
        artifactDelayMs = 0;
    }

    /** Runs (once) after creating a video and before answering the {@code POST /v1/videos}: simulates what happens while AV waits. */
    public void afterCreate(Runnable hook) { afterCreate = hook; }

    public Optional<Video> video(String id) { return Optional.ofNullable(videos.get(id)); }

    public int videoCount() { return videos.size(); }

    /** All the live videos of the fake, in any order. */
    public List<Video> videos() { return new ArrayList<>(videos.values()); }

    /**
     * Registers an already {@code ready} video without going through {@code POST /v1/videos} (tests that seed the {@code media_video} row by hand);
     * returns its {@code vid_…} id.
     */
    public synchronized String register(String externalId, String collection) {
        ObjectNode body = json.createObjectNode();
        body.put("externalId", externalId);
        body.put("collection", collection);
        body.put("title", "Vídeo");
        body.putObject("source").putObject("upload").put("filename", "clase.mp4").put("sizeBytes", 1000).put("contentType", "video/mp4");
        Video v = new Video("vid_" + ulid(), body);
        v.status = "ready";
        v.durationSec = 600.5;
        v.bytes = 2000L;
        v.uploaded = true;
        videos.put(v.id, v);
        return v.id;
    }

    /** Body of the last creation (to assert the exact body sent), if there was any. */
    public Optional<JsonNode> lastCreateBody() {
        return requests.reversed().stream().filter(r -> r.method().equals("POST") && r.path().equals("/v1/videos")).findFirst().map(r -> json.readTree(r.body()));
    }

    public List<Request> requests() { return List.copyOf(requests); }

    public List<String> origins() { return origins; }

    public void setOrigins(List<String> o) { origins = List.copyOf(o); }

    public void setProfiles(List<String> p) { profiles = List.copyOf(p); }

    /** METHOD requests to that path (exact, or prefix if it ends in «*»). */
    public long count(String method, String path) {
        return requests.stream().filter(r -> r.method().equals(method) && matches(path, r.path())).count();
    }

    /** Service state (awaiting_upload|created|processing|ready|failed|deleted) that GET will return. */
    public synchronized void setStatus(String id, String status, Double durationSec, Long bytes) {
        Video v = videos.get(id);
        if (v == null) return;
        v.status = status;
        v.durationSec = durationSec;
        v.bytes = bytes;
    }

    /** As if the browser had done the PUT to the bucket with {@code bytes} bytes (without going through HTTP). */
    public synchronized void simulateUpload(String id, long bytes) {
        Video v = videos.get(id);
        if (v == null) return;
        v.uploaded = true;
        v.uploadedBytes = bytes;
    }

    /** Successful PUT: the size declared on creation. */
    public void simulateUpload(String id) { video(id).ifPresent(v -> simulateUpload(id, v.sizeBytes)); }

    /** The video's {@code error} code (e.g. UPLOAD_EXPIRED) that GET will return. */
    public void setError(String id, String code) { video(id).ifPresent(v -> v.errorCode = code); }

    /** Analysis state (none|queued|running|ready|failed; null removes it) and its {@code arev}. */
    public synchronized void setAnalysis(String id, String status, Integer arev) {
        Video v = videos.get(id);
        if (v == null) return;
        v.analysisStatus = status;
        v.analysisArev = arev;
    }

    /** Subtitles (languages, as {@code transcript} tracks with placeholder URL) and storyboard that GET will return; {@code null} = old gateway. */
    public synchronized void setSubtitles(String id, List<String> languages, boolean storyboard) {
        Video v = videos.get(id);
        if (v == null) return;
        v.subtitleLanguages = languages == null ? null : List.copyOf(languages);
        v.storyboard = storyboard;
    }

    private volatile String artifactOrigin;

    /** Origin (scheme://host[:port]) the fake signs artifact URLs with; {@code null} = that of its own API (the SDK accepts it). */
    public void artifactOrigin(String origin) { this.artifactOrigin = origin; }

    /** Leaves the analysis {@code ready} with those artifacts, served at {@code /artifacts/{id}/…} (without Authorization). */
    public synchronized void setKnowledge(String id, int arev, String knowledgeJson, String chunksJsonl, String markdown) {
        Video v = videos.get(id);
        if (v == null) return;
        v.analysisStatus = "ready";
        v.analysisArev = arev;
        v.knowledge = knowledgeJson;
        v.chunks = chunksJsonl;
        v.markdown = markdown;
    }

    /** Answers {@code status} with {@code {"error":{"code"}}} to every METHOD request to that path (exact, or prefix with «*»). */
    public void failWith(String method, String path, int status, String code) { failures.put(method + " " + path, new Failure(status, code)); }

    /** Answers {@code status} with {@code rawBody} as is (without looking at the key) to METHOD on that path: e.g. a 200 with broken JSON. */
    public void respondRaw(String method, String path, int status, String rawBody) { failures.put(method + " " + path, new Failure(status, "", rawBody)); }

    /**
     * Answers 200 with a JSON {@code {"origins":["xxxx…"],"max":50}} of EXACTLY {@code totalBytes} bytes (ASCII) to METHOD on that path:
     * it serves to test the SDK's response cap with {@code GET /v1/allowed-origins}. The filler is {@code "SECRETBODY"} repeated, so that
     * a test can check that it does not leak into messages or logs.
     */
    public void respondOversizedJson(String method, String path, int totalBytes) {
        String head = "{\"origins\":[\"", tail = "\"],\"max\":50}";
        StringBuilder sb = new StringBuilder(totalBytes).append(head);
        int fill = totalBytes - head.length() - tail.length();
        for (int i = 0; i < fill; i++) sb.append("SECRETBODY".charAt(i % 10));
        respondRaw(method, path, 200, sb.append(tail).toString());
    }

    public void clearFailures() { failures.clear(); }

    /** Delays the response of each artifact ({@code /artifacts/...}) by {@code ms}; 0 = no delay. {@link #reset()} turns it off. */
    public void artifactDelay(long ms) { this.artifactDelayMs = ms; }

    /** {@code POST /v1/videos} with an {@code analysis} block is rejected with that error and nothing is created (e.g. 403 ANALYSIS_NOT_ENABLED). */
    public void rejectAnalysis(int status, String code) { analysisRejection = new Failure(status, code); }

    /** {@code POST /v1/videos/:id/analysis} (requesting the analysis of an already uploaded video) is rejected with that error without touching the analysis. */
    public void rejectAnalysisRequest(int status, String code) { analysisRequestRejection = new Failure(status, code); }

    /** The {@code status} returned by the 202 of the analysis request (by default «queued»; a value outside the contract tests the allow list). */
    public void acceptAnalysisWithStatus(String status) { acceptedStatus = status; }

    /** Webhook body {@code {event, [rev,] video}} with the current view of the video (the test alters it and signs it with {@link #sign}). */
    public String webhookBody(String id, String event) {
        Video v = videos.get(id);
        ObjectNode n = json.createObjectNode();
        n.put("event", event);
        if (event.equals("video.ready") || event.equals("video.failed") || event.equals("video.reprocess_failed")) n.put("rev", 1);
        if (event.startsWith("video.analysis_")) {
            n.put("arev", v == null || v.analysisArev == null ? 1 : v.analysisArev);
            ObjectNode a = n.putObject("analysis");
            a.put("id", "van_01J9ZX4Y7Q8R2K5M3N6P0T1V2W");
            a.put("status", event.equals("video.analysis_ready") ? "ready" : "failed");
        }
        n.set("video", v == null ? json.createObjectNode().put("id", id) : view(v));
        return json.writeValueAsString(n);
    }

    /** {@code X-Video-Signature}: {@code "sha256=" + hex(HMAC-SHA256(secret, ts + "." + body))}. The test's own implementation. */
    public static String sign(String secret, long ts, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "sha256=" + HexFormat.of().formatHex(mac.doFinal((ts + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean matches(String pattern, String path) {
        return pattern.endsWith("*") ? path.startsWith(pattern.substring(0, pattern.length() - 1)) : path.equals(pattern);
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            byte[] raw = ex.getRequestBody().readAllBytes();
            // the body of a PUT to the «bucket» is the video: it is not stored, only its size
            String body = path.startsWith("/bucket/") || path.startsWith("/upload/") ? "(" + raw.length + " bytes)"
                    : new String(raw, StandardCharsets.UTF_8);
            requests.add(new Request(method, path, ex.getRequestURI().getRawQuery(), auth, body, ex.getRequestHeaders().getFirst("User-Agent")));
            for (Map.Entry<String, Failure> f : failures.entrySet()) {
                String[] mp = f.getKey().split(" ", 2);
                if (mp[0].equals(method) && matches(mp[1], path)) {
                    if (f.getValue().rawBody() != null) reply(ex, f.getValue().status(), f.getValue().rawBody());
                    else error(ex, f.getValue().status(), f.getValue().code(), "fallo simulado");
                    return;
                }
            }
            Matcher m = BUCKET.matcher(path);
            if (m.matches() && method.equals("PUT")) {
                bucketPut(ex, m.group(1), raw.length);
                return;
            }
            m = DOCUMENT_FILE.matcher(path);
            if (m.matches() && method.equals("GET")) {
                documentFile(ex, m.group(1), m.group(2));
                return;
            }
            m = DOCUMENT_PUT.matcher(path);
            if (m.matches() && method.equals("PUT")) {
                documentPut(ex, m.group(1), raw);
                return;
            }
            m = ARTIFACT.matcher(path);
            if (m.matches() && method.equals("GET")) {
                artifact(ex, m.group(1), m.group(2));
                return;
            }
            if (path.equals("/delivery/assets/player.js") && (method.equals("GET") || method.equals("HEAD"))) {
                // the delivery is public (no Authorization): the player that «Probar conexión» checks with HEAD
                ex.getResponseHeaders().add("Content-Type", "text/javascript");
                ex.sendResponseHeaders(200, method.equals("HEAD") ? -1 : 0);
                if (method.equals("GET")) ex.getResponseBody().close();
                return;
            }
            String key = auth != null && auth.startsWith("Bearer ") ? auth.substring(7) : "";
            if (!API_KEY.equals(key) && !scopes.containsKey(key)) {
                error(ex, 401, "UNAUTHORIZED", "Unauthorized");
                return;
            }
            route(ex, method, path, ex.getRequestURI().getRawQuery(), body, scopes.get(key));
        } finally {
            ex.close();
        }
    }

    private synchronized void route(HttpExchange ex, String method, String path, String query, String body, Scope scope) throws IOException {
        if (VIDEOS.matcher(path).matches() && method.equals("POST")) {
            create(ex, body);
            return;
        }
        Matcher m = UPLOAD_ACTION.matcher(path);
        if (m.matches() && method.equals("POST")) {
            Video v = videos.get(m.group(1));
            if (v == null) error(ex, 404, "NOT_FOUND", "no existe");
            else if (m.group(2).equals("complete")) complete(ex, v);
            else renew(ex, v);
            return;
        }
        m = ANALYSIS.matcher(path);
        if (m.matches()) {
            Video v = videos.get(m.group(1));
            if (v == null) error(ex, 404, "NOT_FOUND", "no existe");
            else if (method.equals("GET")) analysis(ex, v, query);
            else if (method.equals("POST")) {
                if (analysisRequestRejection != null) {
                    error(ex, analysisRequestRejection.status(), analysisRequestRejection.code(), "petición de análisis rechazada");
                    return;
                }
                boolean reanalyze = !body.isBlank() && json.readTree(body).path("reanalyze").asBoolean(false);
                boolean active = "queued".equals(v.analysisStatus) || "running".equals(v.analysisStatus);
                if ("ready".equals(v.analysisStatus) && !reanalyze) {
                    error(ex, 409, "ANALYSIS_EXISTS", "ya hay un análisis");
                    return;
                }
                if (!active || v.analysisArev == null) {           // a queued or running analysis is returned as is (same arev)
                    v.analysisArev = v.analysisArev == null ? 1 : v.analysisArev + 1;
                }
                v.analysisStatus = "queued";
                reply(ex, 202, "{\"analysisId\":\"van_01J9ZX4Y7Q8R2K5M3N6P0T1V2W\",\"arev\":" + v.analysisArev + ",\"status\":" + (acceptedStatus == null ? "null" : "\"" + acceptedStatus + "\"") + "}");
            } else error(ex, 404, "NOT_FOUND", "ruta desconocida");
            return;
        }
        m = VIDEO.matcher(path);
        if (m.matches()) {
            Video v = videos.get(m.group(1));
            if (v == null) error(ex, 404, "NOT_FOUND", "no existe");
            else if (method.equals("GET")) reply(ex, 200, json.writeValueAsString(view(v)));
            else if (method.equals("DELETE")) {
                videos.remove(v.id);
                reply(ex, 200, "{\"deleted\":true,\"filesDeleted\":" + (query != null && query.contains("deleteFiles=true")) + "}");
            } else error(ex, 404, "NOT_FOUND", "ruta desconocida");
            return;
        }
        if (DOCUMENTS.matcher(path).matches() && method.equals("POST")) {
            createDocument(ex, json.readTree(body));
            return;
        }
        m = DOCUMENT_COMPLETE.matcher(path);
        if (m.matches() && method.equals("POST")) {
            FakeDocument d = live(m.group(1));
            if (d == null) error(ex, 404, "DOCUMENT_NOT_FOUND", "no existe");
            else if (d.uploaded == null) error(ex, 409, "UPLOAD_NOT_FOUND", "el objeto aún no está en el bucket");
            else {
                if (d.status.equals("awaiting_upload")) d.status = "processing";
                reply(ex, 200, json.writeValueAsString(documentView(d)));
            }
            return;
        }
        m = DOCUMENT_ARTIFACTS.matcher(path);
        if (m.matches() && method.equals("GET")) {
            FakeDocument d = live(m.group(1));
            if (d == null) error(ex, 404, "DOCUMENT_NOT_FOUND", "no existe");
            else if (!d.status.equals("ready")) error(ex, 409, "RUN_NOT_READY", "la ejecución no está lista");
            else reply(ex, 200, json.writeValueAsString(artifactList(d, query != null && query.contains("include=images"))));
            return;
        }
        m = DOCUMENT.matcher(path);
        if (m.matches()) {
            FakeDocument d = live(m.group(1));
            if (d == null) error(ex, 404, "DOCUMENT_NOT_FOUND", "no existe");
            else if (method.equals("GET")) reply(ex, 200, json.writeValueAsString(documentView(d)));
            else if (method.equals("DELETE")) {
                d.deleted = true;
                d.filesDeleted = query != null && query.contains("deleteFiles=true");
                ObjectNode out = json.createObjectNode().put("deleted", true).put("filesDeleted", 3);
                out.set("document", documentView(d).put("status", "deleted"));
                reply(ex, 200, json.writeValueAsString(out));
            } else error(ex, 404, "NOT_FOUND", "ruta desconocida");
            return;
        }
        if (path.equals("/v1/integration") && method.equals("GET")) {
            Map<String, Object> webhook = new java.util.HashMap<>();
            webhook.put("url", webhookUrl);
            webhook.put("hasSecret", true);
            reply(ex, 200, integration(scope, webhook, Map.of("hasPlaybackSecret", true)));
            return;
        }
        if (path.equals("/v1/integration/connect") && method.equals("POST")) {
            JsonNode n = json.readTree(body);
            if (n.has("webhookUrl")) {
                if (rejectWebhookUrl) {
                    error(ex, 400, "VALIDATION_ERROR", "url no válida");
                    return;
                }
                webhookUrl = n.path("webhookUrl").asString("");
            }
            Map<String, Object> webhook = new java.util.HashMap<>();
            webhook.put("url", webhookUrl);
            webhook.put("secret", webhookSecret);
            reply(ex, 200, integration(scope, webhook, Map.of("secret", playbackSecret)));
            return;
        }
        if (path.equals("/v1/allowed-origins")) {
            if (method.equals("GET")) {
                reply(ex, 200, json.writeValueAsString(Map.of("origins", origins, "max", 50)));
                return;
            }
            if (method.equals("PUT")) {
                JsonNode n = json.readTree(body);
                List<String> list = new ArrayList<>();
                for (JsonNode o : n.path("origins")) list.add(o.asString(""));
                if (list.size() > 50 || n.size() != 1) {
                    error(ex, 400, "VALIDATION_ERROR", "lista no válida");
                    return;
                }
                origins = List.copyOf(list);
                reply(ex, 200, json.writeValueAsString(Map.of("origins", origins, "max", 50)));
                return;
            }
        }
        if (path.equals("/v1/storage-profiles") && method.equals("GET")) {
            List<Map<String, String>> list = profiles.stream().map(p -> Map.of("name", p)).toList();
            reply(ex, 200, json.writeValueAsString(Map.of("profiles", list)));
            return;
        }
        error(ex, 404, "NOT_FOUND", "ruta desconocida");
    }

    private FakeDocument live(String id) {
        FakeDocument d = documents.get(id);
        return d == null || d.deleted ? null : d;
    }

    private void createDocument(HttpExchange ex, JsonNode n) throws IOException {
        JsonNode up = n.path("source").path("upload");
        if (up.path("filename").asString("").isEmpty() || up.path("sizeBytes").asLong(0) < 1
                || up.path("contentType").asString("").isEmpty()) {
            error(ex, 400, "VALIDATION_ERROR", "source.upload no válido");
            return;
        }
        FakeDocument d = new FakeDocument("doc_" + ulid(), n);
        documents.put(d.id, d);
        ObjectNode out = json.createObjectNode();
        out.put("id", d.id).put("status", d.status).put("statusUrl", "/v1/documents/" + d.id);
        ObjectNode u = out.putObject("upload");
        u.put("protocol", "s3-put").put("method", "PUT");
        u.put("url", (uploadOrigin != null ? uploadOrigin : baseUrl()) + "/upload/" + d.id + "?X-Amz-Signature=SECRETSIG");
        u.putObject("headers").put("content-type", up.path("contentType").asString()).put("x-amz-meta-fake", "signed-header");
        u.put("expiresAt", Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString());
        u.put("maxBytes", up.path("sizeBytes").asLong());
        u.put("completeUrl", "/v1/documents/" + d.id + "/upload/complete");
        u.put("renewUrl", "/v1/documents/" + d.id + "/upload/renew");
        reply(ex, 201, json.writeValueAsString(out));
    }

    private void documentPut(HttpExchange ex, String id, byte[] raw) throws IOException {
        FakeDocument d = live(id);
        if (d == null) {
            error(ex, 404, "NOT_FOUND", "no existe");
            return;
        }
        Map<String, String> headers = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        ex.getRequestHeaders().forEach((k, v) -> headers.put(k, String.join(",", v)));
        d.uploadHeaders = headers;
        d.uploaded = raw;
        ex.sendResponseHeaders(200, -1);
    }

    private ObjectNode artifactList(FakeDocument d, boolean withImages) {
        ObjectNode out = json.createObjectNode().put("run", 1);
        var files = out.putArray("files");
        String base = baseUrl() + "/doc-artifacts/" + d.id + "/";
        String signature = "?X-Amz-Signature=FAKESIG";
        String expires = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString();
        String root = "vp-docs/" + d.id + "/r1/";
        if (d.json != null) {
            files.addObject().put("name", "document.json").put("key", root + "document.json").put("url", base + "json" + signature)
                    .put("expiresAt", expires);
        }
        if (d.markdown != null) {
            files.addObject().put("name", "document.md").put("key", root + "document.md").put("url", base + "md" + signature)
                    .put("expiresAt", expires);
        }
        if (withImages) {
            var images = out.putArray("images");
            for (int i = 0; i < d.imageNames.size(); i++) {
                String name = d.imageNames.get(i);
                images.addObject().put("name", name).put("key", root + name).put("path", root + name).put("url", base + i + signature)
                        .put("expiresAt", expires);
            }
        }
        return out;
    }

    private void documentFile(HttpExchange ex, String id, String file) throws IOException {
        Runnable hook = documentArtifactHook;
        documentArtifactHook = null;
        if (hook != null) hook.run();
        FakeDocument d = documents.get(id);
        byte[] content = d == null ? null : switch (file) {
            case "json" -> d.json.getBytes(StandardCharsets.UTF_8);
            case "md" -> d.markdown.getBytes(StandardCharsets.UTF_8);
            default -> d.imageBytes.get(Integer.parseInt(file));
        };
        if (content == null) {
            error(ex, 404, "NOT_FOUND", "sin artefacto");
            return;
        }
        ex.sendResponseHeaders(200, content.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(content);
        } catch (IOException ignored) {
            // the client stopped reading: over its cap
        }
    }

    private ObjectNode documentView(FakeDocument d) {
        JsonNode up = d.createBody.path("source").path("upload");
        ObjectNode n = json.createObjectNode();
        n.put("id", d.id);
        n.put("externalId", d.createBody.path("externalId").asString(""));
        n.put("name", up.path("filename").asString(""));
        n.put("format", "pdf");
        n.put("bytes", up.path("sizeBytes").asLong());
        if (d.pages != null && d.status.equals("ready")) n.put("pages", d.pages);
        else n.putNull("pages");
        n.put("status", d.status);
        if (d.status.equals("ready")) n.put("currentRun", 1);
        else n.putNull("currentRun");
        if (d.status.equals("processing")) n.put("pendingRun", 1);
        else n.putNull("pendingRun");
        if (d.status.equals("ready")) {
            ObjectNode run = n.putObject("run").put("n", 1).put("state", "ready");
            run.putNull("error");
            ObjectNode stats = run.putObject("stats").put("pages", d.pages).put("scannedPages", 1).put("format", "pdf")
                    .put("engine", "fake").put("bytesOut", 10).put("cpuSeconds", 1.0);
            stats.putArray("warnings").add("OCR_SKIPPED: pages 1");
        } else if (d.status.equals("failed")) {
            ObjectNode run = n.putObject("run").put("n", 1).put("state", "failed");
            run.putObject("error").put("code", d.errorCode).put("message", d.errorMessage).put("retryable", false);
            run.putNull("stats");
        } else {
            n.putNull("run");
        }
        n.putNull("error");
        n.put("createdAt", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        n.putNull("readyAt");
        n.putNull("metadata");
        n.put("expiresInDays", d.createBody.path("expiresInDays").asInt());
        n.putNull("expiresAt");
        return n;
    }

    private String integration(Scope scope, Map<String, Object> webhook, Map<String, Object> playback) {
        Map<String, Object> out = new java.util.HashMap<>();
        out.put("projectId", scope == null ? projectId : scope.projectId());
        out.put("deliveryBaseUrl", baseUrl() + "/delivery");
        out.put("webhook", webhook);
        out.put("playback", scope == null || scope.services().contains("video") ? playback : null);
        out.put("secretsVersion", secretsVersion);
        if (scope != null) out.put("services", scope.services());
        return json.writeValueAsString(out);
    }

    private void create(HttpExchange ex, String body) throws IOException {
        JsonNode n;
        try {
            n = json.readTree(body);
        } catch (RuntimeException e) {
            error(ex, 400, "VALIDATION_ERROR", "JSON no válido");
            return;
        }
        String problem = validate(n);
        if (problem != null) {
            error(ex, 400, "VALIDATION_ERROR", problem);
            return;
        }
        if (n.has("analysis") && analysisRejection != null) {
            error(ex, analysisRejection.status(), analysisRejection.code(), "análisis rechazado");
            return;
        }
        for (Video old : videos.values()) {
            if (!old.externalId.equals(n.path("externalId").asString())) continue;
            if (old.createBody.path("source").equals(n.path("source")) && old.collection.equals(n.path("collection").asString())) {
                // replay: same view and new upload block; if the upload already advanced (17.6) there is no upload block
                reply(ex, 200, json.writeValueAsString(old.status.equals("awaiting_upload") ? withUpload(view(old), old) : view(old)));
            } else {
                error(ex, 409, "EXTERNAL_ID_CONFLICT", "externalId ya usado con otra fuente");
            }
            return;
        }
        Video v = new Video("vid_" + ulid(), n);
        videos.put(v.id, v);
        Runnable hook = afterCreate;
        afterCreate = null;
        if (hook != null) hook.run();
        ObjectNode out = json.createObjectNode();
        out.put("id", v.id);
        out.put("status", v.status);
        out.put("statusUrl", "/v1/videos/" + v.id);
        out.set("upload", uploadBlock(v));
        reply(ex, 201, json.writeValueAsString(out));
    }

    private static String validate(JsonNode n) {
        if (!n.isObject()) return "cuerpo no válido";
        for (String f : n.propertyNames()) if (!TOP_FIELDS.contains(f)) return "campo desconocido: " + f;
        if (!EXTERNAL_ID.matcher(n.path("externalId").asString("")).matches()) return "externalId no válido";
        if (n.path("collection").asString("").isEmpty()) return "collection obligatoria";
        String title = n.path("title").asString("");
        if (title.isEmpty() || title.length() > 200) return "title no válido";
        JsonNode up = n.path("source").path("upload");
        if (!up.isObject() || n.path("source").size() != 1) return "source.upload obligatorio";
        for (String f : up.propertyNames()) if (!UPLOAD_FIELDS.contains(f)) return "campo desconocido: source.upload." + f;
        String filename = up.path("filename").asString("");
        if (filename.isEmpty() || filename.length() > 255 || filename.matches(".*[/\\\\\\p{Cc}\\p{Cf}\\u2028\\u2029].*")) return "filename no válido";
        if (!up.path("sizeBytes").isIntegralNumber() || up.path("sizeBytes").asLong() < 1) return "sizeBytes no válido";
        if (!CONTENT_TYPE.matcher(up.path("contentType").asString("")).matches()) return "contentType no válido";
        if (n.has("durationSec") && !(n.path("durationSec").isNumber() && n.path("durationSec").asDouble() > 0)) return "durationSec no válido";
        return null;
    }

    private ObjectNode uploadBlock(Video v) {
        ObjectNode u = json.createObjectNode();
        u.put("protocol", "s3-put");
        u.put("method", "PUT");
        u.put("url", baseUrl() + "/bucket/" + v.id);
        u.putObject("headers").put("content-type", v.contentType);
        u.put("expiresAt", Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString());
        u.put("maxBytes", v.sizeBytes);
        u.put("completeUrl", "/v1/videos/" + v.id + "/upload/complete");
        u.put("renewUrl", "/v1/videos/" + v.id + "/upload/renew");
        return u;
    }

    private ObjectNode withUpload(ObjectNode view, Video v) {
        view.set("upload", uploadBlock(v));
        return view;
    }

    private void complete(HttpExchange ex, Video v) throws IOException {
        switch (v.status) {
            case "awaiting_upload" -> {
                if (!v.uploaded) {
                    error(ex, 409, "UPLOAD_NOT_FOUND", "el objeto aún no está en el bucket");
                    return;
                }
                if (v.uploadedBytes != v.sizeBytes) {
                    v.status = "failed";
                    v.errorCode = "UPLOAD_SIZE_MISMATCH";
                    v.uploaded = false;
                    error(ex, 422, "UPLOAD_SIZE_MISMATCH", "el tamaño subido no coincide con el declarado");
                    return;
                }
                v.status = "processing";
                reply(ex, 202, "{\"id\":\"" + v.id + "\",\"status\":\"processing\",\"statusUrl\":\"/v1/videos/" + v.id + "\"}");
            }
            case "processing", "ready" -> reply(ex, 200, json.writeValueAsString(view(v)));
            default -> error(ex, 409, "UPLOAD_NOT_PENDING", "el vídeo no tiene una subida pendiente");
        }
    }

    private void renew(HttpExchange ex, Video v) throws IOException {
        if (!v.status.equals("awaiting_upload")) {
            error(ex, 409, "UPLOAD_NOT_PENDING", "el vídeo no tiene una subida pendiente");
            return;
        }
        ObjectNode out = json.createObjectNode();
        out.set("upload", uploadBlock(v));
        reply(ex, 200, json.writeValueAsString(out));
    }

    private void analysis(HttpExchange ex, Video v, String query) throws IOException {
        Integer wanted = null;
        if (query != null && query.startsWith("arev=")) wanted = Integer.valueOf(query.substring(5));
        if (v.analysisStatus == null || v.analysisArev == null || (wanted != null && !wanted.equals(v.analysisArev))) {
            error(ex, 404, "NOT_FOUND", "sin análisis");
            return;
        }
        if (!v.analysisStatus.equals("ready")) {
            ObjectNode n = json.createObjectNode();
            n.putObject("error").put("code", "ANALYSIS_NOT_READY").put("message", "el análisis no está listo");
            n.set("analysis", analysisView(v));
            reply(ex, 409, json.writeValueAsString(n));
            return;
        }
        ObjectNode n = analysisView(v);
        n.put("id", "van_01J9ZX4Y7Q8R2K5M3N6P0T1V2W");
        n.put("language", "es");
        n.put("outputLanguage", "es");
        ObjectNode art = n.putObject("artifacts");
        String base = (artifactOrigin != null ? artifactOrigin : baseUrl()) + "/artifacts/" + v.id + "/";
        if (v.knowledge != null) art.put("knowledge", base + "knowledge.json?X-Amz-Signature=FAKESIG");
        if (v.chunks != null) art.put("chunks", base + "chunks.jsonl?X-Amz-Signature=FAKESIG");
        if (v.markdown != null) art.put("markdown", base + "knowledge.md?X-Amz-Signature=FAKESIG");
        reply(ex, 200, json.writeValueAsString(n));
    }

    private ObjectNode analysisView(Video v) {
        ObjectNode a = json.createObjectNode();
        a.put("status", v.analysisStatus);
        a.put("stage", v.analysisStatus.equals("ready") ? "publish" : "transcribe");
        a.put("arev", v.analysisArev == null ? 1 : v.analysisArev);
        if (v.analysisStatus.equals("ready")) a.put("readyAt", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        else a.putNull("readyAt");
        if (v.analysisErrorCode != null) a.putObject("error").put("code", v.analysisErrorCode);
        else a.putNull("error");
        return a;
    }

    private void bucketPut(HttpExchange ex, String id, int length) throws IOException {
        Video v = videos.get(id);
        if (v == null) {
            error(ex, 404, "NOT_FOUND", "no existe");
            return;
        }
        v.uploaded = true;
        v.uploadedContentType = ex.getRequestHeaders().getFirst("Content-Type");
        v.uploadedBytes = length;
        ex.getResponseHeaders().add("ETag", "\"fake\"");
        ex.sendResponseHeaders(200, -1);
    }

    private void artifact(HttpExchange ex, String id, String file) throws IOException {
        long delay = artifactDelayMs;
        if (delay > 0) {
            try { Thread.sleep(delay); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        }
        Video v = videos.get(id);
        String content = v == null ? null : switch (file) {
            case "knowledge.json" -> v.knowledge;
            case "chunks.jsonl" -> v.chunks;
            default -> v.markdown;
        };
        if (content == null) error(ex, 404, "NOT_FOUND", "sin artefacto");
        else reply(ex, 200, content);
    }

    private ObjectNode view(Video v) {
        ObjectNode n = json.createObjectNode();
        n.put("id", v.id);
        n.put("status", v.status);
        n.put("reprocessing", false);
        n.put("externalId", v.externalId);
        n.put("collection", v.collection);
        n.put("title", v.title);
        if (v.durationSec != null) n.put("durationSec", v.durationSec);
        else n.putNull("durationSec");
        if (v.bytes != null) n.put("bytes", v.bytes);
        else n.putNull("bytes");
        if (v.errorCode != null) n.putObject("error").put("code", v.errorCode).put("message", "error simulado");
        else n.putNull("error");
        JsonNode meta = v.createBody.path("metadata");
        if (meta.isObject()) n.set("metadata", meta);
        else n.putNull("metadata");
        if (v.analysisStatus != null) n.set("analysis", analysisView(v));
        else n.putNull("analysis");
        if (v.storyboard) {
            n.putObject("storyboard").put("intervalSec", 5).put("width", 160).put("height", 90).put("columns", 5).put("rows", 5)
                    .put("frames", 25).put("sheets", 1);
        }
        if (v.subtitleLanguages != null) {
            var tracks = n.putArray("subtitles");
            for (String l : v.subtitleLanguages) tracks.addObject().put("language", l).put("kind", "transcript");
        }
        if (v.status.equals("awaiting_upload")) {
            ObjectNode up = n.putObject("upload");
            up.put("expiresAt", Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString());
            up.put("sizeBytes", v.sizeBytes);
            up.put("filename", v.filename);
        } else {
            n.putNull("upload");
        }
        return n;
    }

    private String ulid() {
        StringBuilder sb = new StringBuilder(26);
        for (int i = 0; i < 26; i++) sb.append(CROCKFORD.charAt(random.nextInt(32)));
        return sb.toString();
    }

    private void error(HttpExchange ex, int status, String code, String message) throws IOException {
        ObjectNode n = json.createObjectNode();
        n.putObject("error").put("code", code).put("message", message);
        reply(ex, status, json.writeValueAsString(n));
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
