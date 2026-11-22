package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.assignment.AssignmentGraded;
import cloud.aulasvirtuales.lms.assignment.AssignmentReturned;
import cloud.aulasvirtuales.lms.assignment.AssignmentSubmitted;
import cloud.aulasvirtuales.lms.calendar.MeetingJoined;
import cloud.aulasvirtuales.lms.gradebook.GradebookPersonChanged;
import cloud.aulasvirtuales.lms.material.ItemCompleted;
import cloud.aulasvirtuales.lms.quiz.QuizAttemptSubmitted;
import cloud.aulasvirtuales.lms.quiz.QuizGradeChanged;
import cloud.aulasvirtuales.lms.scorm.ScormAttemptFinished;
import cloud.aulasvirtuales.lms.scorm.ScormGradeChanged;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: CertificateTriggers
 *
 * Acts on the person that may make them eligible (spec front C §4.6, front E §10, E2 §9) enqueue them for re-evaluation: completing
 * an item, submitting, being graded or having a graded assignment returned, submitting a quiz attempt or having their grade on it
 * change, finishing a SCORM package attempt or having their grade on it change, a change to their gradebook grade (manual cell
 * written, corrected or cleared, exemption set or removed), joining a live session and receiving the endorsement (the latter is
 * called by {@link CertificateService#endorse} directly). The overdue close of an assignment, a quiz or a SCORM package is enqueued
 * by the sweep of {@link CertificateJobs}. Nothing else enqueues: no staff change over the whole course (publishing an item,
 * closing a block or the course, changing the structure; ADR-0113): the gradebook publishes nothing for those.
 *
 * Acts that publish inside their transaction enqueue in it (the row stays with the act, or is undone with it: a change that is
 * undone never leaves anyone in the queue), but behind a {@code SAVEPOINT}: if enqueueing fails it rolls back to the savepoint, is
 * logged and the act continues (the person will wait for their next act or for "Emitir a todos"). {@link MeetingJoined} is published
 * without a transaction: it is enqueued in its own and no failure is propagated either (Ruling 4), so that joining the session does
 * not depend on the queue. {@code @ApplicationModuleListener}/{@code @TransactionalEventListener} are not used: Spring Modulith's
 * {@code event_publication} table does not exist (see {@code BadgeEventListener}).
 */
@Component
class CertificateTriggers {

    private static final Logger log = LoggerFactory.getLogger(CertificateTriggers.class);
    private static final String SAVEPOINT = "certificate_check_enqueue";

    private final CheckQueue queue;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate own;

    CertificateTriggers(CheckQueue queue, JdbcTemplate jdbc, PlatformTransactionManager txm) {
        this.queue = queue;
        this.jdbc = jdbc;
        this.own = new TransactionTemplate(txm);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @EventListener
    void onItemCompleted(ItemCompleted e) { inAct("ItemCompleted", e.courseId(), List.of(e.userId())); }

    @EventListener
    void onSubmitted(AssignmentSubmitted e) { inAct("AssignmentSubmitted", e.courseId(), List.of(e.userId())); }

    @EventListener
    void onGraded(AssignmentGraded e) { inAct("AssignmentGraded", e.courseId(), List.of(e.userId())); }

    /** A submission's grade was removed: its official grade changes (it goes back to "grading"). */
    @EventListener
    void onReturned(AssignmentReturned e) { inAct("AssignmentReturned", e.courseId(), List.of(e.userId())); }

    /** Submitted a real quiz attempt (the first one completes the item: participation). */
    @EventListener
    void onQuizSubmitted(QuizAttemptSubmitted e) { inAct("QuizAttemptSubmitted", e.courseId(), List.of(e.userId())); }

    /** Their grade on a quiz may have changed (attempt graded on submit, essay graded or regrade). */
    @EventListener
    void onQuizGraded(QuizGradeChanged e) { inAct("QuizGradeChanged", e.courseId(), List.of(e.userId())); }

    /** Finished an attempt of a SCORM package (the first one completes the item with "all modules": participation). */
    @EventListener
    void onScormFinished(ScormAttemptFinished e) { inAct("ScormAttemptFinished", e.courseId(), List.of(e.userId())); }

    /** Their grade on a SCORM package changed (a save, a new attempt born finished, or deleted attempts). */
    @EventListener
    void onScormGraded(ScormGradeChanged e) { inAct("ScormGradeChanged", e.courseId(), List.of(e.userId())); }

    /** This person's gradebook grade changed; only theirs (the gradebook never publishes it for actions over the whole course). */
    @EventListener
    void onGradebookPersonChanged(GradebookPersonChanged e) { inAct("GradebookPersonChanged", e.courseId(), List.of(e.userId())); }

    @EventListener
    void onMeetingJoined(MeetingJoined e) {
        try {
            own.executeWithoutResult(s -> queue.enqueue(e.courseId(), List.of(e.userId())));
        } catch (RuntimeException ex) {
            failed("MeetingJoined", e.courseId(), ex);
        }
    }

    /** Endorsement given (not withdrawn), inside the transaction of {@link CertificateService#endorse}. */
    void endorsed(UUID courseId, Collection<UUID> userIds) { inAct("endorsement", courseId, userIds); }

    private void inAct(String act, UUID courseId, Collection<UUID> userIds) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            try {
                own.executeWithoutResult(s -> queue.enqueue(courseId, userIds));
            } catch (RuntimeException e) {
                failed(act, courseId, e);
            }
            return;
        }
        try {
            jdbc.execute("SAVEPOINT " + SAVEPOINT);
            queue.enqueue(courseId, userIds);
            jdbc.execute("RELEASE SAVEPOINT " + SAVEPOINT);
        } catch (RuntimeException e) {
            try {
                jdbc.execute("ROLLBACK TO SAVEPOINT " + SAVEPOINT);
            } catch (RuntimeException rollback) {
                e.addSuppressed(rollback);
            }
            failed(act, courseId, e);
        }
    }

    /** Only the exception's class: the message could carry data (SQL, parameters). */
    private static void failed(String act, UUID courseId, RuntimeException e) {
        log.warn("No se encoló la revisión del certificado ({} en el curso {}): {}", act, courseId, e.getClass().getSimpleName());
    }
}
