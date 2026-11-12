package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
    void disabledCourse() {
        link("Lectura");
        assertThat(me(student)).hasStatusOk().bodyJson().doesNotHavePath("$.participation").doesNotHavePath("$.requiredTotal")
                .doesNotHavePath("$.grade").extractingPath("$.enabled").isEqualTo(false);
    }
}
