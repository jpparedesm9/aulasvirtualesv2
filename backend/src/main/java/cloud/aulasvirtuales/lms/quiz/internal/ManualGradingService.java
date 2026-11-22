package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.grading.AttemptGrades;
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
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: ManualGradingService
 *
 * Manually grade a question of a submitted attempt (spec §8; {@code assignment:grade}, per parallel group): an essay or, to correct,
 * an automatic question. It becomes {@code manual} (regrading no longer touches it) and goes into the history ({@code MANUAL}). When the attempt no longer
 * has ungraded essays it moves to {@code GRADED}. If that changes the person's quiz grade, it publishes
 * {@code QuizGradeChanged} and notifies {@code quiz.graded} with that grade, with the same rule as regrading ({@link QuizGradeUpdates}).
 *
 * Locks like the attempt: {@code course_item FOR KEY SHARE} and then the attempt row {@code FOR UPDATE}.
 */
@Service
public class ManualGradingService {

    static final int MAX_COMMENT = 10_000;

    private final QuizAccess access;
    private final QuizReportService report;
    private final AttemptStore store;
    private final QuizGradeUpdates grades;
    private final ObjectMapper json;

    ManualGradingService(QuizAccess access, QuizReportService report, AttemptStore store, QuizGradeUpdates grades, ObjectMapper json) {
        this.access = access;
        this.report = report;
        this.store = store;
        this.grades = grades;
        this.json = json;
    }

    /** What the history stores before and after each grading change. */
    record GradeState(BigDecimal fraction, BigDecimal points, String comment, boolean manual) {

        static GradeState of(QuestionRow r) { return new GradeState(r.fraction(), r.points(), r.comment(), r.manual()); }
    }

    /**
     * Function: grade
     *
     * {@code {points, comment?}}: {@code points} from 0 to the question's score with up to 2 decimals ({@code points=required|range|invalid});
     * {@code comment} up to {@value #MAX_COMMENT} characters ({@code comment=length}; empty removes it). An attempt in progress ⇒ 409
     * {@code CONFLICT}; a nonexistent or informational position ⇒ 404. Returns the attempt as the staff sees it.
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

        Optional<BigDecimal> before = grades.current(c, a.userId());
        Instant now = QuizReportService.now();
        BigDecimal stored = points.setScale(4, RoundingMode.UNNECESSARY);
        BigDecimal fraction = row.pointsMax().signum() == 0 ? BigDecimal.ZERO.setScale(AttemptGrades.SCALE)
                : points.divide(row.pointsMax(), AttemptGrades.SCALE, RoundingMode.HALF_UP);
        store.gradeManually(row.id(), fraction, stored, comment, ctx.userId(), now);
        store.history(row.id(), a.id(), json.writeValueAsString(GradeState.of(row)),
                json.writeValueAsString(new GradeState(fraction, stored, comment, true)), "MANUAL", ctx.userId(), now);

        var rows = store.questions(a.id());
        boolean pending = rows.stream().anyMatch(r -> r.snapshot().type() == QuestionType.ESSAY && r.fraction() == null);
        store.updateResult(a.id(), pending ? a.state() : Attempt.GRADED, QuizGrades.rawPoints(rows));
        grades.publishIfChanged(c, a.userId(), before, ctx.userId(), now);
        return report.staffView(store.find(a.id()).orElseThrow(), c);
    }
}
