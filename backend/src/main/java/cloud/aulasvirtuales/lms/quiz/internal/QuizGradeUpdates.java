package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.quiz.QuizGradeChanged;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.Attempt;
import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Config;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Class: QuizGradeUpdates
 *
 * A person's quiz grade after manual grading or regrading, with a single rule for both paths: the grade is that of their grader cell
 * (the one they see in «Mis notas»): empty if any real submitted attempt awaits grading; otherwise the method over their graded attempts
 * ({@link AttemptGrades}). {@link QuizGradeChanged} is published only if it changes; and if it also exists and the person already sees
 * their grade ({@link QuizReportService#marksShown}), {@code quiz.graded} is notified with that grade.
 */
@Component
class QuizGradeUpdates {

    private final AttemptStore store;
    private final QuizReportService report;
    private final Materials materials;
    private final QuizNotifier notifier;
    private final ApplicationEventPublisher events;

    QuizGradeUpdates(AttemptStore store, QuizReportService report, Materials materials, QuizNotifier notifier,
                     ApplicationEventPublisher events) {
        this.store = store;
        this.report = report;
        this.materials = materials;
        this.notifier = notifier;
        this.events = events;
    }

    /** The person's quiz grade now (empty: no graded attempts, or one still to be graded). */
    Optional<BigDecimal> current(Config c, UUID userId) {
        List<Attempt> mine = store.attemptsOf(c.itemId(), userId, false);
        if (mine.stream().anyMatch(a -> !a.inProgress() && !Attempt.GRADED.equals(a.state()))) return Optional.empty();
        return AttemptGrades.grade(AttemptGrades.Method.valueOf(c.gradeMethod()), mine.stream().filter(a -> Attempt.GRADED.equals(a.state()))
                .map(a -> new AttemptGrades.Attempt(a.number(), a.rawPoints(), a.rawMax())).toList(), c.maxPoints());
    }

    /** Compares with {@code before} (from {@link #current}, before writing); if it changed, publishes and, if applicable, notifies. */
    void publishIfChanged(Config c, UUID userId, Optional<BigDecimal> before, UUID actorId, Instant now) {
        Optional<BigDecimal> after = current(c, userId);
        if (same(before, after)) return;
        events.publishEvent(new QuizGradeChanged(c.courseId(), c.itemId(), userId, now));
        if (after.isPresent() && report.marksShown(c, userId, now)) {
            String title = materials.activityItem(c.courseId(), c.itemId(), ItemKind.QUIZ).map(ActivityItemView::title).orElse("");
            notifier.graded(c.courseId(), c.itemId(), title, userId, actorId, after.get(), c.maxPoints());
        }
    }

    private static boolean same(Optional<BigDecimal> a, Optional<BigDecimal> b) {
        return a.isPresent() == b.isPresent() && (a.isEmpty() || a.get().compareTo(b.get()) == 0);
    }
}
