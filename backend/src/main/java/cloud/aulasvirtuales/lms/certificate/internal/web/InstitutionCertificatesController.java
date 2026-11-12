package cloud.aulasvirtuales.lms.certificate.internal.web;

import cloud.aulasvirtuales.lms.certificate.internal.CertificateReadService;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateReadService.InstitutionPage;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Lista de la institución ({@code certificate:manage}) y PDF de un certificado (el propio, el de un estudiante del curso de quien
 * puede emitir, o cualquiera para quien gestiona). Las reglas viven en {@link CertificateReadService}.
 */
@RestController
@RequestMapping("/api/tenant/certificates")
@PreAuthorize("hasRole('USER')")
public class InstitutionCertificatesController {

    private final CertificateReadService reads;

    public InstitutionCertificatesController(CertificateReadService reads) { this.reads = reads; }

    /** {@code from}/{@code to}: días {@code yyyy-MM-dd}; {@code page} desde 0; {@code size} hasta 100. */
    @GetMapping
    public ResponseEntity<InstitutionPage> list(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
                                                @RequestParam(required = false) String courseId, @RequestParam(required = false) String from,
                                                @RequestParam(required = false) String to, @RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reads.list(q, status, courseId, from, to, page, size));
    }

    /** 302 a la URL firmada y de corta vida del PDF, que no se guarda en cachés. */
    @GetMapping("/{id}/pdf")
    public ResponseEntity<Void> pdf(@PathVariable UUID id) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(reads.pdfUrl(id))).cacheControl(CacheControl.noStore()).build();
    }
}
