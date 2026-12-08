package cloud.aulasvirtuales.lms.scorm.internal.web;

import cloud.aulasvirtuales.lms.scorm.internal.ContentTokens;
import cloud.aulasvirtuales.lms.scorm.internal.ContentTokens.Claims;
import cloud.aulasvirtuales.lms.scorm.internal.ScormMime;
import cloud.aulasvirtuales.lms.scorm.internal.ScormProperties;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.LaunchPaths;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import cloud.aulasvirtuales.lms.storage.ObjectStorage.MissingObjectException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: DevContentController
 *
 * The backend's copy of the SCORM content Worker ({@code scorm-worker}), for installations without it (local, e2e, a small server):
 * {@code GET /api/dev/scorm/p/<token>/<path>} (a package file) and {@code GET /api/dev/scorm/player/<token>} (the container, the
 * copy {@code scorm/player.html} that {@code pnpm build:player} writes). It only exists with {@code app.scorm.backend-delivery=true}
 * (on in {@code dev} and {@code test}); no session ({@code SecurityConfig}), and there without {@code X-Frame-Options} (R10). It only
 * answers on the host of {@code app.scorm.content-base-url} (from the {@code Host} header, never {@code X-Forwarded-Host}): any
 * other host is 404, so the package never runs on the API's origin.
 *
 * <p>The same checks and headers as the Worker: no key 503; malformed token 400; bad signature or expired 403
 * ({@link ContentTokens#verify}); path outside the package or missing 404 (contract of {@link LaunchPaths#decodeStrict}); type by
 * {@link ScormMime}, {@code nosniff}, {@code Referrer-Policy: no-referrer}, never cookies and the signed origin's {@code frame-ancestors}
 * ({@code 'self' <origin>} on files, {@code <origin>} on the container). It reads with {@link ObjectStorage#read} (HEAD with
 * {@link ObjectStorage#head}); no {@code Range} and no edge cache.
 */
@ConditionalOnProperty(name = "app.scorm.backend-delivery", havingValue = "true")
@RestController
@RequestMapping("/api/dev/scorm")
class DevContentController {

    private static final String BASE = "/api/dev/scorm";
    private static final Pattern TOKEN_CHARS = Pattern.compile("[A-Za-z0-9._-]+");
    /** The origin {@code AulaOrigin} signs: it goes into a header, nothing else gets in. */
    private static final Pattern ORIGIN = Pattern.compile("https?://[a-z0-9.-]+(:[0-9]{1,5})?");

    private final ScormProperties props;
    private final ObjectStorage storage;
    private volatile byte[] playerHtml;

    DevContentController(ScormProperties props, ObjectStorage storage) {
        this.props = props;
        this.storage = storage;
    }

    @GetMapping("/player/{token}")
    void player(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!onContentHost(request)) {
            response.setStatus(404);
            return;
        }
        Claims claims = authorize(rawAfter(request, "/player/"), response);
        if (claims == null) return;
        byte[] html = playerHtml();
        response.setStatus(200);
        response.setHeader("Content-Type", "text/html; charset=utf-8");
        response.setHeader("Cache-Control", "no-store");
        securityHeaders(response, claims.origin());
        response.setContentLength(html.length);
        response.getOutputStream().write(html);
    }

    @GetMapping("/p/{token}/**")
    void file(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!onContentHost(request)) {
            response.setStatus(404);
            return;
        }
        String rest = rawAfter(request, "/p/");
        int slash = rest.indexOf('/');
        Claims claims = authorize(slash < 0 ? rest : rest.substring(0, slash), response);
        if (claims == null) return;
        String key = slash < 0 ? null : objectKey(claims, rest.substring(slash + 1));
        if (key == null) {
            response.setStatus(404);
            return;
        }
        if ("HEAD".equals(request.getMethod())) {
            head(key, claims, response);
            return;
        }
        InputStream in;
        try {
            in = storage.read(key);
        } catch (MissingObjectException e) {
            response.setStatus(404);
            return;
        } catch (RuntimeException e) {
            // Like the Worker with the bucket down: 502 without cache.
            response.setStatus(502);
            response.setHeader("Cache-Control", "no-store");
            return;
        }
        try (in) {
            fileHeaders(response, key, claims);
            in.transferTo(response.getOutputStream());
        }
    }

    /** HEAD: the file's headers without reading it ({@code ObjectStorage.head}), like the Worker. */
    private void head(String key, Claims claims, HttpServletResponse response) {
        Optional<ObjectStorage.ObjectMeta> meta;
        try {
            meta = storage.head(key);
        } catch (RuntimeException e) {
            response.setStatus(502);
            response.setHeader("Cache-Control", "no-store");
            return;
        }
        if (meta.isEmpty()) {
            response.setStatus(404);
            return;
        }
        fileHeaders(response, key, claims);
        response.setContentLengthLong(meta.get().sizeBytes());
    }

    private static void fileHeaders(HttpServletResponse response, String key, Claims claims) {
        response.setStatus(200);
        response.setHeader("Content-Type", ScormMime.typeOf(key));
        response.setHeader("Cache-Control", "private, max-age=3600");
        securityHeaders(response, "'self' " + claims.origin());
    }

    /**
     * {@code t/<tenant>/scorm/<packageId>/<path>} with the path as it arrives (undecoded), or {@code null} if it leaves the package or is
     * not valid (R15: a single strict decoding, no {@code ..}, {@code .}, empty segments (at the end too), {@code \} or control
     * characters).
     */
    static String objectKey(Claims claims, String rawPath) {
        return LaunchPaths.decodeStrict(rawPath)
                .map(path -> "t/" + claims.tenantId() + "/scorm/" + claims.packageId() + "/" + path)
                .orElse(null);
    }

    /** The token's claims or, if they are not valid, {@code null} with the response already set (503, 400 or 403). */
    private Claims authorize(String rawToken, HttpServletResponse response) {
        if (props.signingKey().isBlank()) {
            response.setStatus(503);
            response.setHeader("Cache-Control", "no-store");
            return null;
        }
        if (!TOKEN_CHARS.matcher(rawToken).matches() || !ContentTokens.wellFormed(rawToken)) {
            response.setStatus(400);
            return null;
        }
        Claims claims = ContentTokens.verify(props.signingKey(), rawToken, Instant.now().getEpochSecond()).orElse(null);
        if (claims == null) {
            response.setStatus(403);
            return null;
        }
        if (!ORIGIN.matcher(claims.origin()).matches()) {
            response.setStatus(400);
            return null;
        }
        return claims;
    }

    /**
     * Is the request for the content host? {@code getServerName()} comes from the {@code Host} header (port and case aside);
     * {@code X-Forwarded-Host} is not trusted here. A blank content base URL matches no host.
     */
    private boolean onContentHost(HttpServletRequest request) {
        String base = props.contentBaseUrl();
        if (base == null || base.isBlank()) return false;
        String host;
        try {
            host = URI.create(base.trim()).getHost();
        } catch (IllegalArgumentException e) {
            return false;
        }
        return host != null && host.equalsIgnoreCase(request.getServerName());
    }

    /** What follows {@code /api/dev/scorm<prefix>} in the URI as it arrived (undecoded: the token and the path are read raw). */
    private static String rawAfter(HttpServletRequest request, String prefix) {
        String uri = request.getRequestURI().substring(request.getContextPath().length());
        return uri.substring((BASE + prefix).length());
    }

    private static void securityHeaders(HttpServletResponse response, String frameAncestors) {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Content-Security-Policy", "frame-ancestors " + frameAncestors);
    }

    private byte[] playerHtml() {
        byte[] html = playerHtml;
        if (html == null) {
            try {
                html = new ClassPathResource("scorm/player.html").getContentAsByteArray();
            } catch (IOException e) {
                throw new UncheckedIOException("scorm/player.html no está en el classpath (pnpm build:player en scorm-worker)", e);
            }
            playerHtml = html;
        }
        return html;
    }
}
