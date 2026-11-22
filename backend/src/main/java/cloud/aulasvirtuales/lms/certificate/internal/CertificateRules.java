package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.calendar.LiveAttendance.Attendance;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook.OfficialGrade;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Class: CertificateRules
 *
 * Pure per-participant decision (spec front C §4.1–§4.3, front E §10), with no database. The two types are independent: whoever
 * passes also meets participation. Common criteria: all required items completed (an assignment exempted in the gradebook
 * counts as completed) and minimum attendance (with no minimum or no sessions held, it is met). For approval, a required
 * assignment with no submission and a due date that has passed counts as resolved (worth 0 in the grade, ADR-0112); for participation it stays
 * pending: whoever did not submit did not complete it. The grade is the grader's official one («Mis notas», over all the course's assignments
 * and what is published, ADR-0115) and it must also be definitive.
 */
final class CertificateRules {

    /**
     * Class: Grade
     *
      * The course's official grade for the certificate. {@code ratio}: exact 0..1 (can exceed 1 with extra points), null = "no grade"
      * (nothing counts), never a 0; {@code definitive}: nothing is pending; {@code pending}: pending cells (includes ungraded
      * submissions); {@code ungraded}: ungraded submissions that count.
     */
    record Grade(BigDecimal ratio, boolean definitive, int pending, int ungraded) {

        static Grade of(OfficialGrade g) { return new Grade(g.ratio(), g.definitive(), g.pending(), g.ungradedSubmissions()); }

        /** Pending items that are not submissions awaiting grading (assignments not submitted, empty manual cells). */
        int awaitingSubmission() { return Math.max(0, pending - ungraded); }

        /** Whole percentage, truncated, for display only; null with no grade. */
        Integer percent() {
            return ratio == null ? null : ratio.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.DOWN).intValueExact();
        }

        /** {@code ratio * 100 >= minPercent}, without rounding; false with no grade. */
        boolean reaches(int minPercent) {
            return ratio != null && ratio.multiply(BigDecimal.valueOf(100)).compareTo(BigDecimal.valueOf(minPercent)) >= 0;
        }
    }

    /**
     * Class: Inputs
     *
      * What is known about the participant. {@code requiredDone}: required items completed (or exempted); {@code missedClosed}: of those not
      * completed, how many are assignments with no submission and a due date that has passed; {@code grade}: the official grade, null if the course does not have
      * approval enabled.
     */
    record Inputs(int requiredDone, int requiredTotal, int missedClosed, Attendance attendance, Grade grade, boolean endorsed) { }

    private CertificateRules() { }

    /**
     * Function: participation
     *
      * Participation state: NOT_ENABLED if the course does not enable it; IN_PROGRESS if required items or attendance are missing; otherwise the
      * endorsement decides (AWAITING_ENDORSEMENT or QUALIFIED).
     */
    static Outcome participation(CertificateConfig c, Inputs in) {
        if (!c.participation()) return Outcome.NOT_ENABLED;
        if (!common(c, in, in.requiredDone())) return Outcome.IN_PROGRESS;
        return endorsement(c, in);
    }

    /**
     * Function: approval
     *
      * Grading if there are ungraded submissions; in progress while the grade is not definitive or if, definitive, there is no grade ("no grade":
      * nothing counts, e.g. everything exempted; never taken as 0 % nor as "does not reach").
     */
    static Outcome approval(CertificateConfig c, Inputs in) {
        if (!c.approval()) return Outcome.NOT_ENABLED;
        if (!common(c, in, in.requiredDone() + in.missedClosed())) return Outcome.IN_PROGRESS;
        Grade g = in.grade();
        if (g == null) return Outcome.IN_PROGRESS;
        if (g.ungraded() > 0) return Outcome.AWAITING_GRADING;
        if (!g.definitive() || g.ratio() == null) return Outcome.IN_PROGRESS;
        if (!g.reaches(c.minGradePercent())) return Outcome.NOT_REACHED;
        return endorsement(c, in);
    }

        /** {@code done}: required items that count as done for this type. */
    private static boolean common(CertificateConfig c, Inputs in, int done) {
        return done == in.requiredTotal() && in.attendance().reaches(c.minAttendancePercent());
    }

    private static Outcome endorsement(CertificateConfig c, Inputs in) {
        return c.requireEndorsement() && !in.endorsed() ? Outcome.AWAITING_ENDORSEMENT : Outcome.QUALIFIED;
    }
}
