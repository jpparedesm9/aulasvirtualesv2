package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.EventService;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Eventos del calendario: de curso (quien edita el curso) y de institución (`event:manage`). Las reglas viven en el servicio. */
@RestController
@PreAuthorize("hasRole('USER')")
public class EventController {
    private final EventService events;
    public EventController(EventService events) { this.events = events; }

    @PostMapping("/api/tenant/courses/{courseId}/events")
    public ResponseEntity<EventView> createInCourse(@PathVariable UUID courseId, @Valid @RequestBody EventRequests.Create body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(events.create(body.toSpec(courseId)));
    }
    @PostMapping("/api/tenant/events")
    public ResponseEntity<EventView> createInInstitution(@Valid @RequestBody EventRequests.Create body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(events.create(body.toSpec(null)));
    }
    @GetMapping("/api/tenant/events/{id}")
    public ResponseEntity<EventView> get(@PathVariable UUID id) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(events.get(id)); }
    @PatchMapping("/api/tenant/events/{id}")
    public ResponseEntity<EventView> update(@PathVariable UUID id, @Valid @RequestBody EventRequests.Update body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(events.update(id, body.toSpec()));
    }
    @DeleteMapping("/api/tenant/events/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) { events.delete(id); return ResponseEntity.noContent().build(); }
}
