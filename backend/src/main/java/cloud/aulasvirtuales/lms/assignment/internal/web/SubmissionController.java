package cloud.aulasvirtuales.lms.assignment.internal.web;

import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.SubmissionView;
import cloud.aulasvirtuales.lms.assignment.internal.SubmissionService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Entrega del estudiante: crea o reemplaza su única entrega de la tarea. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/assignments/{itemId}")
@PreAuthorize("hasRole('USER')")
public class SubmissionController {

    private final SubmissionService submissions;

    public SubmissionController(SubmissionService submissions) { this.submissions = submissions; }

    @PutMapping("/submission")
    public ResponseEntity<SubmissionView> submit(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                                 @Valid @RequestBody AssignmentRequests.Submit body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(submissions.submit(courseId, itemId, body.text(), body.linkUrl(), body.assetIds()));
    }
}
