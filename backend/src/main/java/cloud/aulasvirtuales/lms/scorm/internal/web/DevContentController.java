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
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * El espejo de desarrollo del Worker de contenido ({@code scorm-worker}), para entornos sin él (local, e2e): {@code GET
 * /api/dev/scorm/p/<token>/<ruta>} (un archivo del paquete) y {@code GET /api/dev/scorm/player/<token>} (la contenedora, la copia
 * {@code scorm/player.html} que escribe {@code pnpm build:player}). Solo existe con los perfiles {@code dev} y {@code test}; sin sesión
 * ({@code SecurityConfig}), y allí sin {@code X-Frame-Options} (R10).
 *
 * <p>Las mismas comprobaciones y cabeceras que el Worker: sin clave 503; token mal formado 400; firma mala o caducado 403
 * ({@link ContentTokens#verify}); ruta fuera del paquete o inexistente 404 (contrato de {@link LaunchPaths#decodeStrict}); tipo por
 * {@link ScormMime}, {@code nosniff}, {@code Referrer-Policy: no-referrer}, nunca cookies y {@code frame-ancestors} del origen firmado
 * ({@code 'self' <origen>} en los archivos, {@code <origen>} en la contenedora). Lee con {@link ObjectStorage#read} (HEAD con
 * {@link ObjectStorage#head}); sin {@code Range} ni caché del borde.
 */
@Profile({"dev", "test"})
@RestController
@RequestMapping("/api/dev/scorm")
class DevContentController {

    private static final String BASE = "/api/dev/scorm";
    private static final Pattern TOKEN_CHARS = Pattern.compile("[A-Za-z0-9._-]+");
    /** El origen que firma {@code AulaOrigin}: va a una cabecera, nada más entra. */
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
            // Como el Worker con el bucket caído: 502 sin caché.
            response.setStatus(502);
            response.setHeader("Cache-Control", "no-store");
            return;
        }
        try (in) {
            fileHeaders(response, key, claims);
            in.transferTo(response.getOutputStream());
        }
    }

    /** HEAD: las cabeceras del archivo sin leerlo ({@code ObjectStorage.head}), como el Worker. */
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
     * {@code t/<tenant>/scorm/<packageId>/<ruta>} con la ruta tal como llega (sin decodificar), o {@code null} si sale del paquete o no
     * vale (R15: una sola decodificación estricta, sin {@code ..}, {@code .}, segmentos vacíos —también al final—, {@code \} ni
     * controles).
     */
    static String objectKey(Claims claims, String rawPath) {
        return LaunchPaths.decodeStrict(rawPath)
                .map(path -> "t/" + claims.tenantId() + "/scorm/" + claims.packageId() + "/" + path)
                .orElse(null);
    }

    /** Las afirmaciones del token o, si no valen, {@code null} con la respuesta ya puesta (503, 400 o 403). */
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

    /** Lo que sigue a {@code /api/dev/scorm<prefix>} en la URI tal como llegó (sin decodificar: el token y la ruta se leen crudos). */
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
