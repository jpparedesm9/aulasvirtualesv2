package cloud.aulasvirtuales.lms.scorm.internal.web;

import cloud.aulasvirtuales.lms.scorm.internal.ScormReportService;
import cloud.aulasvirtuales.lms.scorm.internal.ScormReportService.PersonDetail;
import cloud.aulasvirtuales.lms.scorm.internal.ScormReportService.PersonPage;
import cloud.aulasvirtuales.lms.scorm.internal.ScormResultsCsv;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Los resultados de una actividad SCORM para el personal (spec §8). Informe y CSV: {@code assignment:grade}, limitado a los estudiantes
 * que quien mira ve por sus paralelos (otra persona responde 404). Borrar los intentos de una persona: {@code course:update}. Las reglas
 * viven en los servicios; nada se cachea (lleva notas).
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/scorm/{itemId}/results")
@PreAuthorize("hasRole('USER')")
public class ScormResultsController {

    private static final MediaType CSV = MediaType.parseMediaType("text/csv;charset=UTF-8");

    private final ScormReportService report;
    private final ScormResultsCsv csv;

    public ScormResultsController(ScormReportService report, ScormResultsCsv csv) {
        this.report = report;
        this.csv = csv;
    }

    /** {@code group}: ausente, {@code none} o un paralelo; {@code state}: NOT_STARTED, IN_PROGRESS o FINISHED; paginado por {@code cursor}. */
    @GetMapping("/people")
    public ResponseEntity<PersonPage> people(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                             @RequestParam(required = false) String group,
                                             @RequestParam(required = false) String state,
                                             @RequestParam(required = false) String cursor,
                                             @RequestParam(required = false) Integer limit) {
        return ok(report.people(courseId, itemId, group, state, cursor, limit));
    }

    @GetMapping("/people/{userId}")
    public ResponseEntity<PersonDetail> person(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID userId) {
        return ok(report.person(courseId, itemId, userId));
    }

    @GetMapping("/export.csv")
    public ResponseEntity<byte[]> export(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                         @RequestParam(required = false) String group) {
        ScormResultsCsv.Export export = csv.export(courseId, itemId, group);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(CSV)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(export.filename()).build().toString())
                .body(export.content());
    }

    /** Borra todos los intentos de la persona; {@code {deleted}}: cuántos. */
    @DeleteMapping("/people/{userId}/attempts")
    public ResponseEntity<Map<String, Integer>> deleteAttempts(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                                               @PathVariable UUID userId) {
        return ok(Map.of("deleted", report.deleteAttempts(courseId, itemId, userId)));
    }

    private static <T> ResponseEntity<T> ok(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}
