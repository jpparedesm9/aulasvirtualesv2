package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.ForumAccess;
import cloud.aulasvirtuales.lms.forum.internal.SpaceInfo;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Estado del espacio del foro y permisos del llamante; solo proyecta el {@code Ctx} de {@link ForumAccess#requireView}. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum")
@PreAuthorize("hasRole('USER')")
public class ForumSpaceController {

    private final ForumAccess access;

    public ForumSpaceController(ForumAccess access) { this.access = access; }

    @GetMapping({"/space", ForumRoutes.SPACE + "/space"})
    public ResponseEntity<SpaceInfo> space(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SpaceInfo.of(access.requireView(ForumRoutes.ref(courseId, spaceId))));
    }
}
