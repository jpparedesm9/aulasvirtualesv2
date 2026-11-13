package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.calendar.LiveAttendance.Attendance;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateRules.Grade;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateRules.Inputs;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook.OfficialGrade;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Las reglas del certificado (spec frente C §4.1–§4.3, frente E §10), sin base de datos. La nota es la oficial del calificador: {@code
 * grade(earned, possible, ungraded, awaiting)} arma la de un libro «Suma de puntos» (definitiva sin pendientes; las entregas sin
 * calificar son pendientes).
 */
class CertificateRulesTest {

    static final UUID COURSE = UUID.randomUUID();
    static final Attendance NO_SESSIONS = new Attendance(0, 0);
    static final Grade GOOD = grade("8", "10", 0, 0);

    static Grade grade(String earned, String possible, int ungraded, int awaiting) {
        BigDecimal p = new BigDecimal(possible);
        BigDecimal ratio = p.signum() == 0 ? null : new BigDecimal(earned).divide(p, MathContext.DECIMAL128);
        int pending = ungraded + awaiting;
        return Grade.of(new OfficialGrade(ratio, pending == 0, pending, ungraded));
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

    /** «Sin nota» definitiva (nada cuenta: todo exonerado o sin ítems publicados) no es un 0 %: ni «no alcanza» ni con porcentaje. */
    @Test
    void aDefinitiveGradeWithoutAnyRatioIsNotZero() {
        Grade none = Grade.of(new OfficialGrade(null, true, 0, 0));
        assertThat(CertificateRules.approval(approval(), done(none))).isEqualTo(Outcome.IN_PROGRESS);
        assertThat(none.percent()).isNull();
        assertThat(none.reaches(1)).isFalse();
        // un 0 de verdad sí es «no alcanza»
        assertThat(CertificateRules.approval(approval(), done(grade("0", "10", 0, 0)))).isEqualTo(Outcome.NOT_REACHED);
    }

    @Test
    void theGradeShowsWhatIsStillPending() {
        Grade g = Grade.of(new OfficialGrade(new BigDecimal("0.62499"), false, 3, 1));
        assertThat(g.percent()).isEqualTo(62);                     // truncado, solo para mostrar
        assertThat(g.reaches(62)).isTrue();
        assertThat(g.reaches(63)).isFalse();
        assertThat(g.ungraded()).isEqualTo(1);
        assertThat(g.awaitingSubmission()).isEqualTo(2);
        assertThat(Grade.of(new OfficialGrade(new BigDecimal("1.1"), true, 0, 0)).percent()).isEqualTo(110);   // puntos extra
    }

    @Test
    void aGradeThatIsNotDefinitiveIsInProgressEvenAboveTheMinimum() {
        Grade open = Grade.of(new OfficialGrade(new BigDecimal("0.9"), false, 1, 0));
        assertThat(CertificateRules.approval(approval(), done(open))).isEqualTo(Outcome.IN_PROGRESS);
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
    void anOpenUnsubmittedRequiredTaskKeepsTheApprovalInProgressEvenWithADefinitiveGrade() {
        // la tarea que falta sigue abierta y no cuenta en la nota (0 % bajo «Porcentajes» o llegada tras el cierre de su bloque): la
        // nota es definitiva, pero la tarea obligatoria no está resuelta (ADR-0112: solo la cerrada sin entrega)
        assertThat(CertificateRules.approval(approval(), new Inputs(2, 3, 0, NO_SESSIONS, grade("10", "10", 0, 0), false)))
                .isEqualTo(Outcome.IN_PROGRESS);
    }

    @Test
    void anUngradedSubmissionDoesNotHideAnOpenRequiredTask() {
        // A entregada sin calificar (completada) y B abierta sin entrega: «en curso», no «calificando»
        assertThat(CertificateRules.approval(approval(), new Inputs(1, 2, 0, NO_SESSIONS, grade("0", "0", 1, 1), false)))
                .isEqualTo(Outcome.IN_PROGRESS);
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
