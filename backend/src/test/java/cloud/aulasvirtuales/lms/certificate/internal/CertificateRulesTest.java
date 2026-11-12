package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.assignment.CourseGrades.Grade;
import cloud.aulasvirtuales.lms.calendar.LiveAttendance.Attendance;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateRules.Inputs;
import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Las reglas del certificado (spec frente C §4.1–§4.3), sin base de datos. */
class CertificateRulesTest {

    static final UUID COURSE = UUID.randomUUID();
    static final Attendance NO_SESSIONS = new Attendance(0, 0);
    static final Grade GOOD = grade("8", "10", 0, 0);

    static Grade grade(String earned, String possible, int ungraded, int awaiting) {
        return new Grade(new BigDecimal(earned), new BigDecimal(possible), ungraded, awaiting, Set.of());
    }

    static CertificateConfig participation() { return new CertificateConfig(COURSE, true, false, null, 70, false); }

    static CertificateConfig approval() { return new CertificateConfig(COURSE, false, true, null, 70, false); }

    static Inputs done(Grade g) { return new Inputs(3, 3, 0, NO_SESSIONS, g, false); }

    @Test
    void participationNotEnabled() {
        CertificateConfig off = CertificateConfig.disabled(COURSE);
        assertThat(off.participation()).isFalse();
        assertThat(off.approval()).isFalse();
        assertThat(off.minGradePercent()).isEqualTo(70);
        assertThat(CertificateRules.participation(off, done(GOOD))).isEqualTo(Outcome.NOT_ENABLED);
        assertThat(CertificateRules.approval(off, done(GOOD))).isEqualTo(Outcome.NOT_ENABLED);
        assertThat(CertificateRules.approval(participation(), done(GOOD))).isEqualTo(Outcome.NOT_ENABLED);
    }

    @Test
    void requiredItemsIncomplete() {
        Inputs in = new Inputs(2, 3, 0, NO_SESSIONS, GOOD, true);
        assertThat(CertificateRules.participation(participation(), in)).isEqualTo(Outcome.IN_PROGRESS);
        assertThat(CertificateRules.approval(approval(), in)).isEqualTo(Outcome.IN_PROGRESS);
    }

    @Test
    void noRequiredItemsMeetsTheCommonCriteria() {
        assertThat(CertificateRules.participation(participation(), new Inputs(0, 0, 0, NO_SESSIONS, null, false))).isEqualTo(Outcome.QUALIFIED);
    }

    @Test
    void attendanceBelowTheMinimum() {
        CertificateConfig c = new CertificateConfig(COURSE, true, false, 80, 70, false);
        assertThat(CertificateRules.participation(c, new Inputs(3, 3, 0, new Attendance(5, 3), null, false))).isEqualTo(Outcome.IN_PROGRESS);
        assertThat(CertificateRules.participation(c, new Inputs(3, 3, 0, new Attendance(5, 4), null, false))).isEqualTo(Outcome.QUALIFIED);
    }

    @Test
    void noSessionsHeldMeetsAnAttendanceMinimum() {
        CertificateConfig c = new CertificateConfig(COURSE, true, false, 80, 70, false);
        assertThat(CertificateRules.participation(c, new Inputs(3, 3, 0, NO_SESSIONS, null, false))).isEqualTo(Outcome.QUALIFIED);
    }

    @Test
    void endorsementRequired() {
        CertificateConfig c = new CertificateConfig(COURSE, true, true, null, 70, true);
        Inputs notYet = new Inputs(3, 3, 0, NO_SESSIONS, GOOD, false);
        Inputs given = new Inputs(3, 3, 0, NO_SESSIONS, GOOD, true);
        assertThat(CertificateRules.participation(c, notYet)).isEqualTo(Outcome.AWAITING_ENDORSEMENT);
        assertThat(CertificateRules.approval(c, notYet)).isEqualTo(Outcome.AWAITING_ENDORSEMENT);
        assertThat(CertificateRules.participation(c, given)).isEqualTo(Outcome.QUALIFIED);
        assertThat(CertificateRules.approval(c, given)).isEqualTo(Outcome.QUALIFIED);
    }

    @Test
    void endorsementDoesNotSkipTheCommonCriteria() {
        CertificateConfig c = new CertificateConfig(COURSE, true, false, null, 70, true);
        assertThat(CertificateRules.participation(c, new Inputs(1, 3, 0, NO_SESSIONS, null, true))).isEqualTo(Outcome.IN_PROGRESS);
    }

    @Test
    void approvalWithAnUngradedSubmission() {
        assertThat(CertificateRules.approval(approval(), done(grade("8", "10", 1, 0)))).isEqualTo(Outcome.AWAITING_GRADING);
        // sin calificar va antes que sin entregar
        assertThat(CertificateRules.approval(approval(), done(grade("8", "10", 1, 1)))).isEqualTo(Outcome.AWAITING_GRADING);
    }

