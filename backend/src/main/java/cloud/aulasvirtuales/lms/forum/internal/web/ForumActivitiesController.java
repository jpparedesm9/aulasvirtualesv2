package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.ActivityService;
import cloud.aulasvirtuales.lms.forum.internal.ActivityViews.ActivityView;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Actividades del foro de un curso: crear, resolver por ítem del material y editar (spec §5). Las reglas viven en {@link ActivityService}. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum/activities")
@PreAuthorize("hasRole('USER')")
public class ForumActivitiesController {

    private final ActivityService activities;

    public ForumActivitiesController(ActivityService activities) { this.activities = activities; }

    @PostMapping
    public ResponseEntity<ActivityView> create(@PathVariable UUID courseId, @RequestBody ActivityRequests.Create body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(activities.create(courseId, body.sectionId(), body.title(), body.prompt(), body.policy(), body.acceptAnswers(),
                        body.dueAt(), body.closeAt(), body.block()));
    }

    @GetMapping("/by-item/{itemId}")
    public ResponseEntity<ActivityView> byItem(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(activities.byItem(courseId, itemId));
    }

    @PutMapping("/{spaceId}")
    public ResponseEntity<ActivityView> update(@PathVariable UUID courseId, @PathVariable UUID spaceId, @RequestBody ActivityRequests.Update body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(activities.update(courseId, spaceId, body.title(), body.prompt(), body.acceptAnswers(), body.dueAt(), body.closeAt(),
                        body.policy()));
    }
}
