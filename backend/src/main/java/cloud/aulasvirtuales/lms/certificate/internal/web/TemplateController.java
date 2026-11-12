package cloud.aulasvirtuales.lms.certificate.internal.web;

import cloud.aulasvirtuales.lms.certificate.internal.TemplateService;
import cloud.aulasvirtuales.lms.certificate.internal.TemplateService.TemplateInput;
import cloud.aulasvirtuales.lms.certificate.internal.TemplateService.TemplateView;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Plantillas de certificado de la institución y su vista previa. Los permisos viven en {@link TemplateService}. */
@RestController
@RequestMapping("/api/tenant/certificate-templates")
@PreAuthorize("hasRole('USER')")
public class TemplateController {

    private final TemplateService templates;

    /** {@code type}: {@code PARTICIPATION} o {@code APPROVAL}. */
    public record PreviewBody(TemplateInput template, String type) { }

    public TemplateController(TemplateService templates) { this.templates = templates; }

    /** {@code courseId}: opcional; con {@code certificate:issue} o {@code course:update} en ese curso basta para listar (elegir plantilla). */
    @GetMapping
    public ResponseEntity<List<TemplateView>> list(@RequestParam(required = false) UUID courseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(templates.list(courseId));
    }

    @PostMapping
    public ResponseEntity<TemplateView> create(@RequestBody TemplateInput body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(templates.create(body));
    }

    @PutMapping("/{id}")
    public TemplateView update(@PathVariable UUID id, @RequestBody TemplateInput body) { return templates.update(id, body); }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        templates.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/preview")
    public ResponseEntity<byte[]> preview(@RequestBody PreviewBody body) {
        byte[] pdf = templates.preview(body.template(), body.type());
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"vista-previa.pdf\"").body(pdf);
    }
}
