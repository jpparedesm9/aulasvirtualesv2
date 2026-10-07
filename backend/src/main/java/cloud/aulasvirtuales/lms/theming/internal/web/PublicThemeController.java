package cloud.aulasvirtuales.lms.theming.internal.web;

import cloud.aulasvirtuales.lms.theming.ResolvedTheme;
import cloud.aulasvirtuales.lms.theming.internal.ThemeService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;

@RestController
public class PublicThemeController {

    private final ThemeService themes;
    /** Serialización canónica (claves de mapas ordenadas) para que el ETag dependa solo del contenido. */
    private final ObjectMapper canonical;

    public PublicThemeController(ThemeService themes, ObjectMapper objectMapper) {
        this.themes = themes;
        this.canonical = objectMapper.rebuild().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();
    }

    @GetMapping("/api/public/theme")
    public ResponseEntity<ResolvedTheme> theme(WebRequest request) {
        ResolvedTheme resolved = themes.resolve();
        String etag = "\"" + sha256Prefix(canonical.writeValueAsString(resolved)) + "\"";
        CacheControl cache = CacheControl.maxAge(60, TimeUnit.SECONDS).cachePublic();
        // checkNotModified compara If-None-Match (lista, "*" y validadores débiles W/"...") contra el ETag fuerte
        if (request.checkNotModified(etag)) return ResponseEntity.status(304).eTag(etag).cacheControl(cache).build();
        return ResponseEntity.ok().eTag(etag).cacheControl(cache).body(resolved);
    }

    private static String sha256Prefix(String body) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);   // 32 caracteres hexadecimales (128 bits)
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
