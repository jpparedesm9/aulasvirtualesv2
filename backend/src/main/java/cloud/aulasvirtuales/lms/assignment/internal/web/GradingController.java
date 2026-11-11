package cloud.aulasvirtuales.lms.assignment.internal.web;

import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.SubmissionDetail;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.SubmissionPage;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.SubmissionView;
import cloud.aulasvirtuales.lms.assignment.internal.GradingService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Panel de entregas del docente: listar, ver una entrega, calificar y devolver. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/assignments/{itemId}/submissions")
@PreAuthorize("hasRole('USER')")
public class GradingController {

    private final GradingService grading;

    public GradingController(GradingService grading) { this.grading = grading; }

    @GetMapping
    public ResponseEntity<SubmissionPage> list(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                               @RequestParam(required = false) String status,
                                               @RequestParam(required = false) String group,
                                               @RequestParam(required = false) String cursor,
                                               @RequestParam(required = false) Integer limit) {
        return noStore(grading.list(courseId, itemId, status, group, cursor, limit));
    }

    @GetMapping("/{userId}")
    public ResponseEntity<SubmissionDetail> detail(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID userId) {
        return noStore(grading.detail(courseId, itemId, userId));
    }

    @PutMapping("/{userId}/grade")
    public ResponseEntity<SubmissionView> grade(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID userId,
                                                @Valid @RequestBody AssignmentRequests.Grade body) {
        return noStore(grading.grade(courseId, itemId, userId, body.points(), body.feedback()));
    }

    @DeleteMapping("/{userId}/grade")
    public ResponseEntity<SubmissionView> returnSubmission(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                                           @PathVariable UUID userId) {
        return noStore(grading.returnSubmission(courseId, itemId, userId));
    }

    private static <T> ResponseEntity<T> noStore(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}
