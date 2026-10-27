package cloud.aulasvirtuales.lms.media.internal.videoservice;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

/**
 * Cliente mínimo de la API de proyecto del servicio de vídeo (spec §2 y §5): {@code Authorization: Bearer}, sin redirecciones, plazo total y
 * tope de tamaño de respuesta. Ningún byte de vídeo pasa por aquí. Los mensajes de error son fijos: nunca llevan la clave, URLs prefirmadas ni
 * cuerpos de respuesta. Todas las llamadas son HTTP bloqueante: invocarlas fuera de toda transacción.
 */
@Component
public class VideoServiceHttpClient {

    private static final int MAX_BODY = 256 * 1024;
    private static final Pattern VIDEO_ID = Pattern.compile("^vid_[0-9A-HJKMNP-TV-Z]{26}$");
    private static final Pattern ERROR_CODE = Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");
    private static final int UPLOAD_TTL_SEC = 86400;

    private final VideoServiceProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final ExecutorService reader = Executors.newVirtualThreadPerTaskExecutor();
    /** Resolución DNS de los hosts de artefactos (costura para pruebas). */
    private volatile ArtifactUrlPolicy.Resolver resolver = java.net.InetAddress::getAllByName;

    public VideoServiceHttpClient(VideoServiceProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    /** Reserva el vídeo y la subida directa. {@code 4xx/5xx} → {@link VideoServiceException} con el {@code error.code} del servicio. */
    public UploadGrantView createUpload(VideoServiceConfig c, CreateUploadRequest r) {
        Map<String, Object> upload = new LinkedHashMap<>();
        upload.put("filename", r.filename());
        upload.put("sizeBytes", r.sizeBytes());
        upload.put("contentType", r.contentType());
        if (r.profile() != null && !r.profile().isBlank()) upload.put("profile", r.profile());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("externalId", r.externalId());
        body.put("collection", r.collection());
        body.put("title", r.title());
        body.put("source", Map.of("upload", upload));
        body.put("retainOriginal", true);
        body.put("autoProcess", true);
        body.put("uploadTtlSec", UPLOAD_TTL_SEC);
        if (r.durationSec() != null && r.durationSec() > 0) body.put("durationSec", r.durationSec());
        body.put("metadata", Map.of("tenantId", r.tenantId(), "itemId", r.itemId()));
        if (r.analysisEnabled()) {
            Map<String, Object> analysis = new LinkedHashMap<>();
            analysis.put("enabled", true);
            if (r.analysisLanguage() != null && !r.analysisLanguage().isBlank()) analysis.put("language", r.analysisLanguage());
            body.put("analysis", analysis);
        }
        JsonNode n = send(c, "POST", "/v1/videos", body);
        String id = n.path("id").asString("");
        if (!VIDEO_ID.matcher(id).matches()) throw new VideoServiceException(0, "", "el servicio de vídeo no devolvió un identificador válido");
        return grantOf(id, n.path("upload"));
    }

    /** La verdad sobre el vídeo. {@code 404} → vacío. */
    public Optional<VideoServiceVideoView> getVideo(VideoServiceConfig c, String id) {
        try {
            return Optional.of(viewOf(send(c, "GET", "/v1/videos/" + requireId(id), null)));
        } catch (VideoServiceException e) {
            if (e.status() == 404) return Optional.empty();
            throw e;
        }
    }

    /** Cierra la subida. {@code 202} trae solo id y estado; {@code 200} la vista completa: los campos ausentes llegan como null. */
    public VideoServiceVideoView completeUpload(VideoServiceConfig c, String id, Double durationSec) {
        Object body = durationSec == null ? null : Map.of("durationSec", durationSec);
        return viewOf(send(c, "POST", "/v1/videos/" + requireId(id) + "/upload/complete", body));
    }

    /** URL de subida nueva para el mismo objeto. */
    public UploadGrantView renewUpload(VideoServiceConfig c, String id) {
        return grantOf(requireId(id), send(c, "POST", "/v1/videos/" + id + "/upload/renew", null).path("upload"));
    }

    /**
     * Borrar algo que ya no existe cuenta como hecho (la cola de borrados reintenta sin miedo): true si el servicio lo borró ahora
     * ({@code 200}), false si ya no lo conocía ({@code 404}).
     */
    public boolean deleteVideo(VideoServiceConfig c, String id) {
        try {
            send(c, "DELETE", "/v1/videos/" + requireId(id) + "?deleteFiles=true", null);
            return true;
        } catch (VideoServiceException e) {
            if (e.status() != 404) throw e;
            return false;
        }
    }

    public List<String> getAllowedOrigins(VideoServiceConfig c) {
        return allowedOrigins(c).origins();
    }

    /** {@code GET /v1/allowed-origins} con el tope del proyecto ({@code max}; si falta o no es válido, {@value AllowedOrigins#DEFAULT_MAX}). */
    public AllowedOrigins allowedOrigins(VideoServiceConfig c) {
        JsonNode n = send(c, "GET", "/v1/allowed-origins", null);
        List<String> out = new ArrayList<>();
        for (JsonNode o : n.path("origins")) out.add(o.asString(""));
        int max = n.path("max").isInt() && n.path("max").asInt() > 0 ? n.path("max").asInt() : AllowedOrigins.DEFAULT_MAX;
        return new AllowedOrigins(out, max);
    }

    /** Sustituye TODA la lista de orígenes del proyecto. */
    public void putAllowedOrigins(VideoServiceConfig c, List<String> origins) {
        send(c, "PUT", "/v1/allowed-origins", Map.of("origins", origins));
    }

    /** Nombres de los perfiles de almacenamiento del proyecto (sin credenciales): «Probar conexión» y validación de {@code profile}. */
    public List<String> listStorageProfiles(VideoServiceConfig c) {
        List<String> out = new ArrayList<>();
        for (JsonNode p : send(c, "GET", "/v1/storage-profiles", null).path("profiles")) out.add(p.path("name").asString(""));
        return out;
    }

    /** Análisis de la revisión {@code arev}. {@code 404} → vacío; {@code 409 ANALYSIS_NOT_READY} llega como excepción con ese código. */
    public Optional<AnalysisView> getAnalysis(VideoServiceConfig c, String id, int arev) {
        try {
            JsonNode n = send(c, "GET", "/v1/videos/" + requireId(id) + "/analysis?arev=" + arev, null);
            JsonNode art = n.path("artifacts");
            return Optional.of(new AnalysisView(n.path("id").asString(""), n.path("status").asString(""), textOrNull(n.path("stage")),
                    n.path("arev").isNumber() ? n.path("arev").asInt() : null, textOrNull(n.path("error").path("code")),
                    textOrNull(art.path("knowledge")), textOrNull(art.path("chunks")), textOrNull(art.path("markdown"))));
        } catch (VideoServiceException e) {
            if (e.status() == 404) return Optional.empty();
            throw e;
        }
    }

    /**
     * {@code HEAD} sin credenciales a una URL de la entrega (p. ej. el reproductor): solo devuelve el código HTTP. Sin redirecciones y con
     * plazo total; el mensaje de error nunca lleva la URL.
     */
    public int headStatus(String url) {
        HttpRequest req;
        try {
            req = HttpRequest.newBuilder(URI.create(url)).timeout(props.requestTimeout()).method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
        } catch (IllegalArgumentException e) {
            throw new VideoServiceException(0, "", "la URL de entrega del servicio de vídeo contiene caracteres no válidos");
        }
        CompletableFuture<HttpResponse<Void>> pending = null;
        try {
            pending = http.sendAsync(req, HttpResponse.BodyHandlers.discarding());
            return pending.get(props.requestTimeout().toNanos(), TimeUnit.NANOSECONDS).statusCode();
        } catch (TimeoutException e) {
            throw new VideoServiceException(0, "", "tiempo de espera agotado con el servicio de vídeo");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof HttpTimeoutException) throw new VideoServiceException(0, "", "tiempo de espera agotado con el servicio de vídeo");
            throw new VideoServiceException(0, "", "sin conexión con la entrega del servicio de vídeo (" + e.getCause().getClass().getSimpleName() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VideoServiceException(0, "", "petición al servicio de vídeo interrumpida");
        } finally {
            if (pending != null) pending.cancel(true);
        }
    }

    /**
     * {@code GET} sin credenciales de un artefacto del análisis (URL prefirmada de {@link AnalysisView}). Antes de cualquier petición la URL
     * pasa {@link ArtifactUrlPolicy} (https a un host público, o el origen de la API/entrega configuradas); sin redirecciones, plazo total
     * {@code knowledge.downloadTimeout} (resolución + cabeceras + cuerpo) y tope de {@code maxBytes} sobre los bytes LEÍDOS (no se fía de
     * {@code Content-Length}). Ningún mensaje lleva la URL ni el cuerpo. Códigos propios (status 0): {@code ARTIFACT_URL_INVALID},
     * {@code ARTIFACT_URL_REJECTED}, {@code ARTIFACT_TOO_LARGE}; status 0 con código vacío = fallo de red o plazo agotado.
     */
    public byte[] downloadArtifact(VideoServiceConfig c, String url, long maxBytes) {
        Duration timeout = props.knowledge().downloadTimeout();
        long deadline = System.nanoTime() + timeout.toNanos();
        HttpRequest req;
        try {
            ArtifactUrlPolicy.Resolver r = resolver;
            URI uri = reader.submit(() -> ArtifactUrlPolicy.check(c, url, r)).get(remaining(deadline), TimeUnit.NANOSECONDS);
            req = HttpRequest.newBuilder(uri).timeout(timeout).GET().build();
        } catch (TimeoutException e) {
            throw new VideoServiceException(0, "", "tiempo de espera agotado descargando un artefacto del análisis");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof VideoServiceException v) throw v;
            throw new VideoServiceException(0, "ARTIFACT_URL_INVALID", "la URL de un artefacto del análisis no es válida");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VideoServiceException(0, "", "descarga de un artefacto del análisis interrumpida");
        } catch (IllegalArgumentException e) {
            throw new VideoServiceException(0, "ARTIFACT_URL_INVALID", "la URL de un artefacto del análisis no es válida");
        }
        int cap = (int) Math.min(Math.max(0, maxBytes), Integer.MAX_VALUE - 8);
        CompletableFuture<HttpResponse<InputStream>> pending = null;
        InputStream in = null;
        try {
            pending = http.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream());
            HttpResponse<InputStream> r = pending.get(remaining(deadline), TimeUnit.NANOSECONDS);
            in = r.body();
            int status = r.statusCode();
            if (status < 200 || status >= 300) throw new VideoServiceException(status, "", "el almacén de artefactos respondió HTTP " + status);
            InputStream stream = in;
            byte[] bytes = reader.submit(() -> stream.readNBytes(cap + 1)).get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (bytes.length > cap) throw new VideoServiceException(0, "ARTIFACT_TOO_LARGE", "artefacto del análisis demasiado grande");
            return bytes;
        } catch (TimeoutException e) {
            throw new VideoServiceException(0, "", "tiempo de espera agotado descargando un artefacto del análisis");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof HttpTimeoutException) throw new VideoServiceException(0, "", "tiempo de espera agotado descargando un artefacto del análisis");
            throw new VideoServiceException(0, "", "no se pudo descargar un artefacto del análisis (" + cause.getClass().getSimpleName() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VideoServiceException(0, "", "descarga de un artefacto del análisis interrumpida");
        } finally {
            if (pending != null) pending.cancel(true);
            if (in != null) {
                try { in.close(); } catch (IOException ignored) { /* ya se descarta la conexión */ }
            }
        }
    }

    private static UploadGrantView grantOf(String videoId, JsonNode u) {
        String url = u.path("url").asString("");
        if (url.isEmpty()) throw new VideoServiceException(0, "", "el servicio de vídeo no devolvió una URL de subida");
        Map<String, String> headers = new LinkedHashMap<>();
        for (var e : u.path("headers").properties()) headers.put(e.getKey(), e.getValue().asString(""));
        return new UploadGrantView(videoId, url, Map.copyOf(headers), instantOrNull(u.path("expiresAt")),
                u.path("maxBytes").isNumber() ? u.path("maxBytes").asLong() : null);
    }

    private static VideoServiceVideoView viewOf(JsonNode n) {
        JsonNode analysis = n.path("analysis");
        boolean hasAnalysis = analysis.isObject();
        return new VideoServiceVideoView(n.path("id").asString(""), n.path("status").asString(""), textOrNull(n.path("externalId")),
                n.path("durationSec").isNumber() ? n.path("durationSec").asDouble() : null,
                n.path("bytes").isNumber() ? n.path("bytes").asLong() : null, textOrNull(n.path("error").path("code")),
                hasAnalysis ? analysis.path("status").asString("none") : "none",
                hasAnalysis && analysis.path("arev").isNumber() ? analysis.path("arev").asInt() : null,
                hasAnalysis ? textOrNull(analysis.path("error").path("code")) : null,
                instantOrNull(n.path("upload").path("expiresAt")));
    }

    private static String textOrNull(JsonNode n) {
        return n.isString() && !n.asString().isEmpty() ? n.asString() : null;
    }

    private static Instant instantOrNull(JsonNode n) {
        if (!n.isString()) return null;
        try {
            return Instant.parse(n.asString());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private JsonNode send(VideoServiceConfig c, String method, String path, Object body) {
        URI uri;
        HttpRequest.Builder b;
        try {
            uri = URI.create(c.apiBaseUrl().replaceAll("/+$", "") + path);
            b = HttpRequest.newBuilder(uri).timeout(props.requestTimeout())
                    .header("Authorization", "Bearer " + c.apiKey()).header("Accept", "application/json");
        } catch (IllegalArgumentException e) {
            // URL base o clave con caracteres no válidos: mensaje fijo, nunca la clave ni la URL
            throw new VideoServiceException(0, "", "la URL o la clave API del servicio de vídeo contienen caracteres no válidos");
        }
        long deadline = System.nanoTime() + props.requestTimeout().toNanos();
        CompletableFuture<HttpResponse<InputStream>> pending = null;
        InputStream in = null;
        try {
            if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
            else b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
            pending = http.sendAsync(b.build(), HttpResponse.BodyHandlers.ofInputStream());
            // HttpRequest.timeout solo cubre hasta las cabeceras: el plazo total (cabeceras + cuerpo) se impone aquí
            HttpResponse<InputStream> r = pending.get(remaining(deadline), TimeUnit.NANOSECONDS);
            in = r.body();
            InputStream stream = in;
            byte[] bytes = reader.submit(() -> stream.readNBytes(MAX_BODY + 1)).get(remaining(deadline), TimeUnit.NANOSECONDS);
            int status = r.statusCode();
            if (status < 200 || status >= 300) throw new VideoServiceException(status, errorCode(bytes), "el servicio de vídeo respondió HTTP " + status);
            if (bytes.length > MAX_BODY) throw new VideoServiceException(0, "", "respuesta del servicio de vídeo demasiado grande");
            return bytes.length == 0 ? mapper.createObjectNode() : mapper.readTree(bytes);
        } catch (TimeoutException e) {
            throw new VideoServiceException(0, "", "tiempo de espera agotado con el servicio de vídeo");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof HttpTimeoutException) throw new VideoServiceException(0, "", "tiempo de espera agotado con el servicio de vídeo");
            throw new VideoServiceException(0, "", "sin conexión con el servicio de vídeo (" + cause.getClass().getSimpleName() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VideoServiceException(0, "", "petición al servicio de vídeo interrumpida");
        } catch (JacksonException e) {
            throw new VideoServiceException(0, "", "respuesta del servicio de vídeo no válida");
        } finally {
            if (pending != null) pending.cancel(true);
            if (in != null) {
                try { in.close(); } catch (IOException ignored) { /* ya se descarta la conexión */ }
            }
        }
    }

    /** {@code error.code} del cuerpo de error, o "" si no hay cuerpo válido, es demasiado grande o el código no tiene la forma esperada. */
    private String errorCode(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > MAX_BODY) return "";
        try {
            String code = mapper.readTree(bytes).path("error").path("code").asString("");
            return ERROR_CODE.matcher(code).matches() ? code : "";
        } catch (JacksonException e) {
            return "";
        }
    }

    private static long remaining(long deadline) { return Math.max(1, deadline - System.nanoTime()); }

    /** Solo pruebas: sustituye la resolución DNS de {@link ArtifactUrlPolicy}. */
    void resolver(ArtifactUrlPolicy.Resolver r) { this.resolver = r; }

    @PreDestroy
    void close() {
        reader.shutdownNow();
        http.close();
    }

    private static String requireId(String id) {
        if (id == null || !VIDEO_ID.matcher(id).matches()) throw new VideoServiceException(0, "", "identificador de vídeo no válido");
        return id;
    }
}
