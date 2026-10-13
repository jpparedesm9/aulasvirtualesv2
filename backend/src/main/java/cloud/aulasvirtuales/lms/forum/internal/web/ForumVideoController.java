package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.VideoSpaces;
import cloud.aulasvirtuales.lms.forum.internal.VideoSpaces.VideoSpace;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Comentarios en vídeo: resuelve (y crea al primer acceso) el espacio de un ítem de vídeo S3. Las reglas viven en {@link VideoSpaces}. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum/video")
@PreAuthorize("hasRole('USER')")
public class ForumVideoController {

    private final VideoSpaces videos;

    public ForumVideoController(VideoSpaces videos) { this.videos = videos; }

    @GetMapping("/by-item/{itemId}")
    public ResponseEntity<VideoSpace> byItem(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(videos.byItem(courseId, itemId));
    }
}
