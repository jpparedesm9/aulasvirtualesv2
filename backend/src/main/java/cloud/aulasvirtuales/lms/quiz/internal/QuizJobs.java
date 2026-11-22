package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Config;
import cloud.aulasvirtuales.lms.quiz.internal.importing.ImportService;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: QuizJobs
 *
 * Periodic quiz jobs over the institution in the context (spec §7 and §9). Each attempt, quiz or image runs in its own transaction:
 * the failure of one does not prevent the others and retrying is safe.
 *
 * The automatic tasks skip read-only courses, with one exception (spec §7): attempt submission, which submits the overdue attempts
 * of all courses and every attempt still in progress in a read-only course, with what was saved. It changes nothing the student had
 * not already saved and avoids attempts left open forever.
 */
@Component
class QuizJobs {

    private static final Logger log = LoggerFactory.getLogger(QuizJobs.class);

    /** Lead time of the closing reminder. */
    static final Duration REMINDER_LEAD = Duration.ofHours(24);
    /** Staff previews are deleted once this time has passed since they started. */
    static final Duration PREVIEW_AGE = Duration.ofHours(24);
    /** Maximum number of attempts the automatic submission sends in one pass. */
    static final int SUBMIT_BATCH = 500;
    /** A completed image that no question or attempt photo uses after this time is considered abandoned (like assignments). */
    static final Duration ORPHAN_IMAGE_AGE = Duration.ofHours(24);

    private final AttemptStore attempts;
    private final AttemptService attemptService;
    private final QuizStore quizzes;
    private final BankStore bank;
    private final QuestionImages images;
    private final ImportService imports;
    private final Courses courses;
    private final Enrollments enrollments;
    private final Materials materials;
    private final Assets assets;
    private final QuizNotifier notifier;
    private final TransactionTemplate tx;

    QuizJobs(AttemptStore attempts, AttemptService attemptService, QuizStore quizzes, BankStore bank, QuestionImages images,
             ImportService imports, Courses courses, Enrollments enrollments, Materials materials, Assets assets, QuizNotifier notifier,
             PlatformTransactionManager txManager) {
        this.attempts = attempts;
        this.attemptService = attemptService;
        this.quizzes = quizzes;
        this.bank = bank;
        this.images = images;
        this.imports = imports;
        this.courses = courses;
        this.enrollments = enrollments;
        this.materials = materials;
        this.assets = assets;
        this.notifier = notifier;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * One pass at time {@code now} ({@code app.quiz.tick}): automatic submissions, reminders and short cleanups. Idempotent. Each
     * step runs separately: if the query of one fails, the others continue in this same pass.
     */
    void tick(Instant now) {
        step("envío automático", () -> submitDue(now));
        step("recordatorio", () -> remind(now));
        step("recordatorio de excepciones", () -> remindOverrides(now));
        step("vistas previas", () -> {
            int previews = Optional.ofNullable(tx.execute(st -> attempts.deletePreviewsStartedBefore(now.minus(PREVIEW_AGE)))).orElse(0);
            if (previews > 0) log.debug("Cuestionarios: {} vistas previas borradas", previews);
        });
        step("importaciones vencidas", () -> {
            int expired = imports.purgeExpired();
            if (expired > 0) log.debug("Cuestionarios: {} importaciones vencidas borradas", expired);
        });
    }

    private static void step(String what, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            // only the exception class: never the message or personal data
            log.warn("Trabajo de cuestionarios fallido ({}): {}", what, e.getClass().getName());
        }
    }

    /**
     * The overdue attempts of all courses and those in progress in read-only courses, each in its own transaction: at most
     * {@link #SUBMIT_BATCH} per pass (oldest deadline first); the rest in the next one. They are submitted with their deadline time,
     * so waiting a pass changes nothing for the person.
     */
    private void submitDue(Instant now) {
        Set<UUID> due = tx.execute(st -> {
            Set<UUID> ids = new LinkedHashSet<>(attempts.overdueIds(now, SUBMIT_BATCH));
            List<UUID> open = ids.size() < SUBMIT_BATCH ? attempts.coursesInProgress() : List.of();
            if (!open.isEmpty()) ids.addAll(attempts.inProgressIn(courses.readOnlyAmong(open), SUBMIT_BATCH - ids.size()));
            return ids;
        });
        for (UUID id : due) {
            try {
                attemptService.submitBySystem(id, now);
            } catch (RuntimeException e) {
                // only the exception class: never the message or personal data
                log.warn("Envío automático de intento fallido (intento {}): {}", id, e.getClass().getName());
            }
        }
    }

    /** The closing reminder; a read-only course is skipped without claiming (it goes out if the period reopens before the close). */
    private void remind(Instant now) {
        List<Config> candidates = tx.execute(st -> {
            List<Config> due = quizzes.reminderCandidates(now, REMINDER_LEAD);
            Set<UUID> readOnly = courses.readOnlyAmong(due.stream().map(Config::courseId).distinct().toList());
            return due.stream().filter(c -> !readOnly.contains(c.courseId())).toList();
        });
        for (Config c : candidates) {
            try {
                tx.executeWithoutResult(st -> remind(c, now));
            } catch (RuntimeException e) {
                log.warn("Recordatorio de cuestionario fallido (ítem {}): {}", c.itemId(), e.getClass().getName());
            }
        }
    }

