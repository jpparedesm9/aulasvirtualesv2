package cloud.aulasvirtuales.lms.gradebook.internal.web;

import cloud.aulasvirtuales.lms.gradebook.internal.SettingsService;
import cloud.aulasvirtuales.lms.gradebook.internal.SettingsService.SettingsInput;
import cloud.aulasvirtuales.lms.gradebook.internal.SettingsService.SettingsView;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Escala y nota mínima propias del curso (nulo = hereda del esquema de la institución). */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/gradebook/settings")
@PreAuthorize("hasRole('USER')")
public class SettingsController {

    private final SettingsService settings;

    public SettingsController(SettingsService settings) { this.settings = settings; }

    @GetMapping
    public ResponseEntity<SettingsView> get(@PathVariable UUID courseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.settings(courseId));
    }

    @PutMapping
    public ResponseEntity<SettingsView> put(@PathVariable UUID courseId, @RequestBody SettingsInput body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.update(courseId, body));
    }
}
