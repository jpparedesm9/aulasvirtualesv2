package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.RecordingPublisher;
import cloud.aulasvirtuales.lms.calendar.internal.RecordingPublisher.RecordingView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Grabaciones de un evento, solo para quien lo edita. La URL de reproducción está firmada: nunca se cachea ni se registra. */
@RestController
@PreAuthorize("hasRole('USER')")
public class EventRecordingController {
    /** {@code sectionId} nulo = la unidad del evento. */
    public record PublishBody(UUID sectionId, @NotBlank(message = "{validation.required}") @Size(max = 200) String title) { }
    public record Published(UUID itemId) { }
    /** Spring MVC escribe el valor devuelto en el log (DEBUG): la URL firmada no puede salir en el texto del registro. */
    public record Playback(String url, Instant expiresAt) {
        @Override
        public String toString() { return "Playback[url=****, expiresAt=" + expiresAt + "]"; }
    }

    private final RecordingPublisher recordings;
    public EventRecordingController(RecordingPublisher recordings) { this.recordings = recordings; }

    @GetMapping("/api/tenant/events/{id}/recordings")
    public ResponseEntity<List<RecordingView>> list(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(recordings.list(id));
    }

    @GetMapping("/api/tenant/events/{id}/recordings/{rid}/playback")
    public ResponseEntity<Playback> playback(@PathVariable UUID id, @PathVariable UUID rid) {
        var stream = recordings.playback(id, rid);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Playback(stream.url(), stream.expiresAt()));
    }

    @PostMapping("/api/tenant/events/{id}/recordings/{rid}/publish")
    public ResponseEntity<Published> publish(@PathVariable UUID id, @PathVariable UUID rid, @Valid @RequestBody PublishBody body) {
        UUID itemId = recordings.publish(id, rid, body.sectionId(), body.title());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(new Published(itemId));
    }

    @DeleteMapping("/api/tenant/events/{id}/recordings/{rid}")
    public ResponseEntity<Void> delete(@PathVariable UUID id, @PathVariable UUID rid) {
        recordings.delete(id, rid);
        return ResponseEntity.noContent().build();
    }
}
