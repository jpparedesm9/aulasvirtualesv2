package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** «Tu certificado»: lo que le falta a un estudiante del curso, calculado al vuelo. */
class MyCertificateStatusFlowTest extends CertificateFlowSupport {

    MvcTestResult me(String token) { return api.get(token, certificate() + "/me"); }

    void complete(String itemId) {
        assertThat(api.post(student, base() + "/items/" + itemId + "/progress/complete", "{}")).hasStatusOk();
    }

    @Test
    void studentSeesWhatIsMissing() {
        String reading = link("Lectura");
        link("Glosario");
        assertThat(configure(teacher, settings(true, false, 75, 70, false))).hasStatusOk();

        complete(reading);
        assertThat(me(student)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"enabled":true,"participation":"IN_PROGRESS","approval":"NOT_ENABLED","requiredDone":1,"requiredTotal":2,
                 "pending":[{"title":"Glosario"}],"attendance":{"held":0,"attended":0,"percent":null,"minPercent":75},"grade":null,
                 "requireEndorsement":false,"endorsed":false}""");

        String glossary = TenantApi.<String>json(me(student), "$.pending[0].itemId");
        complete(glossary);
        assertThat(me(student)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":"QUALIFIED","requiredDone":2,"requiredTotal":2,"pending":[]}""");
    }

    @Test
    void approvalShowsTheGrade() {
        assignment("Ensayo");
        assertThat(configure(teacher, settings(false, true, null, 60, false))).hasStatusOk();
        assertThat(me(student)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"enabled":true,"participation":"NOT_ENABLED","approval":"IN_PROGRESS","requiredDone":0,"requiredTotal":1,
                 "grade":{"percent":null,"minPercent":60,"ungraded":0,"awaitingSubmission":1}}""");
    }

    /**
     * Ruling 11, cruzando puertas y evaluador: una tarea obligatoria cerrada sin entrega cuenta 0 y queda resuelta para la aprobación
     * (10 de 11 puntos ≥ 70 %), pero sigue pendiente para la participación. Igual por «Tu certificado» y por la lista.
     */
    @Test
    void closedUnsubmittedAssignmentCountsZeroForApprovalOnly() {
        String essay = assignment("Ensayo");
        assignment("Quiz", 1, Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS));
        assertThat(configure(teacher, settings(true, true, null, 70, false))).hasStatusOk();
        assertThat(api.put(student, base() + "/assignments/" + essay + "/submission",
                "{\"text\":\"Mi ensayo\",\"linkUrl\":null,\"assetIds\":[]}")).hasStatusOk();
        assertThat(api.put(teacher, base() + "/assignments/" + essay + "/submissions/" + studentId + "/grade", "{\"points\":10}"))
                .hasStatusOk();

        assertThat(me(student)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":"IN_PROGRESS","approval":"QUALIFIED","requiredDone":1,"requiredTotal":2,"pending":[{"title":"Quiz"}],
                 "grade":{"percent":90,"minPercent":70,"ungraded":0,"awaitingSubmission":0}}""");
        assertThat(api.get(teacher, certificate() + "/participants")).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"rows":[{"userId":"%s","requiredDone":1,"requiredTotal":2,"grade":{"percent":90,"ungraded":0,"awaitingSubmission":0},
                  "participation":"IN_PROGRESS","approval":"QUALIFIED"}]}""".formatted(studentId));

        // con una nota que no llega, la aprobación queda resuelta en «no alcanza», no «en curso»
        assertThat(api.put(teacher, base() + "/assignments/" + essay + "/submissions/" + studentId + "/grade", "{\"points\":5}"))
                .hasStatusOk();
        assertThat(me(student)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":"IN_PROGRESS","approval":"NOT_REACHED","grade":{"percent":45}}""");
    }

    @Test
    void scheduledItemJoinsTheTotalWhenLive() {
        complete(link("Lectura"));
        String later = draftLink("Más tarde");
        Instant inOneHour = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        publication("items", later, "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(inOneHour));
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();

        assertThat(me(student)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":"QUALIFIED","requiredDone":1,"requiredTotal":1}""");

        doReturn(Instant.now().plus(2, ChronoUnit.HOURS)).when(clock).now();
        assertThat(me(student)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":"IN_PROGRESS","requiredDone":1,"requiredTotal":2,"pending":[{"title":"Más tarde"}]}""");
    }

    @Test
    void suspendedEnrolmentStillGetsItsStatus() {
        String other = api.createUser(admin, "suspendida");
        enrol(other, "student", true);
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        assertThat(me(api.login("suspendida", "ClaveUser123"))).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"enabled":true,"participation":"QUALIFIED","requiredDone":0,"requiredTotal":0}""");
    }

    @Test
    void teacherGets404() {
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        assertThat(me(teacher)).hasStatus(404);
        assertThat(me(assistant)).hasStatus(404);
        assertThat(me(admin)).hasStatus(404);
        assertThat(me(outsider)).hasStatus(404);
    }

    @Test
    void expiredEnrolmentStillGetsItsStatus() {
        String other = api.createUser(admin, "vencida");
        var r = api.post(admin, base() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(other));
        assertThat(r).hasStatus(201);
        assertThat(api.patch(admin, base() + "/enrollments/" + TenantApi.json(r, "$[0].id"),
                "{\"endsAt\":\"%s\"}".formatted(Instant.now().minus(1, ChronoUnit.DAYS)))).hasStatusOk();
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        assertThat(me(api.login("vencida", "ClaveUser123"))).hasStatusOk().bodyJson().extractingPath("$.enabled").isEqualTo(true);
    }

    /** Quien mira la ficha (también un editor) solo se busca a sí mismo: no se cargan todos los estudiantes del curso. */
    @Test
    void eligibilityLooksUpOnlyTheCaller() {
        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatusOk();
        clearInvocations(enrollmentsPort);
        assertThat(me(student)).hasStatusOk();
        assertThat(me(teacher)).hasStatus(404);
        verify(enrollmentsPort).isStudentAnyState(UUID.fromString(studentId), UUID.fromString(courseId));
        verify(enrollmentsPort).isStudentAnyState(UUID.fromString(teacherId), UUID.fromString(courseId));
        verify(enrollmentsPort, never()).studentIdsAnyState(any());
    }

    @Test
    void disabledCourse() {
        link("Lectura");
        assertThat(me(student)).hasStatusOk().bodyJson().doesNotHavePath("$.participation").doesNotHavePath("$.requiredTotal")
                .doesNotHavePath("$.grade").extractingPath("$.enabled").isEqualTo(false);
    }
}
