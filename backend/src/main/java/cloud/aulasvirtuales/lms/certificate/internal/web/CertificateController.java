package cloud.aulasvirtuales.lms.certificate.internal.web;

import cloud.aulasvirtuales.lms.certificate.internal.CertificateService;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateService.CertificateSettings;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateService.SettingsInput;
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

/** Certificado de un curso: configuración (gestión) y «Tu certificado» (estudiante). Las reglas viven en {@link CertificateService}. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/certificate")
@PreAuthorize("hasRole('USER')")
public class CertificateController {

    private final CertificateService certificates;

    public CertificateController(CertificateService certificates) { this.certificates = certificates; }

    @GetMapping
    public ResponseEntity<CertificateSettings> settings(@PathVariable UUID courseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(certificates.settings(courseId));
    }

    @PutMapping
    public ResponseEntity<CertificateSettings> configure(@PathVariable UUID courseId, @RequestBody SettingsInput body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(certificates.configure(courseId, body));
    }

    /** {@code {enabled:false}} sin más campos si el curso no tiene ningún tipo activo. El tipo declarado es comodín para que Jackson
     *  serialice la variante real ({@code Disabled} o {@code MyCertificateStatus}) y no la interfaz. */
    @GetMapping("/me")
    public ResponseEntity<?> me(@PathVariable UUID courseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(certificates.myStatus(courseId));
    }
}
