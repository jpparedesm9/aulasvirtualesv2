package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Un curso cuyo periodo está cerrado es de solo lectura también en el calendario: sus eventos (sueltos, series y portadas) no se crean,
 * editan ni borran (409 {@code COURSE_READ_ONLY}, tras el permiso: quien no edita sigue recibiendo 403), pero se listan, se responde a la
 * asistencia y los eventos de la institución no cambian. Los recordatorios los cubre CalendarJobsTest.
 */
@Import(ReadOnlyCourseEventFlowTest.MemoryStorage.class)
class ReadOnlyCourseEventFlowTest extends AbstractIntegrationTest {
    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired cloud.aulasvirtuales.lms.calendar.internal.RecordingStore recordings;
    @MockitoBean CalendarClock clock;
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, courseId, period;

    static final String EVENT = """
            {"title":"Clase en vivo","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"}""";
    static final String WEEKLY = """
            {"title":"Clase semanal","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
             "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123",
             "recurrence":{"freq":"WEEKLY","interval":1,"weekdays":["TU"],"count":4}}""";

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z"));
        t = fixtures.provision("roev");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"RO1\",\"fullName\":\"Solo lectura 1\"}"), "$.id");
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        UUID studentId = UUID.fromString(api.createUser(admin, "alumna"));
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
    }

    private void enrol(UUID userId, String roleCode) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, roleCode))).hasStatus(201);
    }

    /** Asigna el curso a un periodo y lo cierra; todo el montaje (eventos, series) va antes. */
    private void close() {
        period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        status("CLOSED");
    }

    private void status(String status) {
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"%s\"}".formatted(status))).hasStatusOk();
    }

    private static void readOnly(MvcTestResult r) {
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
    }

    private String events() { return "/api/tenant/courses/" + courseId + "/events"; }
    private static String event(String id) { return "/api/tenant/events/" + id; }

    @Test
    void courseEventsCannotBeCreatedEditedOrDeletedInAReadOnlyCourse() {
        String single = TenantApi.json(api.post(teacher, events(), EVENT), "$.id");
        String series = TenantApi.json(api.post(teacher, events(), WEEKLY), "$.id");
        close();

        readOnly(api.post(teacher, events(), EVENT));
        readOnly(api.post(teacher, events(), WEEKLY));
        readOnly(api.patch(teacher, event(single), "{\"title\":\"Otro\"}"));
        readOnly(api.patch(admin, event(single), "{\"title\":\"Otro\"}"));
        readOnly(api.patch(teacher, event(series) + "?scope=THIS", "{\"title\":\"Otro\"}"));
        readOnly(api.patch(teacher, event(series) + "?scope=ALL", "{\"title\":\"Otro\"}"));
        readOnly(api.delete(teacher, event(single)));
        readOnly(api.delete(teacher, event(series) + "?scope=THIS"));
        readOnly(api.delete(teacher, event(series) + "?scope=ALL"));
        // la portada también es una escritura del curso
        readOnly(api.post(teacher, "/api/tenant/events/cover",
                "{\"courseId\":\"%s\",\"filename\":\"portada.png\",\"contentType\":\"image/png\",\"sizeBytes\":10}".formatted(courseId)));

        assertThat(TenantApi.<String>json(api.get(teacher, event(single)), "$.title")).isEqualTo("Clase en vivo");
        status("ACTIVE");   // reabierto: todo vuelve a funcionar
        assertThat(api.patch(teacher, event(single), "{\"title\":\"Otro\"}")).hasStatusOk();
        assertThat(api.post(teacher, events(), EVENT)).hasStatus(201);
    }

    @Test
    void whoCannotEditStillGets403() {
        String id = TenantApi.json(api.post(teacher, events(), EVENT), "$.id");
        close();

        assertThat(api.patch(student, event(id), "{\"title\":\"Otro\"}")).hasStatus(403);
        assertThat(api.delete(student, event(id))).hasStatus(403);
        assertThat(api.post(student, events(), EVENT)).hasStatus(403);
        assertThat(api.post(student, "/api/tenant/events/cover",
                "{\"courseId\":\"%s\",\"filename\":\"portada.png\",\"contentType\":\"image/png\",\"sizeBytes\":10}".formatted(courseId))).hasStatus(403);
    }

    @Test
    void theEventsAreStillListedAndTheirEditFlagIsOff() {
        String id = TenantApi.json(api.post(teacher, events(), EVENT), "$.id");
        assertThat(TenantApi.<Boolean>json(api.get(teacher, event(id)), "$.canEdit")).isTrue();
        close();

        var one = api.get(teacher, event(id));
        assertThat(one).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(one, "$.canEdit")).isFalse();
        var range = api.get(teacher, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z&courseId=" + courseId);
        assertThat(range).hasStatusOk();
        assertThat(TenantApi.<java.util.List<Boolean>>json(range, "$.events[?(@.id=='" + id + "')].canEdit")).containsExactly(false);
        assertThat(TenantApi.<java.util.List<String>>json(api.get(student, "/api/tenant/courses/" + courseId + "/calendar/upcoming"), "$.events[*].id"))
                .contains(id);
    }

    /**
     * {@code canViewAsEditor} es el permiso real de editar el evento, sin mirar el periodo: la interfaz lo usa para dos lecturas (la lista de
     * asistentes y las grabaciones), que el servidor sigue permitiendo en un curso cerrado. No da permiso de escritura ({@code canEdit}).
     */
    @Test
    void whoEditsKeepsTheEditorReadsInAReadOnlyCourse() {
        String id = TenantApi.json(api.post(teacher, events(), EVENT), "$.id");
        assertThat(TenantApi.<Boolean>json(api.get(teacher, event(id)), "$.canViewAsEditor")).isTrue();
        assertThat(TenantApi.<Boolean>json(api.get(student, event(id)), "$.canViewAsEditor")).isFalse();
        close();

        var one = api.get(teacher, event(id));
        assertThat(TenantApi.<Boolean>json(one, "$.canEdit")).isFalse();
        assertThat(TenantApi.<Boolean>json(one, "$.canViewAsEditor")).isTrue();
        assertThat(TenantApi.<Boolean>json(api.get(admin, event(id)), "$.canViewAsEditor")).isTrue();
        assertThat(TenantApi.<Boolean>json(api.get(student, event(id)), "$.canViewAsEditor")).isFalse();
        var range = api.get(teacher, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z&courseId=" + courseId);
        assertThat(TenantApi.<java.util.List<Boolean>>json(range, "$.events[?(@.id=='" + id + "')].canViewAsEditor")).containsExactly(true);
        // las dos lecturas que decide la bandera siguen respondiendo en el curso cerrado
        assertThat(api.get(teacher, event(id) + "/attendees")).hasStatusOk();
        assertThat(api.get(teacher, event(id) + "/recordings")).hasStatusOk();
        assertThat(api.get(student, event(id) + "/attendees")).hasStatus(403);
    }

    @Test
    void aRecordingCannotBeDeletedInAReadOnlyCourseButCanAfterReopening() {
        String id = TenantApi.json(api.post(teacher, events(), EVENT), "$.id");
        UUID recording = cloud.aulasvirtuales.lms.shared.tenant.TenantContext.runAs(t.tenantId(), () -> recordings.insert(
                new cloud.aulasvirtuales.lms.calendar.internal.RecordingStore.Row(null, UUID.fromString(id), UUID.randomUUID(), UUID.randomUUID(), null,
                        "FAILED", "import-failed", null, null, null, null, null, null, null, null, null)));
        close();

        assertThat(api.delete(student, event(id) + "/recordings/" + recording)).hasStatus(403);
        readOnly(api.delete(teacher, event(id) + "/recordings/" + recording));
        status("ACTIVE");
        assertThat(api.delete(teacher, event(id) + "/recordings/" + recording)).hasStatus(204);
    }

    @Test
    void institutionEventsAreUntouched() {
        close();
        String id = TenantApi.json(api.post(admin, "/api/tenant/events", EVENT), "$.id");
        assertThat(api.patch(admin, event(id), "{\"title\":\"Otro\"}")).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.get(admin, event(id)), "$.canEdit")).isTrue();
        assertThat(TenantApi.<Boolean>json(api.get(admin, event(id)), "$.canViewAsEditor")).isTrue();
        assertThat(api.delete(admin, event(id))).hasStatus(204);
    }

    @Test
    void attendanceCanStillBeAnswered() {
        String id = TenantApi.json(api.post(teacher, events(), EVENT), "$.id");
        close();

        assertThat(api.put(student, event(id) + "/attendance?scope=THIS", "{\"status\":\"GOING\"}")).hasStatusOk();
        assertThat(api.delete(student, event(id) + "/attendance?scope=THIS")).hasStatus(204);
    }

    @Test
    void aCourseWithoutPeriodIsUntouched() {
        String id = TenantApi.json(api.post(teacher, events(), EVENT), "$.id");
        assertThat(api.patch(teacher, event(id), "{\"title\":\"Otro\"}")).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.get(teacher, event(id)), "$.canEdit")).isTrue();
        // un periodo ACTIVO tampoco cambia nada
        period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"En curso\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        status("ACTIVE");
        assertThat(api.patch(teacher, event(id), "{\"title\":\"Otro más\"}")).hasStatusOk();
        assertThat(api.delete(teacher, event(id))).hasStatus(204);
    }
}
