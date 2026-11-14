package cloud.aulasvirtuales.lms.scorm.internal.web;

import cloud.aulasvirtuales.lms.scorm.internal.ScormService;
import cloud.aulasvirtuales.lms.scorm.internal.ScormService.CreateSpec;
import cloud.aulasvirtuales.lms.scorm.internal.ScormUploadService;
import cloud.aulasvirtuales.lms.scorm.internal.ScormViews.ActivityView;
import cloud.aulasvirtuales.lms.scorm.internal.ScormViews.Created;
import cloud.aulasvirtuales.lms.scorm.internal.ScormViews.PackageView;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Actividades SCORM de un curso (personal): crear, configurar y subir o reemplazar el paquete. Las reglas viven en los servicios. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/scorm")
@PreAuthorize("hasRole('USER')")
public class ScormController {

    /** Ticket de subida del {@code .zip}; el tipo y el tope técnico los valida el almacenamiento (422 {@code ASSET_INVALID}). */
    public record RequestUpload(@NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                                @NotBlank(message = "{validation.required}") @Size(max = 255) String contentType,
                                @Min(1) long sizeBytes) { }

    private final ScormService scorm;
    private final ScormUploadService uploads;

    public ScormController(ScormService scorm, ScormUploadService uploads) {
        this.scorm = scorm;
        this.uploads = uploads;
    }

    /** Crea la actividad en borrador en la sección; {@code block} opcional (por defecto «Recursos de aprendizaje»). */
    @PostMapping("/sections/{sectionId}")
    public ResponseEntity<Created> create(@PathVariable UUID courseId, @PathVariable UUID sectionId, @RequestBody CreateSpec body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(scorm.create(courseId, sectionId, body));
    }

    /** La configuración y los paquetes, solo para el personal. */
    @GetMapping("/{itemId}")
    public ResponseEntity<ActivityView> get(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(scorm.get(courseId, itemId));
    }

    /** Cambia solo los campos enviados; {@code null} quita un valor opcional. */
    @PatchMapping("/{itemId}")
    public ResponseEntity<ActivityView> update(@PathVariable UUID courseId, @PathVariable UUID itemId, @RequestBody JsonNode body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(scorm.update(courseId, itemId, body));
    }

    /** Lleva una URL firmada: nunca se cachea. */
    @PostMapping("/{itemId}/package/upload")
    public ResponseEntity<UploadTicket> requestUpload(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                                      @Valid @RequestBody RequestUpload body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(uploads.requestUpload(courseId, itemId, body.filename(), body.contentType(), body.sizeBytes()));
    }

    /** Cierra la subida: el paquete queda en proceso (vigente o reemplazo) para el trabajo de fondo. */
    @PostMapping("/{itemId}/package/{assetId}/complete")
    public ResponseEntity<PackageView> complete(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID assetId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(uploads.complete(courseId, itemId, assetId));
    }
}
