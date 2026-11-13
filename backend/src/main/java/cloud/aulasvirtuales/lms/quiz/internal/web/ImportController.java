package cloud.aulasvirtuales.lms.quiz.internal.web;

import cloud.aulasvirtuales.lms.quiz.internal.importing.ImportReport;
import cloud.aulasvirtuales.lms.quiz.internal.importing.ImportService;
import cloud.aulasvirtuales.lms.quiz.internal.importing.ImportService.Confirm;
import cloud.aulasvirtuales.lms.quiz.internal.importing.ImportService.Imported;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Importar preguntas de Moodle (XML o GIFT) al banco de un curso ({@code course:update}): vista previa con el archivo en
 * {@code multipart/form-data} (campo {@code file}; el multipart de Spring corta en 10 MiB) y confirmación con su token. Las reglas
 * viven en {@link ImportService}.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/question-bank/import")
@PreAuthorize("hasRole('USER')")
public class ImportController {

    private final ImportService imports;

    public ImportController(ImportService imports) { this.imports = imports; }

    /** Qué se importaría, sin escribir nada en el banco; el token sirve 15 minutos y solo a quien lo pidió. */
    @PostMapping(value = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ImportReport> preview(@PathVariable UUID courseId, @RequestParam("file") MultipartFile file) {
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(imports.preview(courseId, file.getOriginalFilename(), content));
    }

    @PostMapping("/confirm")
    public ResponseEntity<Imported> confirm(@PathVariable UUID courseId, @RequestBody Confirm body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(imports.confirm(courseId, body));
    }
}
