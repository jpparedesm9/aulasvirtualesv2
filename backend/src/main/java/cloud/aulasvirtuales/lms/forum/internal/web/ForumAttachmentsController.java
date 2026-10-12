package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.ForumAttachmentService;
import cloud.aulasvirtuales.lms.forum.internal.ForumAttachmentService.Completed;
import cloud.aulasvirtuales.lms.forum.internal.web.ForumRequests.RequestAttachmentUpload;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Subida de adjuntos del foro (spec §6): el navegador hace el PUT a S3 con el ticket y después cierra la subida. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum")
@PreAuthorize("hasRole('USER')")
public class ForumAttachmentsController {

    private final ForumAttachmentService attachments;

    public ForumAttachmentsController(ForumAttachmentService attachments) { this.attachments = attachments; }

    /** Lleva una URL firmada: nunca se cachea. */
    @PostMapping({"/attachments", ForumRoutes.SPACE + "/attachments"})
    public ResponseEntity<UploadTicket> requestUpload(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @Valid @RequestBody RequestAttachmentUpload b) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(attachments.requestUpload(ForumRoutes.ref(courseId, spaceId), b.filename(), b.contentType(), b.sizeBytes()));
    }

    @PostMapping({"/attachments/{assetId}/complete", ForumRoutes.SPACE + "/attachments/{assetId}/complete"})
    public Completed complete(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID assetId) {
        return attachments.complete(ForumRoutes.ref(courseId, spaceId), assetId);
    }
}
