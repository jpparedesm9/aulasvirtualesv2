package cloud.aulasvirtuales.lms.storage.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import cloud.aulasvirtuales.lms.storage.ObjectStorage.MissingObjectException;
import cloud.aulasvirtuales.lms.storage.ObjectStorage.ObjectMeta;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: PublicFileController
 *
 * Serves public files ({@code pub/} keys: logos, covers, avatars) from the backend, like the public Worker does, so that an
 * installation without Workers (a developer machine, a small server) still shows them. It answers {@code GET} and {@code HEAD} on
 * {@code /api/public/files/<key>} with the Worker's rules: the key is read raw (never decoded) and must match
 * {@link #PUBLIC_KEY_PATTERN} before the store is touched, objects over {@link #MAX_BYTES} are 404, and the 200 carries the Worker's
 * headers. A store that fails is 502 and one that is not configured is 503, both without cache.
 */
@RestController
public class PublicFileController {

    private static final Logger log = LoggerFactory.getLogger(PublicFileController.class);

    static final String BASE = "/api/public/files/";

    /** The only keys this route serves: {@code t/<tenant>/pub/<yyyy>/<uuid>}, lower-case, nothing before or after. */
    public static final Pattern PUBLIC_KEY_PATTERN = Pattern.compile(
            "^t/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/pub/\\d{4}/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    /** The size cap, as in the Worker: 32 MiB. */
    public static final long MAX_BYTES = 32L * 1024 * 1024;

    private final ObjectStorage storage;

    PublicFileController(ObjectStorage storage) {
        this.storage = storage;
    }

    /**
     * Function: serve
     *
     * Answers one public file. Headers are written before the body so that Spring Security's header writer keeps them.
     *
     * Parameters:
     *    request - the request; its URI is read as it arrived, without decoding.
     *    response - where the status, headers and (for GET) the bytes go.
     *
     * Throws:
     *    IOException - when the client goes away while the bytes are copied.
     */
    @RequestMapping(value = BASE + "**", method = {RequestMethod.GET, RequestMethod.HEAD})
    void serve(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String key = rawKey(request);
        if (key == null || !PUBLIC_KEY_PATTERN.matcher(key).matches()) {
            response.setStatus(404);
            return;
        }
        Optional<ObjectMeta> meta;
        try {
            meta = storage.head(key);
        } catch (RuntimeException e) {
            failure(response, key, e);
            return;
        }
        if (meta.isEmpty() || meta.get().sizeBytes() > MAX_BYTES) {
            response.setStatus(404);
            return;
        }
        if ("HEAD".equals(request.getMethod())) {
            fileHeaders(response, meta.get());
            return;
        }
        InputStream in;
        try {
            in = storage.read(key);
        } catch (RuntimeException e) {
            failure(response, key, e);
            return;
        }
        try (in) {
            fileHeaders(response, meta.get());
            in.transferTo(response.getOutputStream());
        }
    }

    /** What follows {@code /api/public/files/} in the URI as it arrived (not decoded), or {@code null} if the URI is elsewhere. */
    private static String rawKey(HttpServletRequest request) {
        String uri = request.getRequestURI().substring(request.getContextPath().length());
        return uri.startsWith(BASE) ? uri.substring(BASE.length()) : null;
    }

    /** The Worker's 200 headers. */
    private static void fileHeaders(HttpServletResponse response, ObjectMeta meta) {
        String type = meta.contentType();
        response.setStatus(200);
        response.setHeader("Content-Type", type == null || type.isBlank() ? "application/octet-stream" : type);
        response.setContentLengthLong(meta.sizeBytes());
        response.setHeader("Cache-Control", "public, max-age=3600");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Access-Control-Allow-Origin", "*");
        response.setHeader("Content-Security-Policy", "default-src 'none'; sandbox");
    }

    /** A store error: 404 if the object vanished, 503 without storage, 502 otherwise (both 5xx without cache). */
    private static void failure(HttpServletResponse response, String key, RuntimeException e) {
        if (e instanceof MissingObjectException) {
            response.setStatus(404);
            return;
        }
        if (e instanceof DomainException d && d.code() == ErrorCode.STORAGE_NOT_CONFIGURED) {
            response.setStatus(503);
            response.setHeader("Cache-Control", "no-store");
            return;
        }
        log.warn("Public file {} could not be read from the store: {}", key, e.toString());
        response.setStatus(502);
        response.setHeader("Cache-Control", "no-store");
    }
}
