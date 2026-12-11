package cloud.aulasvirtuales.lms.designer.internal.web;

import cloud.aulasvirtuales.lms.designer.internal.DesignService;
import cloud.aulasvirtuales.lms.designer.internal.DesignViews.DesignView;
import cloud.aulasvirtuales.lms.designer.internal.web.DesignRequests.SaveDesign;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: DesignController
 *
 * The design draft of a unit (spec §5.7): read it and save its six fields. The rules live in {@link DesignService}. Never cached: the
 * draft is shared by everyone who can edit the course and the last save wins.
 */
@RestController
@RequestMapping("/api/tenant")
@PreAuthorize("hasRole('USER')")
public class DesignController {

    private final DesignService designs;

    public DesignController(DesignService designs) { this.designs = designs; }

    @GetMapping("/sections/{sectionId}/design")
    public ResponseEntity<DesignView> get(@PathVariable UUID sectionId) {
        return noStore(designs.get(sectionId));
    }

    @PutMapping("/sections/{sectionId}/design")
    public ResponseEntity<DesignView> save(@PathVariable UUID sectionId, @Valid @RequestBody SaveDesign body) {
        return noStore(designs.save(sectionId, body));
    }

    private static ResponseEntity<DesignView> noStore(DesignView view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }
}
