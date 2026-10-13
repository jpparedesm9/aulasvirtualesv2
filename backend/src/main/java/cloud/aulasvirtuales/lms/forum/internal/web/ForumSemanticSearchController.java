package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.SemanticSearchService;
import cloud.aulasvirtuales.lms.forum.internal.SemanticSearchService.SemanticPage;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Búsqueda por significado del foro (spec §6); controlador delgado como {@link ForumSearchController}: el acceso al curso (404),
 * la validación de {@code q} (422), la visibilidad y los estados {@code OK|NOT_READY|UNAVAILABLE} se deciden en
 * {@link SemanticSearchService}.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum")
@PreAuthorize("hasRole('USER')")
public class ForumSemanticSearchController {

    private final SemanticSearchService search;

    public ForumSemanticSearchController(SemanticSearchService search) { this.search = search; }

    @GetMapping({"/search/semantic", ForumRoutes.SPACE + "/search/semantic"})
    public SemanticPage search(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId,
                               @RequestParam(required = false) String q) {
        return search.search(ForumRoutes.ref(courseId, spaceId), q);
    }
}
