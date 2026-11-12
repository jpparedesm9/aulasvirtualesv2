package cloud.aulasvirtuales.lms.certificate.internal.web;

import cloud.aulasvirtuales.lms.certificate.internal.CertificateReadService;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateReadService.MyCertificateItem;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** «Mis certificados»: lo que la persona ha recibido, en cualquier curso. */
@RestController
@RequestMapping("/api/tenant/me/certificates")
@PreAuthorize("hasRole('USER')")
public class MyCertificatesController {

    private final CertificateReadService reads;

    public MyCertificatesController(CertificateReadService reads) { this.reads = reads; }

    @GetMapping
    public ResponseEntity<List<MyCertificateItem>> mine() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reads.mine());
    }
}
