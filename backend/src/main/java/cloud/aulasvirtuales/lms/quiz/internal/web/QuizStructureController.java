package cloud.aulasvirtuales.lms.quiz.internal.web;

import cloud.aulasvirtuales.lms.quiz.internal.StructureService;
import cloud.aulasvirtuales.lms.quiz.internal.StructureService.StructureView;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Estructura de un cuestionario: sus casillas fijas y al azar. Las reglas viven en {@link StructureService}. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/quizzes/{itemId}/structure")
@PreAuthorize("hasRole('USER')")
public class QuizStructureController {

    private final StructureService structure;

    public QuizStructureController(StructureService structure) { this.structure = structure; }

    @GetMapping
    public ResponseEntity<StructureView> get(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(structure.get(courseId, itemId));
    }

    /** Reemplaza la lista entera de casillas ({@code [{questionId?|randomCategoryId?, points?, page?}]}). */
    @PutMapping
    public ResponseEntity<StructureView> replace(@PathVariable UUID courseId, @PathVariable UUID itemId, @RequestBody JsonNode body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(structure.replace(courseId, itemId, body));
    }
}
