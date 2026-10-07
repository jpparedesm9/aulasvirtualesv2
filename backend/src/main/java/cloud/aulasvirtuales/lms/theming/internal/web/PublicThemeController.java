package cloud.aulasvirtuales.lms.theming.internal.web;

import cloud.aulasvirtuales.lms.theming.ResolvedTheme;
import cloud.aulasvirtuales.lms.theming.internal.ThemeService;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PublicThemeController {

    private final ThemeService themes;

    public PublicThemeController(ThemeService themes) {
        this.themes = themes;
    }

    @GetMapping("/api/public/theme")
    public ResponseEntity<ResolvedTheme> theme(@RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch) {
        ResolvedTheme resolved = themes.resolve();
        String etag = "\"" + resolved.themeCode() + "-" + resolved.version() + "-" + Integer.toHexString(resolved.hashCode()) + "\"";
        CacheControl cache = CacheControl.maxAge(60, TimeUnit.SECONDS).cachePublic();
        if (etag.equals(ifNoneMatch)) return ResponseEntity.status(304).eTag(etag).cacheControl(cache).build();
        return ResponseEntity.ok().eTag(etag).cacheControl(cache).body(resolved);
    }
}
