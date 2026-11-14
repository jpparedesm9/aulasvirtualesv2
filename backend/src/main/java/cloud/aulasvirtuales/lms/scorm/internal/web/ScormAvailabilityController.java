package cloud.aulasvirtuales.lms.scorm.internal.web;

import cloud.aulasvirtuales.lms.scorm.internal.ScormService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ¿Está el contenido SCORM disponible en esta instalación (origen del contenido y clave de firma)? Para cualquier usuario de la
 * institución: sin él, la UI oculta «Agregar → Paquete SCORM» y las actividades muestran «El contenido SCORM no está disponible».
 */
@RestController
@RequestMapping("/api/tenant/scorm")
@PreAuthorize("hasRole('USER')")
public class ScormAvailabilityController {

    /** La respuesta: {@code {available}}. */
    public record Availability(boolean available) { }

    private final ScormService scorm;

    public ScormAvailabilityController(ScormService scorm) { this.scorm = scorm; }

    @GetMapping("/availability")
    public ResponseEntity<Availability> availability() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Availability(scorm.available()));
    }
}
