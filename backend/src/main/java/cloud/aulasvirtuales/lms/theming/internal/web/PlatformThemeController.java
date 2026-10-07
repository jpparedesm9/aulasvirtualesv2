package cloud.aulasvirtuales.lms.theming.internal.web;

import cloud.aulasvirtuales.lms.theming.internal.ThemeService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/platform/themes")
public class PlatformThemeController {

    public record Toggle(@NotNull Boolean enabled) { }

    private final ThemeService themes;

    public PlatformThemeController(ThemeService themes) {
        this.themes = themes;
    }

    @GetMapping
    public List<ThemeService.ThemeSummary> all() { return themes.catalog(false); }

    @PatchMapping("/{code}")
    public Map<String, Object> toggle(@PathVariable String code, @Valid @RequestBody Toggle body) {
        themes.setEnabled(code, body.enabled());
        return Map.of("code", code, "enabled", body.enabled());
    }
}
