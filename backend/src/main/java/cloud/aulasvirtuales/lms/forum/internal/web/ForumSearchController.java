package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.ForumSearchService;
import cloud.aulasvirtuales.lms.forum.internal.ForumSearchService.SearchPage;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Búsqueda de texto completo del foro (spec §6); controlador delgado como {@link ForumController}: el acceso al curso (404), la
 * validación de {@code q} y del cursor (422) y la regla de lo oculto se aplican en {@link ForumSearchService}.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum")
@PreAuthorize("hasRole('USER')")
public class ForumSearchController {

    private final ForumSearchService search;

    public ForumSearchController(ForumSearchService search) { this.search = search; }

    @GetMapping({"/search", ForumRoutes.SPACE + "/search"})
    public SearchPage search(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @RequestParam(required = false) String q,
                             @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        return search.search(ForumRoutes.ref(courseId, spaceId), q, cursor, limit);
    }
}
