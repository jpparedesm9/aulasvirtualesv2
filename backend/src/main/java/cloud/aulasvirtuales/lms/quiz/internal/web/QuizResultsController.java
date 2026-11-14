package cloud.aulasvirtuales.lms.quiz.internal.web;

import cloud.aulasvirtuales.lms.quiz.internal.AttemptViews.AttemptView;
import cloud.aulasvirtuales.lms.quiz.internal.ManualGradingService;
import cloud.aulasvirtuales.lms.quiz.internal.QuizReportService;
import cloud.aulasvirtuales.lms.quiz.internal.QuizReportService.AttemptPage;
import cloud.aulasvirtuales.lms.quiz.internal.QuizReportService.QuestionStat;
import cloud.aulasvirtuales.lms.quiz.internal.QuizReportService.ToGrade;
import cloud.aulasvirtuales.lms.quiz.internal.QuizResultsCsv;
import cloud.aulasvirtuales.lms.quiz.internal.RegradeService;
import cloud.aulasvirtuales.lms.quiz.internal.RegradeService.Summary;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Los resultados de un cuestionario para el personal (spec §8). Informe, calificar a mano y CSV: {@code assignment:grade}, limitado a
 * los estudiantes que quien mira ve por sus paralelos (otra persona responde 404). Recalificar: {@code course:update}. Las reglas viven
 * en los servicios; nada se cachea (lleva respuestas y notas).
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/quizzes/{itemId}/results")
@PreAuthorize("hasRole('USER')")
public class QuizResultsController {

    private static final MediaType CSV = MediaType.parseMediaType("text/csv;charset=UTF-8");

    private final QuizReportService report;
    private final ManualGradingService grading;
    private final RegradeService regrade;
    private final QuizResultsCsv csv;

    public QuizResultsController(QuizReportService report, ManualGradingService grading, RegradeService regrade, QuizResultsCsv csv) {
        this.report = report;
        this.grading = grading;
        this.regrade = regrade;
        this.csv = csv;
    }

    /** {@code group}: ausente, {@code none} o un paralelo; {@code state}: IN_PROGRESS, NEEDS_GRADING o GRADED; paginado por {@code cursor}. */
    @GetMapping("/attempts")
    public ResponseEntity<AttemptPage> attempts(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                                @RequestParam(required = false) String group,
                                                @RequestParam(required = false) String state,
                                                @RequestParam(required = false) String cursor,
                                                @RequestParam(required = false) Integer limit) {
        return ok(report.attempts(courseId, itemId, group, state, cursor, limit));
    }

    @GetMapping("/attempts/{attemptId}")
    public ResponseEntity<AttemptView> attempt(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID attemptId) {
        return ok(report.attempt(courseId, itemId, attemptId));
    }

    /**
     * Sin filtro: los ensayos pendientes; con {@code position}, todas las respuestas enviadas de esa posición; con {@code questionId}, todas
     * las respuestas enviadas a esa pregunta del banco, en cualquier posición (no los dos a la vez).
     */
    @GetMapping("/to-grade")
    public ResponseEntity<List<ToGrade>> toGrade(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                                 @RequestParam(required = false) Integer position,
                                                 @RequestParam(required = false) UUID questionId) {
        return ok(report.toGrade(courseId, itemId, position, questionId));
    }

    /** {@code {points, comment?}}: devuelve el intento como lo ve el personal. */
    @PutMapping("/attempts/{attemptId}/questions/{position}/grade")
    public ResponseEntity<AttemptView> grade(@PathVariable UUID courseId, @PathVariable UUID itemId, @PathVariable UUID attemptId,
                                             @PathVariable int position, @RequestBody JsonNode body) {
        return ok(grading.grade(courseId, itemId, attemptId, position, body));
    }

    @GetMapping("/stats")
    public ResponseEntity<List<QuestionStat>> stats(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return ok(report.stats(courseId, itemId));
    }

    @GetMapping("/export.csv")
    public ResponseEntity<byte[]> export(@PathVariable UUID courseId, @PathVariable UUID itemId,
                                         @RequestParam(required = false) String group) {
        QuizResultsCsv.Export export = csv.export(courseId, itemId, group);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(CSV)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(export.filename()).build().toString())
                .body(export.content());
    }

    /** {@code {questionId}}: lo que cambiaría; no escribe nada. */
    @PostMapping("/regrade/preview")
    public ResponseEntity<Summary> regradePreview(@PathVariable UUID courseId, @PathVariable UUID itemId, @RequestBody JsonNode body) {
        return ok(regrade.preview(courseId, itemId, body));
    }

    /** {@code {questionId}}: recalifica; 409 {@code QUIZ_REGRADE_INCOMPATIBLE} con {@code reason} si la pregunta cambió de forma. */
    @PostMapping("/regrade")
    public ResponseEntity<Summary> regrade(@PathVariable UUID courseId, @PathVariable UUID itemId, @RequestBody JsonNode body) {
        return ok(regrade.apply(courseId, itemId, body));
    }

    private static <T> ResponseEntity<T> ok(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}
