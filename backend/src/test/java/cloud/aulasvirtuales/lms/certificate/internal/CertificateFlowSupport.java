package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.LiveAttendance;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.material.CourseCompletion;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Institución con un curso, una sección publicada, una docente («Profesor»), un «Profesor sin edición», una alumna y una persona sin
 * matrícula. El reloj del certificado es un espía (hora real salvo que la prueba lo fije); las puertas que lee la lista de participantes
 * también lo son (llaman a la real), para contar llamadas por petición, y el generador de códigos (para provocar choques). Todas
 * las subclases comparten el contexto.
 */
abstract class CertificateFlowSupport extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @MockitoSpyBean CertificateClock clock;
    @MockitoSpyBean CourseCompletion completionPort;
    @MockitoSpyBean CourseGradebook gradesPort;
    @MockitoSpyBean LiveAttendance attendancePort;
    @MockitoSpyBean CourseGroups groupsPort;
    @MockitoSpyBean Enrollments enrollmentsPort;
    @MockitoSpyBean UserAccounts accountsPort;
    @MockitoSpyBean CodeGenerator codes;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, teacher, assistant, student, outsider;
    String courseId, sectionId, teacherId, assistantId, studentId, outsiderId;

    @BeforeEach
    void seedCourse() {
        t = fixtures.provision("cert");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CER1\",\"fullName\":\"Certificado 1\"}"), "$.id");
        teacherId = api.createUser(admin, "profe");
        assistantId = api.createUser(admin, "ayudante");
        studentId = api.createUser(admin, "alumna");
        outsiderId = api.createUser(admin, "visita");
        enrol(teacherId, "teacher", false);
        enrol(assistantId, "assistant", false);
        enrol(studentId, "student", false);
        teacher = api.login("profe", "ClaveUser123");
        assistant = api.login("ayudante", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        outsider = api.login("visita", "ClaveUser123");
        sectionId = TenantApi.json(api.post(teacher, base() + "/sections", "{\"title\":\"Unidad 1\"}"), "$.id");
        publication("sections", sectionId, "{\"status\":\"PUBLISHED\"}");
    }

    String base() { return "/api/tenant/courses/" + courseId; }

    String certificate() { return base() + "/certificate"; }

    void enrol(String userId, String role, boolean suspended) {
        assertThat(api.post(admin, base() + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\",\"suspended\":%s}".formatted(userId, role, suspended))).hasStatus(201);
    }

    void publication(String kind, String id, String body) {
        assertThat(api.put(teacher, "/api/tenant/" + kind + "/" + id + "/publication", body)).hasStatusOk();
    }

    /** Enlace publicado en la sección (obligatorio por defecto). */
    String link(String title) {
        String id = draftLink(title);
        publication("items", id, "{\"status\":\"PUBLISHED\"}");
        return id;
    }

    /** Enlace en borrador en la sección. */
    String draftLink(String title) {
        var r = api.post(teacher, "/api/tenant/sections/" + sectionId + "/items",
                "{\"kind\":\"LINK\",\"title\":\"%s\",\"url\":\"https://example.org/doc\"}".formatted(title));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    /** Tarea publicada en la sección (obligatoria por defecto). */
    String assignment(String title) { return assignment(title, 10, null); }

    /** Tarea publicada de {@code maxPoints} puntos con fecha de entrega {@code dueAt} (nula = sin fecha) y sin fecha de corte. */
    String assignment(String title, int maxPoints, java.time.Instant dueAt) {
        var r = api.post(teacher, base() + "/assignments/sections/" + sectionId,
                ("{\"title\":\"%s\",\"instructions\":\"Escribe.\",\"acceptFiles\":false,\"acceptText\":true,\"acceptLink\":false,"
                        + "\"maxPoints\":%d,\"dueAt\":%s}").formatted(title, maxPoints, dueAt == null ? "null" : "\"" + dueAt + "\""));
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.itemId");
        publication("items", id, "{\"status\":\"PUBLISHED\"}");
        return id;
    }

    MvcTestResult configure(String token, String json) { return api.put(token, certificate(), json); }

    static String settings(boolean participation, boolean approval, Integer minAttendance, int minGrade, boolean endorsement) {
        return "{\"participation\":%s,\"approval\":%s,\"minAttendancePercent\":%s,\"minGradePercent\":%d,\"requireEndorsement\":%s}"
                .formatted(participation, approval, minAttendance, minGrade, endorsement);
    }
}
