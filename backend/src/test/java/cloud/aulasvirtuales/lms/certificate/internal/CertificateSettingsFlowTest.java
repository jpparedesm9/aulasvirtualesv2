package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Configuración del certificado de un curso: la lee quien emite o edita el curso y la cambia quien edita el curso. */
class CertificateSettingsFlowTest extends CertificateFlowSupport {

    @Test
    void defaultsWhenNeverConfigured() {
        link("Lectura");
        assertThat(api.get(teacher, certificate())).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":false,"approval":false,"minAttendancePercent":null,"minGradePercent":70,"requireEndorsement":false,
                 "requiredItems":1,"requiredAssignments":0,"canConfigure":true}""");
    }

    @Test
    void teacherConfigures() {
        link("Lectura");
        assignment("Ensayo");
        MvcTestResult put = configure(teacher, settings(true, true, 80, 60, true));
        assertThat(put).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":true,"approval":true,"minAttendancePercent":80,"minGradePercent":60,"requireEndorsement":true,
                 "requiredItems":2,"requiredAssignments":1,"canConfigure":true}""");
        assertThat(api.get(teacher, certificate())).hasStatusOk().bodyJson().isLenientlyEqualTo(TenantApi.body(put));

        // quitar el mínimo de asistencia y apagar la aprobación
        assertThat(configure(admin, settings(true, false, null, 70, false))).hasStatusOk();
        assertThat(api.get(teacher, certificate())).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"participation":true,"approval":false,"minAttendancePercent":null,"minGradePercent":70,"requireEndorsement":false}""");
    }

    @Test
    void assistantCanReadButNotConfigure() {
        assertThat(api.get(assistant, certificate())).hasStatusOk().bodyJson().extractingPath("$.canConfigure").isEqualTo(false);
        assertThat(configure(assistant, settings(true, false, null, 70, false))).hasStatus(403);
        assertThat(api.get(teacher, certificate())).bodyJson().extractingPath("$.participation").isEqualTo(false);
    }

    @Test
    void studentGets403() {
        assertThat(api.get(student, certificate())).hasStatus(403);
        assertThat(configure(student, settings(true, false, null, 70, false))).hasStatus(403);
        assertThat(api.get(outsider, certificate())).hasStatus(403);
    }

    @Test
    void approvalNeedsSomethingThatCountsInTheGradebook() {
        link("Lectura");
        assertThat(api.get(teacher, certificate())).bodyJson().extractingPath("$.gradedItems").isEqualTo(false);
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("CERTIFICATE_NO_GRADED_ITEMS");

        // un ítem cualitativo no da nota
        assertThat(api.post(teacher, base() + "/gradebook/structure/items",
                "{\"categoryId\":null,\"source\":\"QUALITATIVE\",\"name\":\"Actitud\",\"labels\":[\"Buena\",\"Regular\"]}")).hasStatus(201);
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatus(422);

        // la nota oficial sale del libro: una tarea que no es obligatoria para el certificado también cuenta (spec frente E §10)
        String essay = assignment("Ensayo");
        assertThat(api.put(teacher, "/api/tenant/items/" + essay + "/required-for-certificate", "{\"required\":false}")).hasStatusOk();
        MvcTestResult ok = configure(teacher, settings(false, true, null, 70, false));
        assertThat(ok).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":true,"requiredAssignments":0,"gradedItems":true}""");
    }

    @Test
    void aManualGradebookItemIsEnoughForApproval() {
        link("Lectura");
        assertThat(api.post(teacher, base() + "/gradebook/structure/items",
                "{\"categoryId\":null,\"source\":\"MANUAL\",\"name\":\"Examen\",\"maxPoints\":20}")).hasStatus(201);
        assertThat(configure(teacher, settings(false, true, null, 70, false))).hasStatusOk()
                .bodyJson().extractingPath("$.approval").isEqualTo(true);
    }

    @Test
    void outOfRangeIs422() {
        for (String body : new String[] {settings(true, false, null, 0, false), settings(true, false, null, 101, false),
                settings(true, false, 0, 70, false), settings(true, false, 101, 70, false),
                "{\"participation\":true,\"approval\":false,\"requireEndorsement\":false}"}) {
            assertThat(configure(teacher, body)).as(body).hasStatus(422)
                    .bodyJson().extractingPath("$.code").isEqualTo("CERTIFICATE_INVALID_CONFIG");
        }
        assertThat(configure(teacher, settings(true, false, 1, 1, false))).hasStatusOk();
        assertThat(configure(teacher, settings(true, false, 100, 100, false))).hasStatusOk();
    }

    @Test
    void closedPeriodBlocksSettings() {
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, base(), "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();

        assertThat(configure(teacher, settings(true, false, null, 70, false))).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
        // el permiso va antes que el periodo
        assertThat(configure(assistant, settings(true, false, null, 70, false))).hasStatus(403);
        // se sigue leyendo, sin poder configurar
        assertThat(api.get(teacher, certificate())).hasStatusOk().bodyJson().extractingPath("$.canConfigure").isEqualTo(false);
    }

    @Test
    void unknownCourseIs404() {
        assertThat(api.get(admin, "/api/tenant/courses/" + java.util.UUID.randomUUID() + "/certificate")).hasStatus(404);
    }

    @Test
    void courseAccessTellsWhoIssuesCertificates() {
        String access = base() + "/access";
        assertThat(api.get(teacher, access)).hasStatusOk().bodyJson().extractingPath("$.canIssueCertificates").isEqualTo(true);
        assertThat(api.get(assistant, access)).hasStatusOk().bodyJson().extractingPath("$.canIssueCertificates").isEqualTo(true);
        assertThat(api.get(admin, access)).hasStatusOk().bodyJson().extractingPath("$.canIssueCertificates").isEqualTo(true);
        assertThat(api.get(student, access)).hasStatusOk().bodyJson().extractingPath("$.canIssueCertificates").isEqualTo(false);
    }
}
