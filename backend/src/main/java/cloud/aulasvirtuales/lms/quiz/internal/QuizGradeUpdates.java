package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.quiz.QuizGradeChanged;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.Attempt;
import cloud.aulasvirtuales.lms.quiz.internal.QuizGrades.AttemptGrade;
import cloud.aulasvirtuales.lms.quiz.internal.QuizGrades.GradeMethod;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Config;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * La nota del cuestionario de una persona tras calificar a mano o recalificar, con una sola regla para los dos caminos: la nota es la
 * de su celda del calificador (la que ve en «Mis notas»): vacía si algún intento real enviado espera calificación; si no, el método
 * sobre sus intentos calificados ({@link QuizGrades}). Solo si cambia se publica {@link QuizGradeChanged}; y si además existe y la
 * persona ya ve su nota ({@link QuizReportService#marksShown}), se avisa {@code quiz.graded} con esa nota.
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

    /** La nota del cuestionario de la persona ahora (vacía: sin intentos calificados, o alguno por calificar). */
    Optional<BigDecimal> current(Config c, UUID userId) {
        List<Attempt> mine = store.attemptsOf(c.itemId(), userId, false);
        if (mine.stream().anyMatch(a -> !a.inProgress() && !Attempt.GRADED.equals(a.state()))) return Optional.empty();
        return QuizGrades.grade(GradeMethod.valueOf(c.gradeMethod()), mine.stream().filter(a -> Attempt.GRADED.equals(a.state()))
                .map(a -> new AttemptGrade(a.number(), a.rawPoints(), a.rawMax())).toList(), c.maxPoints());
    }

    /** Compara con {@code before} (de {@link #current}, antes de escribir); si cambió, publica y, si corresponde, avisa. */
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
