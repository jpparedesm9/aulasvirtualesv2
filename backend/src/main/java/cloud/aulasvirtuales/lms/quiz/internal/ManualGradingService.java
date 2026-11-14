package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.quiz.QuizGradeChanged;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.Attempt;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.QuestionRow;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptViews.AttemptView;
import cloud.aulasvirtuales.lms.quiz.internal.QuizAccess.Ctx;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Config;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Calificar a mano una pregunta de un intento enviado (spec §8; {@code assignment:grade}, por paralelo): un ensayo o, para corregir,
 * una pregunta automática. Queda {@code manual} (recalificar ya no la toca) y en el historial ({@code MANUAL}). Cuando el intento ya no
 * tiene ensayos sin calificar pasa a {@code GRADED}: publica {@link QuizGradeChanged} y avisa {@code quiz.graded} (si la persona ya ve
 * su nota). Corregir un intento ya calificado vuelve a publicar el evento si sus puntos cambian, sin avisar.
 *
 * <p>Bloqueos como el intento: {@code course_item FOR KEY SHARE} y luego la fila del intento {@code FOR UPDATE}.
 */
@Service
public class ManualGradingService {

    static final int MAX_COMMENT = 10_000;

    private final QuizAccess access;
    private final QuizReportService report;
    private final AttemptStore store;
    private final Materials materials;
    private final QuizNotifier notifier;
    private final ApplicationEventPublisher events;
    private final ObjectMapper json;

    ManualGradingService(QuizAccess access, QuizReportService report, AttemptStore store, Materials materials, QuizNotifier notifier,
                         ApplicationEventPublisher events, ObjectMapper json) {
        this.access = access;
        this.report = report;
        this.store = store;
        this.materials = materials;
        this.notifier = notifier;
        this.events = events;
        this.json = json;
    }

    /** Lo que el historial guarda antes y después de cada cambio de calificación. */
    record GradeState(BigDecimal fraction, BigDecimal points, String comment, boolean manual) {

        static GradeState of(QuestionRow r) { return new GradeState(r.fraction(), r.points(), r.comment(), r.manual()); }
    }

    /**
     * {@code {points, comment?}}: {@code points} de 0 al puntaje de la pregunta con hasta 2 decimales ({@code points=required|range|invalid});
     * {@code comment} hasta {@value #MAX_COMMENT} caracteres ({@code comment=length}; vacío lo quita). Un intento en curso ⇒ 409
     * {@code CONFLICT}; una posición inexistente o informativa ⇒ 404. Devuelve el intento como lo ve el personal.
     */
    @Transactional
    public AttemptView grade(UUID courseId, UUID itemId, UUID attemptId, int position, JsonNode body) {
        Ctx ctx = access.requireGrade(courseId);
        Config c = report.config(courseId, itemId);
        report.visibleAttempt(ctx, itemId, attemptId);
        QuizInput in = new QuizInput(body);
        if (in.requireObject("body") && !in.present("points")) in.error("points", "required");
        BigDecimal points = in.decimal("points");
        String comment = in.text("comment");
        if (comment != null) {
            comment = comment.strip();
            if (comment.length() > MAX_COMMENT) in.error("comment", "length");
            if (comment.isEmpty()) comment = null;
        }
        if (points != null && (points.signum() < 0 || points.stripTrailingZeros().scale() > 2)) in.error("points", "range");
        in.throwIfInvalid();
        ctx.course().requireWritable();

        if (!store.lockItemKeyShare(itemId)) throw QuizInput.notFound();
        Attempt a = store.findForUpdate(attemptId).orElseThrow(QuizInput::notFound);
        if (a.inProgress()) throw new DomainException(ErrorCode.CONFLICT);
        QuestionRow row = store.question(attemptId, position).filter(r -> r.snapshot().type() != QuestionType.DESCRIPTION)
                .orElseThrow(QuizInput::notFound);
        if (points.compareTo(row.pointsMax()) > 0) throw QuizInput.invalid("points", "range");

        Instant now = QuizReportService.now();
        BigDecimal stored = points.setScale(4, RoundingMode.UNNECESSARY);
        BigDecimal fraction = row.pointsMax().signum() == 0 ? BigDecimal.ZERO.setScale(QuizGrades.SCALE)
                : points.divide(row.pointsMax(), QuizGrades.SCALE, RoundingMode.HALF_UP);
        store.gradeManually(row.id(), fraction, stored, comment, ctx.userId(), now);
        store.history(row.id(), a.id(), json.writeValueAsString(GradeState.of(row)),
                json.writeValueAsString(new GradeState(fraction, stored, comment, true)), "MANUAL", ctx.userId(), now);

        var rows = store.questions(a.id());
        boolean pending = rows.stream().anyMatch(r -> r.snapshot().type() == QuestionType.ESSAY && r.fraction() == null);
        String state = pending ? a.state() : Attempt.GRADED;
        BigDecimal raw = QuizGrades.rawPoints(rows);
        store.updateResult(a.id(), state, raw);
        boolean becameGraded = !Attempt.GRADED.equals(a.state()) && Attempt.GRADED.equals(state);
        boolean changed = a.rawPoints() == null || a.rawPoints().compareTo(raw) != 0;
        if (Attempt.GRADED.equals(state) && (becameGraded || changed)) {
            events.publishEvent(new QuizGradeChanged(courseId, itemId, a.userId(), now));
        }
        if (becameGraded && report.marksShown(c, a.userId(), now)) {
            String title = materials.activityItem(courseId, itemId, ItemKind.QUIZ).map(ActivityItemView::title).orElse("");
            notifier.graded(courseId, itemId, title, a.userId(), ctx.userId(), QuizGrades.attemptGrade(raw, a.rawMax(), c.maxPoints()),
                    c.maxPoints());
        }
        return report.staffView(store.find(a.id()).orElseThrow(), c);
    }
}
