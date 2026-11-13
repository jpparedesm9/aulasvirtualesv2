package cloud.aulasvirtuales.lms.quiz.internal.web;

import cloud.aulasvirtuales.lms.quiz.internal.OverrideService;
import cloud.aulasvirtuales.lms.quiz.internal.OverrideService.OverrideView;
import java.util.List;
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
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Excepciones por estudiante de un cuestionario ({@code course:update}). Las reglas viven en {@link OverrideService}. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/quizzes/{itemId}/overrides")
@PreAuthorize("hasRole('USER')")
public class QuizOverrideController {

    private final OverrideService overrides;

    public QuizOverrideController(OverrideService overrides) { this.overrides = overrides; }

    @GetMapping
    public ResponseEntity<List<OverrideView>> list(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(overrides.list(courseId, itemId));
    }

    @GetMapping("/{userId}")
    public ResponseEntity<OverrideView> get(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID userId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(overrides.get(courseId, itemId, userId));
    }

    /** Crea o reemplaza entera la excepción; los campos que no vienen se heredan del cuestionario. */
    @PutMapping("/{userId}")
    public ResponseEntity<OverrideView> put(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID userId,
                                            @RequestBody JsonNode body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(overrides.put(courseId, itemId, userId, body));
    }

    @DeleteMapping("/{userId}")
    public ResponseEntity<Void> delete(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID userId) {
        overrides.delete(courseId, itemId, userId);
        return ResponseEntity.noContent().build();
    }
}
