package cloud.aulasvirtuales.lms.designer.internal.web;

import cloud.aulasvirtuales.lms.designer.internal.DesignerAccessStore;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: DesignerAvailabilityController
 *
 * Tells any signed-in user of the institution whether the platform turned the class designer on for it. It is never cached: the
 * switch can change at any moment.
 */
@RestController
@PreAuthorize("hasRole('USER')")
public class DesignerAvailabilityController {

    /** Whether the class designer is on for the institution. */
    public record Availability(boolean enabled) { }

    private final DesignerAccessStore access;

    public DesignerAvailabilityController(DesignerAccessStore access) { this.access = access; }

    @GetMapping("/api/tenant/designer/availability")
    public ResponseEntity<Availability> availability() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Availability(access.isEnabled()));
    }
}
