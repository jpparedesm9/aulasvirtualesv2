package cloud.aulasvirtuales.lms.certificate.internal.web;

import cloud.aulasvirtuales.lms.certificate.internal.PublicVerificationService;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Verificación pública de certificados (spec frente C §7): {@code GET /api/public/certificates/{code}} y su PDF, sin sesión, en la
 * institución del host (también suspendida: {@code TenantContextFilter} la resuelve solo para estas lecturas). Un código que no existe,
 * uno de otra institución, un PDF revocado, otra ruta bajo el prefijo u otro método: el mismo 404, con un {@code instance} fijo (Spring
 * pondría la ruta, con el código). Nada se guarda en cachés intermedias ({@code no-store}): una revocación se ve en la siguiente consulta.
 */
@RestController
public class PublicCertificateController {

    static final String PREFIX = "/api/public/certificates";
    private static final Logger log = LoggerFactory.getLogger(PublicCertificateController.class);

    private final PublicVerificationService verification;
    private final ProblemAdvice problems;

    public PublicCertificateController(PublicVerificationService verification, ProblemAdvice problems) {
        this.verification = verification;
        this.problems = problems;
    }

    @GetMapping(PREFIX + "/{code}")
    public ResponseEntity<?> verify(@PathVariable String code) {
        return verification.verify(code)
                .<ResponseEntity<?>>map(v -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(v))
                .orElseGet(this::notFound);
    }

    @GetMapping(PREFIX + "/{code}/pdf")
    public ResponseEntity<?> pdf(@PathVariable String code) {
        return verification.validPdf(code)
                .<ResponseEntity<?>>map(pdf -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
                        .header(HttpHeaders.CONTENT_DISPOSITION,
                                ContentDisposition.inline().filename("certificado-" + pdf.code() + ".pdf").build().toString())
                        .body(pdf.content()))
                .orElseGet(this::notFound);
    }

    /** Otra ruta bajo el prefijo u otro método: el mismo 404 (sin esto, el 404/405 de Spring devolvería la ruta con el código). */
    @RequestMapping({PREFIX, PREFIX + "/**"})
    public ResponseEntity<?> other() { return notFound(); }

    /** Un 404 del dominio (p. ej. el PDF ya no está en el almacén) es el mismo 404; cualquier otro fallo, un 500 sin la ruta. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> failed(Exception ex) {
        if (ex instanceof DomainException d && d.code().status() == HttpStatus.NOT_FOUND) return notFound();
        log.error("Certificate verification failed", ex);
        return problem(ErrorCode.INTERNAL_ERROR);
    }

    private ResponseEntity<?> notFound() { return problem(ErrorCode.NOT_FOUND); }

    private ResponseEntity<?> problem(ErrorCode code) {
        ProblemDetail pd = problems.problem(code);
        pd.setInstance(URI.create(PREFIX));
        return ResponseEntity.status(code.status()).cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(pd);
    }
}
