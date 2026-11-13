package cloud.aulasvirtuales.lms.quiz.internal.web;

import cloud.aulasvirtuales.lms.quiz.internal.QuizService;
import cloud.aulasvirtuales.lms.quiz.internal.QuizService.CreateSpec;
import cloud.aulasvirtuales.lms.quiz.internal.QuizService.QuizView;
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

/** Cuestionarios de un curso: crear y configurar (docente). Las reglas viven en {@link QuizService}. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/quizzes")
@PreAuthorize("hasRole('USER')")
public class QuizController {

    private final QuizService quizzes;

    public QuizController(QuizService quizzes) { this.quizzes = quizzes; }

    /** Crea el cuestionario en borrador en la sección; {@code block} opcional (por defecto «Evaluación»). */
    @PostMapping("/sections/{sectionId}")
    public ResponseEntity<QuizView> create(@PathVariable UUID courseId, @PathVariable UUID sectionId, @RequestBody CreateSpec body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(quizzes.create(courseId, sectionId, body));
    }

    /** La configuración, solo para el personal (lleva la clave de acceso): nunca se cachea. */
    @GetMapping("/{itemId}")
    public ResponseEntity<QuizView> get(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(quizzes.get(courseId, itemId));
    }

    /** Cambia solo los campos enviados; {@code null} quita un valor opcional. */
    @PatchMapping("/{itemId}")
    public ResponseEntity<QuizView> update(@PathVariable UUID courseId, @PathVariable UUID itemId, @RequestBody JsonNode body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(quizzes.update(courseId, itemId, body));
    }
}
