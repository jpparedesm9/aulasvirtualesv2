package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class EventFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired RecordingEmailSender mail;
    // Reloj fijo: las fechas de las pruebas (2026-11-03, 2031-11-03…) no caducan con el paso del tiempo real.
    @MockitoBean CalendarClock clock;
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, outsider, courseId;

    static final String EVENT = """
            {"title":"Clase en vivo","description":"Traer **dudas**","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"}""";

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z"));
        t = fixtures.provision("ev");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"EV1\",\"fullName\":\"Eventos 1\"}"), "$.id");
        // Como ForumFlowSupport.seedCourse: alta, matrícula manual (teacher / student) y login; el outsider no se matricula.
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        UUID studentId = UUID.fromString(api.createUser(admin, "alumna"));
        api.createUser(admin, "ajeno");
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        outsider = api.login("ajeno", "ClaveUser123");
    }

    @Test
    void teacherCreatesCourseEventAndStudentSeesItWithJoinLink() {
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT);
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.id");
        assertThat(TenantApi.<String>json(r, "$.endsAt")).isEqualTo("2026-11-03T16:00:00Z");
        assertThat(TenantApi.<String>json(r, "$.startsAt")).isEqualTo("2026-11-03T15:00:00Z"); // el servidor no convierte
        assertThat(TenantApi.<Boolean>json(r, "$.canEdit")).isTrue();
        var seen = api.get(student, "/api/tenant/events/" + id);
        assertThat(seen).hasStatusOk();
        assertThat(TenantApi.<String>json(seen, "$.locationUrl")).isEqualTo("https://zoom.us/j/123");
        assertThat(TenantApi.<String>json(seen, "$.courseName")).isEqualTo("Eventos 1");
        assertThat(TenantApi.<Boolean>json(seen, "$.canEdit")).isFalse();
        assertThat(api.get(outsider, "/api/tenant/events/" + id)).hasStatus(404);
    }

    @Test
    void studentDownloadsIcsAndOutsiderGets404() {
        String id = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT), "$.id");
        var ics = api.get(student, "/api/tenant/events/" + id + ".ics");
        assertThat(ics).hasStatusOk();
        assertThat(ics.getResponse().getContentType()).startsWith("text/calendar");
        assertThat(ics.getResponse().getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"evento-" + id + ".ics\"");
        assertThat(ics.getResponse().getHeader("Cache-Control")).contains("no-store");
        String unfolded = TenantApi.body(ics).replace("\r\n ", ""); // las líneas largas van plegadas a 75 octetos
        assertThat(unfolded).contains("DTSTART:20261103T150000Z").contains("UID:" + id + "@").contains("SEQUENCE:0")
                .contains("/courses/" + courseId + "?tab=calendar&evento=" + id);
        assertThat(api.get(outsider, "/api/tenant/events/" + id + ".ics")).hasStatus(404);
    }

    @Test
    void studentCannotCreateAndOutsiderCannotEdit() {
        assertThat(api.post(student, "/api/tenant/courses/" + courseId + "/events", EVENT)).hasStatus(403);
        String id = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT), "$.id");
        assertThat(api.patch(student, "/api/tenant/events/" + id, "{\"title\":\"x\"}")).hasStatus(403);
        assertThat(api.delete(outsider, "/api/tenant/events/" + id)).hasStatus(404);
        assertThat(api.delete(teacher, "/api/tenant/events/" + id)).hasStatus(204);
        assertThat(api.get(teacher, "/api/tenant/events/" + id)).hasStatus(404);
    }

    @Test
    void institutionEventNeedsEventManage() {
        assertThat(api.post(teacher, "/api/tenant/events", EVENT)).hasStatus(403);
        var r = api.post(admin, "/api/tenant/events", EVENT);
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<Object>json(r, "$.courseId")).isNull();
        assertThat(api.get(outsider, "/api/tenant/events/" + TenantApi.json(r, "$.id"))).hasStatusOk();
    }

    @Test
    void validation() {
        String base = "/api/tenant/courses/" + courseId + "/events";
        assertThat(api.post(teacher, base, EVENT.replace("\"durationMinutes\":60", "\"durationMinutes\":15"))).hasStatus(422);
        assertThat(api.post(teacher, base, EVENT.replace("https://zoom.us/j/123", "javascript:alert(1)"))).hasStatus(422);
        assertThat(api.post(teacher, base, EVENT.replace("https://zoom.us/j/123", "http://zoom.us/j/1"))).hasStatus(422);
        assertThat(api.post(teacher, base, EVENT.replace("https://zoom.us/j/123", "HTTPS://zoom.us/j/1"))).hasStatus(422);
        assertThat(api.post(teacher, base, EVENT.replace("America/Guayaquil", "Marte/Olympus"))).hasStatus(422);
        assertThat(api.post(teacher, base, EVENT.replace("2026-11-03", "2031-11-03"))).hasStatus(422);
        String presencial = EVENT.replace("\"locationKind\":\"ONLINE\",\"locationUrl\":\"https://zoom.us/j/123\"", "\"locationKind\":\"IN_PERSON\"");
        assertThat(api.post(teacher, base, presencial)).hasStatus(422); // falta la dirección
        assertThat(api.post(teacher, base, presencial.replace("\"locationKind\":\"IN_PERSON\"", "\"locationKind\":\"IN_PERSON\",\"locationAddress\":\"Aula 204\""))).hasStatus(201);
    }

    @Test
    void movingAnEventBumpsSequenceButRenamingDoesNot() {
        String id = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT), "$.id");
        var moved = api.patch(teacher, "/api/tenant/events/" + id, "{\"startsAt\":\"2026-11-10T15:00:00Z\"}");
        assertThat(moved).hasStatusOk();
        assertThat(TenantApi.<Integer>json(moved, "$.sequence")).isEqualTo(1);
        var renamed = api.patch(teacher, "/api/tenant/events/" + id, "{\"title\":\"Otro título\"}");
        assertThat(TenantApi.<Integer>json(renamed, "$.sequence")).isEqualTo(1);
        assertThat(TenantApi.<String>json(renamed, "$.title")).isEqualTo("Otro título");
    }

    @Test
    void creatingAndCancellingNotifyTheCourseAfterCommit() {
        String id = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT), "$.id");
        String link = "/courses/" + courseId + "?tab=calendar&evento=" + id;
        var inbox = api.get(student, "/api/tenant/notifications");
        assertThat(TenantApi.<List<String>>json(inbox, "$.items[*].type")).containsExactly("event.created");
        assertThat(TenantApi.<List<String>>json(inbox, "$.items[*].link")).containsExactly(link);
        assertThat(TenantApi.<List<String>>json(inbox, "$.items[*].body")).singleElement().asString().contains("Clase en vivo");
        assertThat(TenantApi.<List<String>>json(api.get(teacher, "/api/tenant/notifications"), "$.items[*].type")).isEmpty(); // quien crea no se avisa
        assertThat(TenantApi.<List<String>>json(api.get(outsider, "/api/tenant/notifications"), "$.items[*].type")).isEmpty();

        mail.clear();
        assertThat(api.delete(teacher, "/api/tenant/events/" + id)).hasStatus(204);
        assertThat(TenantApi.<List<String>>json(api.get(student, "/api/tenant/notifications"), "$.items[*].type"))
                .containsExactlyInAnyOrder("event.cancelled", "event.created");
        assertThat(TenantApi.<List<String>>json(api.get(teacher, "/api/tenant/notifications"), "$.items[*].type")).containsExactly("event.cancelled");
        // event.cancelled va también por correo: el envío (otro afterCommit, el de la notificación) debe llegar a dispararse.
        assertThat(mail.sent()).filteredOn(m -> m.to().startsWith("alumna@")).singleElement()
                .satisfies(m -> assertThat(m.subject()).contains("Clase en vivo"));
    }

    /** Matrícula manual, literal de ForumFlowSupport.enrol (ruta y JSON). */
    private void enrol(UUID userId, String roleCode) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, roleCode))).hasStatus(201);
    }
}
