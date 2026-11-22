package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.calendar.LiveAttendance;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateRules.Grade;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateRules.Inputs;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.State;
import cloud.aulasvirtuales.lms.grading.ActivityGrades;
import cloud.aulasvirtuales.lms.material.CourseCompletion;
import cloud.aulasvirtuales.lms.material.CourseCompletion.RequiredItem;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: CertificateEvaluator
 *
 * Gathers in batch what is needed to decide (live and completed required items, gradable activities, assignment or quiz,
 * exempted in the gradebook or closed without a submission in their module or in the closed course's snapshot, attendance, the grader's official grade and
 * approvals) and applies {@link CertificateRules}. One call to each gateway per evaluation, whatever the number of participants.
 * It checks neither permissions nor who is eligible: the caller passes only the course's students. It needs no authenticated user, but it does need the
 * {@code TenantContext}.
 */
@Component
class CertificateEvaluator {

    /** At most this many pending items per participant (the first ones in the course's order). */
    static final int MAX_PENDING = 20;

    /**
     * Class: ParticipantStatus
     *
     * State of a participant. {@code requiredDone}/{@code pending}: required items completed (a gradable activity exempted in the
     * gradebook counts as completed) and not completed (those of participation: an assignment or a quiz closed without a submission remain
     * pending even though approval treats them as resolved), in the course's order (at most {@link #MAX_PENDING}); {@code grade}: the
     * official grade, null if the course does not have approval active.
     */
    record ParticipantStatus(UUID userId, int requiredDone, int requiredTotal, List<RequiredItem> pending,
                             LiveAttendance.Attendance attendance, Grade grade, boolean endorsed,
                             Outcome participation, Outcome approval) { }

    private final CourseCompletion completion;
    private final CourseGradebook gradebook;
    private final ActivityGrades activities;
    private final LiveAttendance attendance;
    private final EndorsementStore endorsements;

    CertificateEvaluator(CourseCompletion completion, CourseGradebook gradebook, ActivityGrades activities, LiveAttendance attendance,
                         EndorsementStore endorsements) {
        this.completion = completion;
        this.gradebook = gradebook;
        this.activities = activities;
        this.attendance = attendance;
        this.endorsements = endorsements;
    }

    /**
     * Function: evaluate
     *
     * One state per requested user (without duplicates, in the order they arrive), evaluated at time {@code now}.
     */
    @Transactional(readOnly = true)
    Map<UUID, ParticipantStatus> evaluate(CertificateConfig c, Collection<UUID> userIds, Instant now) {
        Set<UUID> users = new LinkedHashSet<>(userIds);
        if (users.isEmpty()) return Map.of();
        UUID courseId = c.courseId();
        List<RequiredItem> required = completion.requiredLiveItems(courseId, now);
        Map<UUID, Set<UUID>> completed = completion.completedItems(courseId, users);
        boolean requiredGradable = required.stream().anyMatch(i -> i.kind().isGradable());
        Map<UUID, Set<UUID>> exempt = requiredGradable ? gradebook.exemptActivityItems(courseId, users) : Map.of();
        // state of each gradable activity per person: only needed for approval (closed without a submission = resolved, ADR-0112)
        Map<UUID, Map<UUID, ActivityCell>> cells = requiredGradable && c.approval() ? activities.cells(courseId, users, now) : Map.of();
        // with the course closed its snapshot rules: an activity left without a submission is also resolved (Ruling 43); one of a block, not
        // (Ruling 34)
        Map<UUID, Set<UUID>> missedAtClose = requiredGradable && c.approval() ? gradebook.missedAtCourseClose(courseId, users) : Map.of();
        Map<UUID, LiveAttendance.Attendance> attended = attendance.attendance(courseId, users);
        Map<UUID, CourseGradebook.OfficialGrade> graded = c.approval() ? gradebook.official(courseId, users, now) : Map.of();
        Set<UUID> endorsed = endorsements.endorsedUserIds(courseId);

        Map<UUID, ParticipantStatus> out = new LinkedHashMap<>();
        for (UUID u : users) {
            Set<UUID> done = new HashSet<>(completed.getOrDefault(u, Set.of()));
            done.addAll(exempt.getOrDefault(u, Set.of()));   // exempted by the institution: completed (spec front E §10)
            CourseGradebook.OfficialGrade official = graded.get(u);
            Grade grade = official == null ? null : Grade.of(official);
            List<RequiredItem> pending = new ArrayList<>();
            Map<UUID, ActivityCell> mine = cells.getOrDefault(u, Map.of());
            Set<UUID> frozenMissed = missedAtClose.getOrDefault(u, Set.of());
            int requiredDone = 0, missedClosed = 0;
            for (RequiredItem item : required) {
                if (done.contains(item.itemId())) {
                    requiredDone++;
                    continue;
                }
                boolean gradable = item.kind().isGradable();
                ActivityCell cell = gradable ? mine.get(item.itemId()) : null;
                boolean missed = cell != null && cell.state() == State.MISSED;
                if (missed || (gradable && frozenMissed.contains(item.itemId()))) missedClosed++;
                if (pending.size() < MAX_PENDING) pending.add(item);
            }
            Inputs in = new Inputs(requiredDone, required.size(), missedClosed, attended.get(u), grade, endorsed.contains(u));
            out.put(u, new ParticipantStatus(u, requiredDone, required.size(), List.copyOf(pending), in.attendance(), in.grade(),
                    in.endorsed(), CertificateRules.participation(c, in), CertificateRules.approval(c, in)));
        }
        return out;
    }
}
