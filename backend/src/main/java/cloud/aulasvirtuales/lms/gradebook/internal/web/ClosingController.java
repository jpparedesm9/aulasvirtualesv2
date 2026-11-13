package cloud.aulasvirtuales.lms.gradebook.internal.web;

import cloud.aulasvirtuales.lms.gradebook.internal.ClosingService;
import cloud.aulasvirtuales.lms.gradebook.internal.ClosingService.CloseInput;
import cloud.aulasvirtuales.lms.gradebook.internal.ClosingService.ClosePreview;
import cloud.aulasvirtuales.lms.gradebook.internal.ClosingService.CloseResult;
import cloud.aulasvirtuales.lms.gradebook.internal.ClosingService.PeriodCloseInput;
import cloud.aulasvirtuales.lms.gradebook.internal.ClosingService.PeriodCloseResult;
import cloud.aulasvirtuales.lms.gradebook.internal.ClosingService.ReopenInput;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Cerrar y reabrir un bloque o las notas del curso ({@code course:update}) y un bloque en todos los cursos de un periodo ({@code
 * period:manage}). Permisos, periodo cerrado, versión y lo que impide cerrar los decide {@link ClosingService}.
 */
@RestController
@RequestMapping("/api/tenant")
@PreAuthorize("hasRole('USER')")
public class ClosingController {

    private static final String COURSE = "/courses/{courseId}/gradebook";

    private final ClosingService closing;

    public ClosingController(ClosingService closing) { this.closing = closing; }

    @GetMapping(COURSE + "/blocks/{categoryId}/close-preview")
    public ResponseEntity<ClosePreview> blockPreview(@PathVariable UUID courseId, @PathVariable UUID categoryId) {
        return noStore(closing.preview(courseId, categoryId));
    }

    @PostMapping(COURSE + "/blocks/{categoryId}/close")
    public ResponseEntity<CloseResult> closeBlock(@PathVariable UUID courseId, @PathVariable UUID categoryId,
                                                  @RequestBody(required = false) CloseInput body) {
        return noStore(closing.close(courseId, categoryId, body));
    }

    @PostMapping(COURSE + "/blocks/{categoryId}/reopen")
    public ResponseEntity<CloseResult> reopenBlock(@PathVariable UUID courseId, @PathVariable UUID categoryId,
                                                   @RequestBody(required = false) ReopenInput body) {
        return noStore(closing.reopen(courseId, categoryId, body));
    }

    @GetMapping(COURSE + "/close-preview")
    public ResponseEntity<ClosePreview> coursePreview(@PathVariable UUID courseId) {
        return noStore(closing.preview(courseId, null));
    }

    @PostMapping(COURSE + "/close")
    public ResponseEntity<CloseResult> closeCourse(@PathVariable UUID courseId, @RequestBody(required = false) CloseInput body) {
        return noStore(closing.close(courseId, null, body));
    }

    @PostMapping(COURSE + "/reopen")
    public ResponseEntity<CloseResult> reopenCourse(@PathVariable UUID courseId, @RequestBody(required = false) ReopenInput body) {
        return noStore(closing.reopen(courseId, null, body));
    }

    @PostMapping("/grading/periods/{periodId}/close-block")
    public ResponseEntity<PeriodCloseResult> closeBlockInPeriod(@PathVariable UUID periodId, @RequestBody(required = false) PeriodCloseInput body) {
        return noStore(closing.closeBlockInPeriod(periodId, body));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
