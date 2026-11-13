package cloud.aulasvirtuales.lms.gradebook.internal.web;

import cloud.aulasvirtuales.lms.gradebook.internal.GradebookReader;
import cloud.aulasvirtuales.lms.gradebook.internal.GradebookReader.GridView;
import cloud.aulasvirtuales.lms.gradebook.internal.GradebookReader.MyGrades;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Libro de un curso: la cuadrícula del docente ({@code assignment:grade} o {@code grades:viewall}) y «Mis notas» del estudiante. Los
 * permisos los decide {@link GradebookReader}.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/gradebook")
@PreAuthorize("hasRole('USER')")
public class GradebookController {

    private final GradebookReader reader;

    public GradebookController(GradebookReader reader) { this.reader = reader; }

    /** {@code group}: ausente, {@code none} o un paralelo; {@code q}: búsqueda; {@code page}: desde 0, de 50 filas. */
    @GetMapping
    public ResponseEntity<GridView> grid(@PathVariable UUID courseId, @RequestParam(required = false) String group,
                                         @RequestParam(required = false) String q, @RequestParam(required = false) Integer page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reader.grid(courseId, group, q, page));
    }

    @GetMapping("/me")
    public ResponseEntity<MyGrades> mine(@PathVariable UUID courseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reader.mine(courseId));
    }
}