    @Test
    void approvalWithAMissingSubmission() {
        assertThat(CertificateRules.approval(approval(), done(grade("8", "10", 0, 1)))).isEqualTo(Outcome.IN_PROGRESS);
    }

    @Test
    void approvalWithNothingToGrade() {
        assertThat(CertificateRules.approval(approval(), done(grade("0", "0", 0, 0)))).isEqualTo(Outcome.IN_PROGRESS);
    }

    @Test
    void approvalJustBelowTheMinimum() {
        assertThat(CertificateRules.approval(approval(), done(grade("69.99", "100", 0, 0)))).isEqualTo(Outcome.NOT_REACHED);
    }

    @Test
    void approvalExactlyAtTheMinimum() {
        assertThat(CertificateRules.approval(approval(), done(grade("70", "100", 0, 0)))).isEqualTo(Outcome.QUALIFIED);
        assertThat(CertificateRules.approval(approval(), done(grade("7", "10", 0, 0)))).isEqualTo(Outcome.QUALIFIED);
    }

    @Test
    void notReachedComesBeforeTheEndorsement() {
        CertificateConfig c = new CertificateConfig(COURSE, false, true, null, 70, true);
        assertThat(CertificateRules.approval(c, done(grade("5", "10", 0, 0)))).isEqualTo(Outcome.NOT_REACHED);
    }

    @Test
    void bothEnabledAndPassingAreBothQualified() {
        CertificateConfig both = new CertificateConfig(COURSE, true, true, 50, 70, false);
        Inputs in = new Inputs(3, 3, 0, new Attendance(4, 2), GOOD, false);
        assertThat(CertificateRules.participation(both, in)).isEqualTo(Outcome.QUALIFIED);
        assertThat(CertificateRules.approval(both, in)).isEqualTo(Outcome.QUALIFIED);
    }

    // ---- tarea obligatoria cerrada sin entrega (Ruling 11): resuelta con 0 para la aprobación, pendiente para la participación

    /** 2 de 3 obligatorios completados; el que falta es una tarea cerrada sin entrega (1 punto, ya sumado a {@code possible}). */
    static Inputs missedOne(Grade g, boolean endorsed) { return new Inputs(2, 3, 1, NO_SESSIONS, g, endorsed); }

    @Test
    void closedUnsubmittedAssignmentResolvesTheApproval() {
        CertificateConfig both = new CertificateConfig(COURSE, true, true, null, 70, false);
        Inputs in = missedOne(grade("10", "11", 0, 0), false);
        assertThat(CertificateRules.approval(both, in)).isEqualTo(Outcome.QUALIFIED);
        assertThat(CertificateRules.participation(both, in)).isEqualTo(Outcome.IN_PROGRESS);
    }

    @Test
    void closedUnsubmittedAssignmentStillWaitsForTheEndorsement() {
        CertificateConfig c = new CertificateConfig(COURSE, true, true, null, 70, true);
        assertThat(CertificateRules.approval(c, missedOne(grade("10", "11", 0, 0), false))).isEqualTo(Outcome.AWAITING_ENDORSEMENT);
        assertThat(CertificateRules.approval(c, missedOne(grade("10", "11", 0, 0), true))).isEqualTo(Outcome.QUALIFIED);
        assertThat(CertificateRules.participation(c, missedOne(grade("10", "11", 0, 0), true))).isEqualTo(Outcome.IN_PROGRESS);
    }

    @Test
    void closedUnsubmittedAssignmentCanLeaveTheGradeShort() {
        CertificateConfig both = new CertificateConfig(COURSE, true, true, null, 70, false);
        Inputs in = missedOne(grade("5", "11", 0, 0), false);
        assertThat(CertificateRules.approval(both, in)).isEqualTo(Outcome.NOT_REACHED);
        assertThat(CertificateRules.participation(both, in)).isEqualTo(Outcome.IN_PROGRESS);
    }

    @Test
    void closedUnsubmittedAssignmentDoesNotCoverOtherMissingItems() {
        // 1 de 3 completados y solo uno de los dos que faltan es una tarea cerrada sin entrega
        assertThat(CertificateRules.approval(approval(), new Inputs(1, 3, 1, NO_SESSIONS, grade("10", "11", 0, 0), false)))
                .isEqualTo(Outcome.IN_PROGRESS);
    }

    @Test
    void participationIsIndependentOfTheGrade() {
        CertificateConfig both = new CertificateConfig(COURSE, true, true, null, 70, false);
        Inputs failing = done(grade("3", "10", 0, 0));
        assertThat(CertificateRules.participation(both, failing)).isEqualTo(Outcome.QUALIFIED);
        assertThat(CertificateRules.approval(both, failing)).isEqualTo(Outcome.NOT_REACHED);
    }
}
