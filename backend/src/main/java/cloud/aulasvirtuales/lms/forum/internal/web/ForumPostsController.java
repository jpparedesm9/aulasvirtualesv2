package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.ForumPostService;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.PostView;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Editar, borrar y reaccionar a mensajes del foro (spec §6); controlador delgado como {@link ForumController}. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum")
@PreAuthorize("hasRole('USER')")
public class ForumPostsController {

    private final ForumPostService posts;

    public ForumPostsController(ForumPostService posts) { this.posts = posts; }

    @PutMapping({"/posts/{id}", ForumRoutes.SPACE + "/posts/{id}"})
    public PostView edit(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id, @RequestBody ForumRequests.EditPost body) {
        return posts.edit(ForumRoutes.ref(courseId, spaceId), id, body.body());
    }

    @DeleteMapping({"/posts/{id}", ForumRoutes.SPACE + "/posts/{id}"})
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id) { posts.delete(ForumRoutes.ref(courseId, spaceId), id); }

    @PutMapping({"/posts/{id}/reaction", ForumRoutes.SPACE + "/posts/{id}/reaction"})
    public PostView react(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id, @RequestBody ForumRequests.SetReaction body) {
        return posts.react(ForumRoutes.ref(courseId, spaceId), id, body.kind());
    }

    @DeleteMapping({"/posts/{id}/reaction", ForumRoutes.SPACE + "/posts/{id}/reaction"})
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unreact(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id) { posts.unreact(ForumRoutes.ref(courseId, spaceId), id); }
}
