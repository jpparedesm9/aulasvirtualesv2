package cloud.aulasvirtuales.lms.quiz.internal.web;

import cloud.aulasvirtuales.lms.quiz.internal.AttemptService;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptService.MeView;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptService.Started;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptViews.AttemptView;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * El intento de un cuestionario: la vista del estudiante, empezar o retomar, responder con autoguardado por secuencia, marcar, enviar
 * y revisar; y la vista previa del personal. Las reglas viven en {@link AttemptService}. Nada se cachea (lleva respuestas y notas).
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/quizzes/{itemId}")
@PreAuthorize("hasRole('USER')")
public class AttemptController {

    /** Cuerpo de empezar: la clave de acceso, si el cuestionario la pide. */
    public record StartSpec(String password) { }

    private final AttemptService attempts;

    public AttemptController(AttemptService attempts) { this.attempts = attempts; }

    @GetMapping("/me")
    public ResponseEntity<MeView> me(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return ok(attempts.me(courseId, itemId));
    }

    /** 201 con el intento nuevo, o 200 con el que ya estaba en curso. */
    @PostMapping("/attempts")
    public ResponseEntity<Map<String, UUID>> start(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                                   @RequestBody(required = false) StartSpec body) {
        return started(attempts.start(courseId, itemId, body == null ? null : body.password()));
    }

    /** Vista previa del personal: 201 nueva, 200 la que estaba en curso. */
    @PostMapping("/preview")
    public ResponseEntity<Map<String, UUID>> preview(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return started(attempts.preview(courseId, itemId));
    }

    @GetMapping("/attempts/{attemptId}")
    public ResponseEntity<AttemptView> get(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID attemptId) {
        return ok(attempts.get(courseId, itemId, attemptId));
    }

    /** {@code {response, seq}}: 204, 409 {@code QUIZ_STALE_ANSWER} (con la respuesta y la secuencia actuales) o {@code QUIZ_ATTEMPT_CLOSED}. */
    @PutMapping("/attempts/{attemptId}/answers/{position}")
    public ResponseEntity<Void> answer(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID attemptId,
                                       @PathVariable int position, @RequestBody JsonNode body) {
        attempts.answer(courseId, itemId, attemptId, position, body);
        return ResponseEntity.noContent().build();
    }

    /** {@code {flagged}}: marcar o desmarcar la pregunta para revisar. */
    @PutMapping("/attempts/{attemptId}/flags/{position}")
    public ResponseEntity<Void> flag(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID attemptId,
                                     @PathVariable int position, @RequestBody JsonNode body) {
        attempts.flag(courseId, itemId, attemptId, position, body);
        return ResponseEntity.noContent().build();
    }

    /** Idempotente: devuelve la revisión. */
    @PostMapping("/attempts/{attemptId}/submit")
    public ResponseEntity<AttemptView> submit(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID attemptId) {
        return ok(attempts.submit(courseId, itemId, attemptId));
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static ResponseEntity<Map<String, UUID>> started(Started s) {
        return ResponseEntity.status(s.created() ? HttpStatus.CREATED : HttpStatus.OK).cacheControl(CacheControl.noStore())
                .body(Map.of("attemptId", s.attemptId()));
    }
}
