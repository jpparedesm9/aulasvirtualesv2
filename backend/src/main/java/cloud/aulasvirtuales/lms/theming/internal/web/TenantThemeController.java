package cloud.aulasvirtuales.lms.theming.internal.web;

import cloud.aulasvirtuales.lms.theming.internal.ThemeService;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant")
@PreAuthorize("@perm.has('tenant:theme:manage')")
public class TenantThemeController {

    private final ThemeService themes;

    public TenantThemeController(ThemeService themes) {
        this.themes = themes;
    }

    @GetMapping("/themes")
    public List<ThemeService.ThemeSummary> catalog() { return themes.catalog(true); }

    @GetMapping("/theme")
    public ThemeService.TenantThemeView current() { return themes.current(); }

    @PutMapping("/theme")
    public ThemeService.TenantThemeView update(@RequestBody ThemeService.ThemeUpdate body) { return themes.update(body); }
}
