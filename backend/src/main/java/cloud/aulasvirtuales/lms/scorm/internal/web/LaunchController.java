package cloud.aulasvirtuales.lms.scorm.internal.web;

import cloud.aulasvirtuales.lms.scorm.internal.LaunchService;
import cloud.aulasvirtuales.lms.scorm.internal.LaunchService.LaunchView;
import cloud.aulasvirtuales.lms.scorm.internal.LaunchService.MeView;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Jugar una actividad SCORM: la vista del estudiante ({@code /me}) y el lanzamiento, que firma el token del contenido con el origen del
 * aula (el host real de la petición, {@link TrustedProxyResolver#host}). Nada se cachea: el token y el estado cambian en cada lanzamiento.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/scorm/{itemId}")
@PreAuthorize("hasRole('USER')")
public class LaunchController {

    private final LaunchService launches;
    private final TrustedProxyResolver proxy;

    public LaunchController(LaunchService launches, TrustedProxyResolver proxy) {
        this.launches = launches;
        this.proxy = proxy;
    }

    @GetMapping("/me")
    public ResponseEntity<MeView> me(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(launches.me(courseId, itemId));
    }

    /** {@code {newAttempt?: boolean}}: pedir un intento nuevo tras terminar el último. */
    @PostMapping("/launch")
    public ResponseEntity<LaunchView> launch(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                             @RequestBody(required = false) JsonNode body, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(launches.launch(courseId, itemId, LaunchService.newAttempt(body), proxy.host(request)));
    }
}
