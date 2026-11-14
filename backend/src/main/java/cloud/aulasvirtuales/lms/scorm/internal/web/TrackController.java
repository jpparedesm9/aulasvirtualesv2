package cloud.aulasvirtuales.lms.scorm.internal.web;

import cloud.aulasvirtuales.lms.scorm.internal.TrackService;
import cloud.aulasvirtuales.lms.scorm.internal.TrackService.CommitResult;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * El seguimiento de un módulo: un {@code PUT} por {@code commit} de la contenedora ({@code {seq, changes, terminate}}), nunca por
 * {@code SetValue}. Un {@code seq} viejo responde 409 {@code SCORM_STALE_COMMIT} con el estado del servidor. Las reglas viven en
 * {@link TrackService}.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/scorm/{itemId}/attempts/{attemptId}/scos/{scoId}")
@PreAuthorize("hasRole('USER')")
public class TrackController {

    private final TrackService tracks;

    public TrackController(TrackService tracks) {
        this.tracks = tracks;
    }

    @PutMapping
    public ResponseEntity<CommitResult> commit(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID attemptId,
                                               @PathVariable UUID scoId, @RequestBody JsonNode body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(tracks.commit(courseId, itemId, attemptId, scoId, body));
    }
}
