package cloud.aulasvirtuales.lms.gradebook.internal.web;

import cloud.aulasvirtuales.lms.gradebook.internal.StructureService;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.CategoryInput;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.CategoryMove;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.CategoryUpdate;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.ItemInput;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.Leave;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.ItemMove;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.ItemUpdate;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.StructureView;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.WeightsInput;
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
 * Estructura del libro de un curso. Cada escritura devuelve la estructura completa ya actualizada; los permisos y el periodo cerrado los
 * decide {@link StructureService}.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/gradebook/structure")
@PreAuthorize("hasRole('USER')")
public class StructureController {

    public record PublicationBody(Boolean published) { }

    private final StructureService structure;

    public StructureController(StructureService structure) { this.structure = structure; }

    @GetMapping
    public ResponseEntity<StructureView> get(@PathVariable UUID courseId) { return noStore(HttpStatus.OK, structure.structure(courseId)); }

    @PostMapping("/categories")
    public ResponseEntity<StructureView> createCategory(@PathVariable UUID courseId, @RequestBody CategoryInput body) {
        return noStore(HttpStatus.CREATED, structure.createCategory(courseId, body));
    }

    @PutMapping("/categories/{id}")
    public ResponseEntity<StructureView> updateCategory(@PathVariable UUID courseId, @PathVariable UUID id, @RequestBody CategoryUpdate body) {
        return noStore(HttpStatus.OK, structure.updateCategory(courseId, id, body));
    }

    @PutMapping("/categories/{id}/move")
    public ResponseEntity<StructureView> moveCategory(@PathVariable UUID courseId, @PathVariable UUID id, @RequestBody CategoryMove body) {
        return noStore(HttpStatus.OK, structure.moveCategory(courseId, id, body));
    }

    @DeleteMapping("/categories/{id}")
    public ResponseEntity<StructureView> deleteCategory(@PathVariable UUID courseId, @PathVariable UUID id, @RequestBody(required = false) Leave body) {
        return noStore(HttpStatus.OK, structure.deleteCategory(courseId, id, body));
    }

    @PostMapping("/items")
    public ResponseEntity<StructureView> createItem(@PathVariable UUID courseId, @RequestBody ItemInput body) {
        return noStore(HttpStatus.CREATED, structure.createItem(courseId, body));
    }

    @PutMapping("/items/{id}")
    public ResponseEntity<StructureView> updateItem(@PathVariable UUID courseId, @PathVariable UUID id, @RequestBody ItemUpdate body) {
        return noStore(HttpStatus.OK, structure.updateItem(courseId, id, body));
    }

    @DeleteMapping("/items/{id}")
    public ResponseEntity<StructureView> deleteItem(@PathVariable UUID courseId, @PathVariable UUID id, @RequestBody(required = false) Leave body) {
        return noStore(HttpStatus.OK, structure.deleteItem(courseId, id, body));
    }

    /** {@code id}: la fila del ítem o, para una tarea que aún no la tiene, la propia tarea. */
    @PutMapping("/items/{id}/move")
    public ResponseEntity<StructureView> moveItem(@PathVariable UUID courseId, @PathVariable UUID id, @RequestBody ItemMove body) {
        return noStore(HttpStatus.OK, structure.moveItem(courseId, id, body));
    }

    @PutMapping("/items/{id}/publication")
    public ResponseEntity<StructureView> publication(@PathVariable UUID courseId, @PathVariable UUID id, @RequestBody PublicationBody body) {
        return noStore(HttpStatus.OK, structure.setPublished(courseId, id, body.published()));
    }

    @PutMapping("/weights")
    public ResponseEntity<StructureView> weights(@PathVariable UUID courseId, @RequestBody WeightsInput body) {
        return noStore(HttpStatus.OK, structure.setWeights(courseId, body));
    }

    @PostMapping("/template/apply")
    public ResponseEntity<StructureView> applyTemplate(@PathVariable UUID courseId) {
        return noStore(HttpStatus.OK, structure.applyTemplate(courseId));
    }

    private static ResponseEntity<StructureView> noStore(HttpStatus status, StructureView body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }
}
