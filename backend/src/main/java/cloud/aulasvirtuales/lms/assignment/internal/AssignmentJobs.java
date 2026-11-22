package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: AssignmentJobs
 *
 * Periodic assignment jobs over the context's institution: the deadline reminder and the sweep of abandoned uploads. Each assignment
 * (or asset) goes in its own transaction: the mark and the notice are committed together or not at all (safe retry) and the failure of
 * one does not prevent the others. An unpublished assignment is neither notified nor marked.
 */
@Component
class AssignmentJobs {

    private static final Logger log = LoggerFactory.getLogger(AssignmentJobs.class);

    /** An uploaded and completed file that no submission uses after this time is considered abandoned (like the forum). */
    static final Duration ORPHAN_ASSET_AGE = Duration.ofHours(24);

    private final AssignmentStore assignments;
    private final SubmissionStore submissions;
    private final Enrollments enrollments;
    private final Materials materials;
    private final Assets assets;
    private final Courses courses;
    private final AssignmentNotifier notifier;
    private final AssignmentProperties props;
    private final TransactionTemplate tx;

    AssignmentJobs(AssignmentStore assignments, SubmissionStore submissions, Enrollments enrollments, Materials materials,
                   Assets assets, Courses courses, AssignmentNotifier notifier, AssignmentProperties props, PlatformTransactionManager txManager) {
        this.assignments = assignments;
        this.submissions = submissions;
        this.enrollments = enrollments;
        this.materials = materials;
        this.assets = assets;
        this.courses = courses;
        this.notifier = notifier;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    /** One pass of the reminder at instant {@code now}; idempotent. */
    void tick(Instant now) {
        // A read-only course gets no reminders; it is skipped without claiming, so it goes out if the period is reopened before the deadline.
        List<AssignmentStore.Config> candidates = tx.execute(st -> {
            List<AssignmentStore.Config> due = assignments.reminderCandidates(now, props.reminderLead());
            Set<UUID> readOnly = courses.readOnlyAmong(due.stream().map(AssignmentStore.Config::courseId).distinct().toList());
            return due.stream().filter(c -> !readOnly.contains(c.courseId())).toList();
        });
        for (AssignmentStore.Config c : candidates) {
            try {
                tx.executeWithoutResult(st -> remind(c, now));
            } catch (RuntimeException e) {
                // only the exception's class: never the message or personal data
                log.warn("Recordatorio de tarea fallido (ítem {}): {}", c.itemId(), e.getClass().getName());
            }
        }
    }

    /**
     * Inside the assignment's transaction: if unpublished (visible to students at {@code now}) it is neither notified nor marked;
     * otherwise the mark is claimed (the conditional update locks the row: two simultaneous passes do not notify twice) and the
     * enrolled students with a current enrolment and no submission (graded or not) are notified. If anything fails afterwards, the
     * transaction also undoes the mark.
     */
    private void remind(AssignmentStore.Config c, Instant now) {
        Optional<ActivityItemView> item = materials.liveActivityItem(c.courseId(), c.itemId(), now, ItemKind.ASSIGNMENT);
        if (item.isEmpty() || !assignments.claimReminder(c.itemId(), now, props.reminderLead())) return;
        Set<UUID> delivered = submissions.submitterIds(c.itemId());
        List<UUID> recipients = enrollments.enrolledStudentIds(c.courseId()).stream().filter(id -> !delivered.contains(id)).toList();
        notifier.reminder(c.courseId(), c.itemId(), item.get().title(), recipients);
    }

    /**
     * Function: cleanupOrphans
     *
     * Deletes the {@code ASSIGNMENT_SUBMISSION} READY assets completed more than {@link #ORPHAN_ASSET_AGE} ago (relative to
     * {@code now}) that no submission attaches, and returns how many. Abandoned PENDING uploads are already swept by the material
     * cleanup. Each orphan is deleted in its own transaction under the same advisory lock as the submission and after re-checking that
     * nobody attached it in the meantime.
     */
    int cleanupOrphans(Instant now) {
        List<UUID> candidates = tx.execute(st -> {
            List<UUID> ready = assets.readyIdsCompletedBefore(AssetPurpose.ASSIGNMENT_SUBMISSION, now.minus(ORPHAN_ASSET_AGE));
            Set<UUID> attached = submissions.attachedElsewhere(ready, null);
            return ready.stream().filter(id -> !attached.contains(id)).sorted().toList();
        });
        int removed = 0;
        for (UUID id : candidates) {
            try {
                if (Boolean.TRUE.equals(tx.execute(st -> deleteIfStillOrphan(id)))) removed++;
            } catch (RuntimeException e) {
                log.warn("Limpieza de subida abandonada fallida (asset {}): {}", id, e.getClass().getName());
            }
        }
        return removed;
    }

    private boolean deleteIfStillOrphan(UUID assetId) {
        submissions.lockAssets(List.of(assetId));          // same lock as the submission: a submission in progress finishes first
        if (!submissions.attachedElsewhere(List.of(assetId), null).isEmpty()) return false;
        assets.delete(assetId);
        return true;
    }
}
