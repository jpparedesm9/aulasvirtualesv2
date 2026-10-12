package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.ForumTopicService;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.PostView;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.TopicPage;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.TopicView;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Comunidad del curso (spec §6). Controlador delgado: el acceso al curso (404 para quien no puede ver su foro) y las reglas
 * de contenido se comprueban en el servicio. Las cuentas de plataforma (sin el rol USER) reciben 403.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum")
@PreAuthorize("hasRole('USER')")
public class ForumController {

    private final ForumTopicService topics;

    public ForumController(ForumTopicService topics) { this.topics = topics; }

    @GetMapping("/topics")
    public TopicPage list(@PathVariable UUID courseId, @RequestParam(required = false) String category,
                          @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        return topics.list(courseId, category, cursor, limit);
    }

    @PostMapping("/topics")
    @ResponseStatus(HttpStatus.CREATED)
    public TopicView create(@PathVariable UUID courseId, @RequestBody ForumRequests.CreateTopic body) {
        return topics.create(courseId, body.category(), body.title(), body.body(), body.attachmentIds());
    }

    @GetMapping("/topics/{topicId}")
    public TopicView open(@PathVariable UUID courseId, @PathVariable UUID topicId, @RequestParam(required = false) String cursor,
                          @RequestParam(required = false) Integer limit) {
        return topics.open(courseId, topicId, cursor, limit);
    }

    @PostMapping("/topics/{topicId}/posts")
    @ResponseStatus(HttpStatus.CREATED)
    public PostView reply(@PathVariable UUID courseId, @PathVariable UUID topicId, @RequestBody ForumRequests.Reply body) {
        return topics.reply(courseId, topicId, body.parentId(), body.body(), body.attachmentIds());
    }
}
