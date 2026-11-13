package cloud.aulasvirtuales.lms.quiz.internal.web;

import cloud.aulasvirtuales.lms.quiz.internal.BankService;
import cloud.aulasvirtuales.lms.quiz.internal.BankService.CategorySpec;
import cloud.aulasvirtuales.lms.quiz.internal.BankService.CategoryView;
import cloud.aulasvirtuales.lms.quiz.internal.BankService.Copied;
import cloud.aulasvirtuales.lms.quiz.internal.BankService.CopySpec;
import cloud.aulasvirtuales.lms.quiz.internal.BankService.CourseOption;
import cloud.aulasvirtuales.lms.quiz.internal.BankService.Deleted;
import cloud.aulasvirtuales.lms.quiz.internal.BankService.Image;
import cloud.aulasvirtuales.lms.quiz.internal.BankService.QuestionPage;
import cloud.aulasvirtuales.lms.quiz.internal.BankService.QuestionSpec;
import cloud.aulasvirtuales.lms.quiz.internal.BankService.QuestionView;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Banco de preguntas de un curso ({@code course:update}): categorías, preguntas, imágenes y copia. Las reglas viven en {@link BankService}. */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/question-bank")
@PreAuthorize("hasRole('USER')")
public class BankController {

    /** Ticket de subida de una imagen; tipos y tope los valida el almacenamiento (422 {@code ASSET_INVALID}). */
    public record RequestUpload(@NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                                @NotBlank(message = "{validation.required}") @Size(max = 255) String contentType,
                                @Min(1) long sizeBytes) { }

    private final BankService bank;

    public BankController(BankService bank) { this.bank = bank; }

    // ------------------------------------------------------------------ categorías

    @GetMapping("/categories")
    public ResponseEntity<List<CategoryView>> categories(@PathVariable UUID courseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bank.categories(courseId));
    }

    @PostMapping("/categories")
    public ResponseEntity<CategoryView> createCategory(@PathVariable UUID courseId, @RequestBody CategorySpec body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(bank.createCategory(courseId, body));
    }

    @PatchMapping("/categories/{categoryId}")
    public ResponseEntity<CategoryView> updateCategory(@PathVariable UUID courseId, @PathVariable UUID categoryId,
                                                       @RequestBody CategorySpec body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bank.updateCategory(courseId, categoryId, body));
    }

    @DeleteMapping("/categories/{categoryId}")
    public ResponseEntity<Void> deleteCategory(@PathVariable UUID courseId, @PathVariable UUID categoryId) {
        bank.deleteCategory(courseId, categoryId);
        return ResponseEntity.noContent().build();
    }

    // ------------------------------------------------------------------ preguntas

    @GetMapping("/questions")
    public ResponseEntity<QuestionPage> list(@PathVariable UUID courseId, @RequestParam(required = false) UUID category,
                                             @RequestParam(required = false) String type, @RequestParam(required = false) String q,
                                             @RequestParam(required = false) String cursor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bank.list(courseId, category, type, q, cursor));
    }

    @PostMapping("/questions")
    public ResponseEntity<QuestionView> create(@PathVariable UUID courseId, @RequestBody QuestionSpec body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(bank.create(courseId, body));
    }

    @GetMapping("/questions/{questionId}")
    public ResponseEntity<QuestionView> get(@PathVariable UUID courseId, @PathVariable UUID questionId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bank.get(courseId, questionId));
    }

    /** Sube la versión; con {@code asNew=true} deja la original intacta y crea otra (201). */
    @PutMapping("/questions/{questionId}")
    public ResponseEntity<QuestionView> update(@PathVariable UUID courseId, @PathVariable UUID questionId,
                                               @RequestParam(defaultValue = "false") boolean asNew, @RequestBody QuestionSpec body) {
        QuestionView view = bank.update(courseId, questionId, body, asNew);
        return ResponseEntity.status(asNew ? HttpStatus.CREATED : HttpStatus.OK).cacheControl(CacheControl.noStore()).body(view);
    }

    @DeleteMapping("/questions/{questionId}")
    public ResponseEntity<Deleted> delete(@PathVariable UUID courseId, @PathVariable UUID questionId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bank.delete(courseId, questionId));
    }

    // ------------------------------------------------------------------ imágenes

    /** Lleva una URL firmada: nunca se cachea. */
    @PostMapping("/images")
    public ResponseEntity<UploadTicket> requestImageUpload(@PathVariable UUID courseId, @Valid @RequestBody RequestUpload body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(bank.requestImageUpload(courseId, body.filename(), body.contentType(), body.sizeBytes()));
    }

    @PostMapping("/images/{assetId}/complete")
    public ResponseEntity<Image> completeImage(@PathVariable UUID courseId, @PathVariable UUID assetId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bank.completeImage(courseId, assetId));
    }

    // ------------------------------------------------------------------ copia

    @GetMapping("/copy-sources")
    public ResponseEntity<List<CourseOption>> copySources(@PathVariable UUID courseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bank.copySources(courseId));
    }

    @PostMapping("/copy")
    public ResponseEntity<Copied> copy(@PathVariable UUID courseId, @RequestBody CopySpec body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bank.copy(courseId, body));
    }
}
