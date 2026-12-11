package cloud.aulasvirtuales.lms.designer.internal.web;

import cloud.aulasvirtuales.lms.designer.internal.DesignService;
import cloud.aulasvirtuales.lms.designer.internal.DesignViews.DesignView;
import cloud.aulasvirtuales.lms.designer.internal.web.DesignRequests.AddSource;
import cloud.aulasvirtuales.lms.designer.internal.web.DesignRequests.SaveDesign;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: DesignController
 *
 * The design draft of a unit (spec §5.7): read it, save its six fields, and add or remove its pasted-text sources. The rules live in {@link DesignService}. Never cached: the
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

    @PostMapping("/sections/{sectionId}/design/sources")
    public ResponseEntity<DesignView> addSource(@PathVariable UUID sectionId, @Valid @RequestBody AddSource body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(designs.addSource(sectionId, body));
    }

    @DeleteMapping("/sections/{sectionId}/design/sources/{sourceId}")
    public ResponseEntity<DesignView> removeSource(@PathVariable UUID sectionId, @PathVariable UUID sourceId) {
        return noStore(designs.removeSource(sectionId, sourceId));
    }

    private static ResponseEntity<DesignView> noStore(DesignView view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }
}
