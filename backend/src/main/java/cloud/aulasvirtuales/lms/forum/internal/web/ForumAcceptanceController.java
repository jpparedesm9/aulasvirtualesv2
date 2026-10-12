package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.AcceptanceService;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.PostView;
import cloud.aulasvirtuales.lms.forum.internal.SpaceRef;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Respuesta aceptada de un tema (spec §5). Solo existe en espacios de actividad, así que la ruta lleva siempre el {@code spaceId}
 * (no hay variante del muro); controlador delgado: las reglas viven en {@link AcceptanceService}.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum")
@PreAuthorize("hasRole('USER')")
public class ForumAcceptanceController {

    private final AcceptanceService acceptance;

    public ForumAcceptanceController(AcceptanceService acceptance) { this.acceptance = acceptance; }

    @PutMapping(ForumRoutes.SPACE + "/topics/{topicId}/accepted")
    public PostView accept(@PathVariable UUID courseId, @PathVariable UUID spaceId, @PathVariable UUID topicId,
                           @RequestBody ForumRequests.AcceptAnswer body) {
        return acceptance.accept(SpaceRef.of(courseId, spaceId), topicId, body.postId());
    }

    @DeleteMapping(ForumRoutes.SPACE + "/topics/{topicId}/accepted")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID courseId, @PathVariable UUID spaceId, @PathVariable UUID topicId) {
        acceptance.remove(SpaceRef.of(courseId, spaceId), topicId);
    }
}
