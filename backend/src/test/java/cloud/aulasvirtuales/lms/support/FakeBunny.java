package cloud.aulasvirtuales.lms.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * API de Bunny Stream simulada en un HttpServer local (uno por JVM). AbstractIntegrationTest apunta
 * app.media.bunny.api-base-url aquí: ningún test llama a Bunny de verdad. Valida AccessKey y la biblioteca.
 * El estado es global a la JVM: los consumidores deben llamar a {@link #reset()} en su {@code @BeforeEach}.
 * {@link #failWith} se evalúa ANTES de comprobar la AccessKey (el fallo simulado se devuelve aunque la clave sea otra).
 */
public final class FakeBunny {
    public static final String LIBRARY_ID = "12345";
    public static final String API_KEY = "test-api-key-0000";
    public static final String TOKEN_KEY = "test-token-key-0000";
    public static final String READONLY_KEY = "test-readonly-key-0000";
    public static final String CDN_HOST = "vz-test.b-cdn.net";

    public record Video(String guid, String title, String collectionId, int status, int length, long storageSize) { }
    public record Request(String method, String path, String accessKey) { }

    private static final Pattern COLLECTIONS = Pattern.compile("^/library/([^/]+)/collections$");
    private static final Pattern VIDEOS = Pattern.compile("^/library/([^/]+)/videos$");
    private static final Pattern VIDEO = Pattern.compile("^/library/([^/]+)/videos/([^/]+)$");
    private static final FakeBunny INSTANCE = new FakeBunny();

    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<String, Video> videos = new ConcurrentHashMap<>();
    private final Map<String, String> collections = new ConcurrentHashMap<>();
    private final Map<String, Integer> failures = new ConcurrentHashMap<>();
    private final Map<String, String> thumbnails = new ConcurrentHashMap<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();

    private FakeBunny() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeBunny get() { return INSTANCE; }

    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    public void reset() { videos.clear(); collections.clear(); failures.clear(); requests.clear(); thumbnails.clear(); }

    public Optional<Video> video(String guid) { return Optional.ofNullable(videos.get(guid)); }

    public int videoCount() { return videos.size(); }

    public int collectionCount() { return collections.size(); }

    /** Peticiones con ese método cuya ruta, tras /library/{id}, empieza por {@code pathSuffix} (p. ej. "/videos"). */
    public long count(String method, String pathSuffix) {
        String prefix = "/library/" + LIBRARY_ID + pathSuffix;
        return requests.stream().filter(r -> r.method().equals(method) && r.path().startsWith(prefix)).count();
    }

    /** Estado de la API (0 Created … 4 Finished, 5 Error, 6 UploadFailed) que devolverá GET. */
    public void setStatus(String guid, int status, int length, long storageSize) {
        videos.computeIfPresent(guid, (k, v) -> new Video(v.guid(), v.title(), v.collectionId(), status, length, storageSize));
    }

    /** {@code thumbnailFileName} que devolverá GET (por defecto «thumbnail.jpg»). Sin escapar: no uses comillas. */
    public void setThumbnailFileName(String guid, String name) { thumbnails.put(guid, name); }

    /** Responde {@code status} a toda petición METHOD cuya ruta, tras /library/{id}, empiece por {@code pathSuffix}. */
    public void failWith(String method, String pathSuffix, int status) { failures.put(method + " " + pathSuffix, status); }

    public void clearFailures() { failures.clear(); }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            String key = ex.getRequestHeaders().getFirst("AccessKey");
            requests.add(new Request(method, path, key));
            byte[] body = ex.getRequestBody().readAllBytes();
            for (Map.Entry<String, Integer> f : failures.entrySet()) {
                String[] mp = f.getKey().split(" ", 2);
                if (mp[0].equals(method) && path.startsWith("/library/" + LIBRARY_ID + mp[1])) {
                    reply(ex, f.getValue(), "{\"message\":\"fallo simulado\"}");
                    return;
                }
            }
            if (!API_KEY.equals(key)) {
                reply(ex, 401, "{\"message\":\"Unauthorized\"}");
                return;
            }
            Matcher m = COLLECTIONS.matcher(path);
            if (m.matches() && LIBRARY_ID.equals(m.group(1))) {
                if (method.equals("POST")) {
                    String guid = UUID.randomUUID().toString();
                    collections.put(guid, json.readTree(body).path("name").asString(""));
                    reply(ex, 200, "{\"guid\":\"" + guid + "\",\"videoCount\":0}");
                    return;
                }
                if (method.equals("GET")) {
                    reply(ex, 200, "{\"totalItems\":" + collections.size() + ",\"currentPage\":1,\"itemsPerPage\":1,\"items\":[]}");
                    return;
                }
            }
            m = VIDEOS.matcher(path);
            if (m.matches() && LIBRARY_ID.equals(m.group(1)) && method.equals("POST")) {
                JsonNode n = json.readTree(body);
                Video v = new Video(UUID.randomUUID().toString(), n.path("title").asString(""), n.path("collectionId").asString(""), 0, 0, 0);
                videos.put(v.guid(), v);
                reply(ex, 200, videoJson(v));
                return;
            }
            m = VIDEO.matcher(path);
            if (m.matches() && LIBRARY_ID.equals(m.group(1))) {
                Video v = videos.get(m.group(2));
                if (v == null) {
                    reply(ex, 404, "{\"message\":\"Not found\"}");
                    return;
                }
                if (method.equals("GET")) {
                    reply(ex, 200, videoJson(v));
                    return;
                }
                if (method.equals("DELETE")) {
                    videos.remove(v.guid());
                    reply(ex, 200, "{\"success\":true}");
                    return;
                }
            }
            reply(ex, 404, "{\"message\":\"Not found\"}");
        } finally {
            ex.close();
        }
    }

    private String videoJson(Video v) {
        return "{\"guid\":\"%s\",\"videoLibraryId\":%s,\"title\":\"%s\",\"collectionId\":\"%s\",\"status\":%d,\"length\":%d,\"storageSize\":%d,\"encodeProgress\":%d,\"thumbnailFileName\":\"%s\"}"
                .formatted(v.guid(), LIBRARY_ID, v.title().replace("\"", ""), v.collectionId(), v.status(), v.length(), v.storageSize(), v.status() == 4 ? 100 : 0, thumbnails.getOrDefault(v.guid(), "thumbnail.jpg"));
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