    /**
     * Inside the quiz transaction: if it is not published (visible to students at {@code now}) nobody is notified or marked; otherwise
     * the mark is claimed and the notification goes to currently enrolled students with no submitted attempts whose close is the general
     * one or, with an override, also falls in the reminder window: whoever's override gives more time (or has already closed) is not
     * notified of a close that is not theirs. If something fails afterwards, the transaction also rolls back the mark.
     */
    private void remind(Config c, Instant now) {
        Optional<ActivityItemView> item = materials.liveActivityItem(c.courseId(), c.itemId(), now, ItemKind.QUIZ);
        if (item.isEmpty() || !quizzes.claimReminder(c.itemId(), now, REMINDER_LEAD)) return;
        Set<UUID> submitted = attempts.submitterIds(c.itemId());
        Set<UUID> remindedByOverride = quizzes.overrideRemindedUsers(c.itemId());   // already notified at the close of their override
        Map<UUID, Instant> ownClose = new HashMap<>();
        for (QuizStore.OverrideRow o : quizzes.overrides(c.itemId())) if (o.closeAt() != null) ownClose.put(o.userId(), o.closeAt());
        Instant limit = now.plus(REMINDER_LEAD);
        List<UUID> recipients = enrollments.enrolledStudentIds(c.courseId()).stream()
                .filter(id -> !submitted.contains(id))
                .filter(id -> !remindedByOverride.contains(id))
                .filter(id -> {
                    Instant own = ownClose.get(id);
                    return own == null || (own.isAfter(now) && !own.isAfter(limit));
                })
                .toList();
        notifier.reminder(c.courseId(), c.itemId(), item.get().title(), recipients);
        // whoever receives this notice for their own close inside the window does not receive another at the same time
        quizzes.markOverrideRemindersSent(c.itemId(), recipients.stream().filter(ownClose::containsKey).toList(), now);
    }

    /**
     * The reminder at each override's own close (close within {@link #REMINDER_LEAD}, not yet notified): the same notice, once, to that
     * person if still enrolled and without a submitted attempt. A read-only course is skipped without claiming.
     */
    private void remindOverrides(Instant now) {
        List<QuizStore.OverrideReminder> candidates = tx.execute(st -> {
            List<QuizStore.OverrideReminder> due = quizzes.overrideReminderCandidates(now, REMINDER_LEAD);
            Set<UUID> readOnly = courses.readOnlyAmong(due.stream().map(QuizStore.OverrideReminder::courseId).distinct().toList());
            return due.stream().filter(c -> !readOnly.contains(c.courseId())).toList();
        });
        for (QuizStore.OverrideReminder c : candidates) {
            try {
                tx.executeWithoutResult(st -> remindOverride(c, now));
            } catch (RuntimeException e) {
                log.warn("Recordatorio de excepción de cuestionario fallido (ítem {}): {}", c.itemId(), e.getClass().getName());
            }
        }
    }

    /** If not published, nobody is notified or marked; otherwise the override's mark is claimed and the notice sent, or it is left marked if it no longer applies. */
    private void remindOverride(QuizStore.OverrideReminder c, Instant now) {
        Optional<ActivityItemView> item = materials.liveActivityItem(c.courseId(), c.itemId(), now, ItemKind.QUIZ);
        if (item.isEmpty() || !quizzes.claimOverrideReminder(c.itemId(), c.userId(), now, REMINDER_LEAD)) return;
        if (!enrollments.enrolledStudentIds(c.courseId()).contains(c.userId()) || attempts.submitterIds(c.itemId()).contains(c.userId())) return;
        notifier.reminder(c.courseId(), c.itemId(), item.get().title(), List.of(c.userId()));
    }

    /**
     * The daily sweep ({@code app.quiz.cleanup-delay}): deletes the READY {@code QUIZ_IMAGE} images completed more than
     * {@link #ORPHAN_IMAGE_AGE} ago that no question or attempt photo uses (uploads that never reached a question, or that
     * only held previews already deleted), and returns how many. Each one is re-checked and deleted in its own transaction
     * ({@link QuestionImages#deleteUnreferenced}). A question that attached it right then (more than 24 h after uploading it) would
     * be left with an image that no longer exists, which the view omits.
     */
    int cleanupImages(Instant now) {
        List<UUID> candidates = tx.execute(st -> {
            List<UUID> ready = assets.readyIdsCompletedBefore(AssetPurpose.QUIZ_IMAGE, now.minus(ORPHAN_IMAGE_AGE));
            Set<UUID> used = bank.referencedImages(ready);
            return ready.stream().filter(id -> !used.contains(id)).sorted().toList();
        });
        int removed = 0;
        for (UUID id : candidates) {
            try {
                removed += Optional.ofNullable(tx.execute(st -> images.deleteUnreferenced(List.of(id)))).orElse(0);
            } catch (RuntimeException e) {
                log.warn("Limpieza de imagen de pregunta fallida (asset {}): {}", id, e.getClass().getName());
            }
        }
        return removed;
    }
}
