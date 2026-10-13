package cloud.aulasvirtuales.lms.material.internal.web;

import cloud.aulasvirtuales.lms.material.internal.ProgressService;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.CourseProgress;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.ItemState;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.ParticipantProgress;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Progreso del estudiante en el material del curso. La autorización la decide el servicio. */
@RestController
@RequestMapping("/api/tenant")
public class ProgressController {

    public record Beat(@Min(0) @Max(120) int deltaSeconds, @Min(0) @Max(86_400) int position, @Min(1) @Max(86_400) Integer duration) { }

    private final ProgressService progress;

    public ProgressController(ProgressService progress) { this.progress = progress; }

    @PutMapping("/courses/{courseId}/items/{itemId}/progress")
    public ResponseEntity<ItemState> beat(@PathVariable UUID courseId, @PathVariable UUID itemId, @Valid @RequestBody Beat b) {
        return noStore(progress.beat(courseId, itemId, b.deltaSeconds(), b.position(), b.duration()));
    }

    @PostMapping("/courses/{courseId}/items/{itemId}/progress/complete")
    public ResponseEntity<ItemState> complete(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return noStore(progress.complete(courseId, itemId));
    }

    @DeleteMapping("/courses/{courseId}/items/{itemId}/progress/complete")
    public ResponseEntity<ItemState> uncomplete(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return noStore(progress.uncomplete(courseId, itemId));
    }

    @GetMapping("/courses/{courseId}/progress")
    public ResponseEntity<CourseProgress> mine(@PathVariable UUID courseId) {
        return noStore(progress.mine(courseId));
    }

    /** {@code userIds}: ids separados por comas (máx. 100) de la página de Participantes que se está viendo. */
    @GetMapping("/courses/{courseId}/progress/participants")
    public ResponseEntity<List<ParticipantProgress>> participants(@PathVariable UUID courseId, @RequestParam String userIds) {
        List<UUID> ids;
        try {
            ids = Arrays.stream(userIds.split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(UUID::fromString).toList();
        } catch (IllegalArgumentException e) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
        return noStore(progress.participants(courseId, ids));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
