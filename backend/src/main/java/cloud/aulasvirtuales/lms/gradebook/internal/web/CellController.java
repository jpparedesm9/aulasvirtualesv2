package cloud.aulasvirtuales.lms.gradebook.internal.web;

import cloud.aulasvirtuales.lms.gradebook.internal.CellService;
import cloud.aulasvirtuales.lms.gradebook.internal.CellService.CellInput;
import cloud.aulasvirtuales.lms.gradebook.internal.CellService.CellView;
import cloud.aulasvirtuales.lms.gradebook.internal.CellService.ExemptInput;
import cloud.aulasvirtuales.lms.gradebook.internal.CellService.HistoryEntry;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Celdas del libro de un curso: calificar (manual o cualitativo), exonerar (cualquier ítem) y el historial de una celda. Permisos, periodo
 * cerrado, bloque cerrado y versión los decide {@link CellService}.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/gradebook/cells")
@PreAuthorize("hasRole('USER')")
public class CellController {

    private final CellService cells;

    public CellController(CellService cells) { this.cells = cells; }

    @PutMapping
    public ResponseEntity<CellView> grade(@PathVariable UUID courseId, @RequestBody CellInput body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(cells.grade(courseId, body));
    }

    @PutMapping("/exempt")
    public ResponseEntity<CellView> exempt(@PathVariable UUID courseId, @RequestBody ExemptInput body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(cells.exempt(courseId, body));
    }

    @GetMapping("/history")
    public ResponseEntity<List<HistoryEntry>> history(@PathVariable UUID courseId, @RequestParam(required = false) UUID ref,
                                                      @RequestParam(required = false) UUID userId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(cells.history(courseId, ref, userId));
    }
}
