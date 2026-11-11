package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.ParticipationService;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Informe de participación de una actividad del foro y su exportación CSV (spec §5). Las reglas viven en {@link ParticipationService}. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum/activities/{spaceId}")
@PreAuthorize("hasRole('USER')")
public class ForumParticipationController {

    private static final MediaType CSV = MediaType.parseMediaType("text/csv;charset=UTF-8");

    private final ParticipationService participation;

    public ForumParticipationController(ParticipationService participation) { this.participation = participation; }

    @GetMapping("/participation")
    public ResponseEntity<ParticipationService.Page> report(@PathVariable UUID courseId, @PathVariable UUID spaceId,
                                                            @RequestParam(required = false) String group,
                                                            @RequestParam(required = false) String cursor,
                                                            @RequestParam(required = false) Integer limit) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(participation.page(courseId, spaceId, group, cursor, limit));
    }

    @GetMapping("/participation.csv")
    public ResponseEntity<byte[]> csv(@PathVariable UUID courseId, @PathVariable UUID spaceId,
                                      @RequestParam(required = false) String group) {
        ParticipationService.CsvExport export = participation.csv(courseId, spaceId, group);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(CSV)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(export.filename()).build().toString())
                .body(export.content());
    }
}
