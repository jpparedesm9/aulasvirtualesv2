package cloud.aulasvirtuales.lms.gamification.internal.web;

import cloud.aulasvirtuales.lms.gamification.internal.BadgeService;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Insignias propias y vista del docente (spec §6). Las reglas viven en {@link BadgeService}. */
@RestController
@RequestMapping("/api/tenant")
@PreAuthorize("hasRole('USER')")
public class GamificationController {

    private final BadgeService badges;

    public GamificationController(BadgeService badges) { this.badges = badges; }

    @GetMapping("/gamification/me/badges")
    public ResponseEntity<BadgeService.Mine> mine() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(badges.mine());
    }

    @GetMapping("/courses/{courseId}/gamification/students")
    public ResponseEntity<BadgeService.Students> students(@PathVariable UUID courseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(badges.students(courseId));
    }
}
