package cloud.aulasvirtuales.lms.assignment.internal.web;

import cloud.aulasvirtuales.lms.assignment.internal.AssignmentService;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentService.Limits;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentUploadService;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentUploadService.Completed;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.AssignmentView;
import cloud.aulasvirtuales.lms.assignment.internal.web.AssignmentRequests.RequestUpload;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import jakarta.validation.Valid;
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

/** Tareas de un curso: configuración (docente) y subida de los archivos de la entrega (estudiante). Las reglas viven en los servicios. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/assignments")
@PreAuthorize("hasRole('USER')")
public class AssignmentController {

    private final AssignmentService assignments;
    private final AssignmentUploadService uploads;

    public AssignmentController(AssignmentService assignments, AssignmentUploadService uploads) {
        this.assignments = assignments;
        this.uploads = uploads;
    }

    @PostMapping("/sections/{sectionId}")
    public ResponseEntity<AssignmentView> create(@PathVariable UUID courseId, @PathVariable UUID sectionId,
                                                 @Valid @RequestBody AssignmentRequests.Create body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(assignments.create(courseId, sectionId, body.toSpec(), body.block()));
    }

    /** El tope por archivo que el servidor aceptará al configurar una tarea (para el diálogo del docente). */
    @GetMapping("/limits")
    public ResponseEntity<Limits> limits(@PathVariable UUID courseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(assignments.limits(courseId));
    }

    @GetMapping("/{itemId}")
    public ResponseEntity<AssignmentView> get(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(assignments.get(courseId, itemId));
    }

    @PatchMapping("/{itemId}")
    public ResponseEntity<AssignmentView> update(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                                 @Valid @RequestBody AssignmentRequests.Update body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(assignments.update(courseId, itemId, body.toSpec()));
    }

    /** Lleva una URL firmada: nunca se cachea. */
    @PostMapping("/{itemId}/attachments")
    public ResponseEntity<UploadTicket> requestUpload(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                                      @Valid @RequestBody RequestUpload body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(uploads.requestUpload(courseId, itemId, body.filename(), body.contentType(), body.sizeBytes()));
    }

    @PostMapping("/{itemId}/attachments/{assetId}/complete")
    public ResponseEntity<Completed> complete(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID assetId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(uploads.complete(courseId, itemId, assetId));
    }
}
