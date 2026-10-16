package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.FeedService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** El enlace de suscripción al calendario del usuario actual: generarlo (o rotarlo), ver si existe y desactivarlo. El token solo sale del POST. */
@RestController
@PreAuthorize("hasRole('USER')")
public class CalendarFeedController {
    private final FeedService feed;
    public CalendarFeedController(FeedService feed) { this.feed = feed; }

    @PostMapping("/api/tenant/calendar/feed")
    public ResponseEntity<FeedService.Created> create() {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(feed.create());
    }

    @GetMapping("/api/tenant/calendar/feed")
    public ResponseEntity<FeedService.Status> status() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(feed.status());
    }

    @DeleteMapping("/api/tenant/calendar/feed")
    public ResponseEntity<Void> revoke() {
        feed.revoke();
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
