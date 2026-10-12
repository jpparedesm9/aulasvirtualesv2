package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.ForumPostService;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.PostView;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Editar, borrar y reaccionar a mensajes del foro (spec §6); controlador delgado como {@link ForumController}. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum/posts/{id}")
@PreAuthorize("hasRole('USER')")
public class ForumPostsController {

    private final ForumPostService posts;

    public ForumPostsController(ForumPostService posts) { this.posts = posts; }

    @PutMapping
    public PostView edit(@PathVariable UUID courseId, @PathVariable UUID id, @RequestBody ForumRequests.EditPost body) {
        return posts.edit(courseId, id, body.body());
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID courseId, @PathVariable UUID id) { posts.delete(courseId, id); }

    @PutMapping("/reaction")
    public PostView react(@PathVariable UUID courseId, @PathVariable UUID id, @RequestBody ForumRequests.SetReaction body) {
        return posts.react(courseId, id, body.kind());
    }

    @DeleteMapping("/reaction")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unreact(@PathVariable UUID courseId, @PathVariable UUID id) { posts.unreact(courseId, id); }
}
