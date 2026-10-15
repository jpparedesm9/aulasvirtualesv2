package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class CalendarQueryFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    // Reloj fijo (como EventFlowTest): «próximos» parte del 15 de octubre y las fechas de noviembre no caducan.
    @MockitoBean CalendarClock clock;
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, outsider, courseId;

    static final String EVENT = """
            {"title":"Clase en vivo","description":"Traer **dudas**","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"}""";
    static final String NOVEMBER = "from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z";

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z"));
        t = fixtures.provision("cal");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CAL1\",\"fullName\":\"Calendario 1\"}"), "$.id");
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        UUID studentId = UUID.fromString(api.createUser(admin, "alumna"));
        api.createUser(admin, "ajeno");
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        outsider = api.login("ajeno", "ClaveUser123");
    }

    /**
     * Borra la institución (en cascada) con el superusuario, como SemanticIndexJobsTest: este paquete corre antes que las pruebas de
     * migración de tareas y foro, que cuentan filas de assignment_activity / forum_activity sin filtrar por institución.
     */
    @AfterEach
    void cleanUp() {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try {
            new JdbcTemplate(ds).update("DELETE FROM tenant WHERE id = ?", t.tenantId());
        } finally {
            ds.destroy();
        }
    }

    @Test
    void rangeListsCourseAndInstitutionEventsPlusDeadlines() {
        api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT);
        // Más tarde el mismo día: con la misma hora el desempate es por id (aleatorio) y el orden no sería fijo.
        api.post(admin, "/api/tenant/events", EVENT.replace("Clase en vivo", "Acto general").replace("T15:00", "T17:00"));
        publishedAssignment("2026-11-06T04:59:00Z");
        var r = api.get(student, "/api/tenant/calendar?" + NOVEMBER);
        assertThat(r).hasStatusOk();
        assertThat(r).headers().hasValue("Cache-Control", "no-store");
        assertThat(TenantApi.<List<String>>json(r, "$.events[*].title")).containsExactly("Clase en vivo", "Acto general");
        assertThat(TenantApi.<List<String>>json(r, "$.deadlines[*].kind")).containsExactly("ASSIGNMENT");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].href")).startsWith("/courses/" + courseId + "/learn?item=");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].title")).isEqualTo("Ensayo");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].at")).isEqualTo("2026-11-06T04:59:00Z");
        var outsiderSees = api.get(outsider, "/api/tenant/calendar?" + NOVEMBER);
        assertThat(TenantApi.<List<String>>json(outsiderSees, "$.events[*].title")).containsExactly("Acto general");
        assertThat(TenantApi.<List<Object>>json(outsiderSees, "$.deadlines")).isEmpty();
        // Un curso que no ve: listas vacías, no 404.
        var foreign = api.get(outsider, "/api/tenant/calendar?" + NOVEMBER + "&courseId=" + courseId);
        assertThat(foreign).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(foreign, "$.events")).isEmpty();
        assertThat(TenantApi.<List<Object>>json(foreign, "$.deadlines")).isEmpty();
    }

    @Test
    void hiddenCourseEventsAreOnlyForEditors() {
        api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT);
        api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}");
        assertThat(TenantApi.<List<Object>>json(api.get(student, "/api/tenant/calendar?" + NOVEMBER), "$.events")).isEmpty();
        assertThat(TenantApi.<List<Object>>json(api.get(teacher, "/api/tenant/calendar?" + NOVEMBER), "$.events")).hasSize(1);
    }

    @Test
    void invalidRangesAre400() {
        assertThat(api.get(student, "/api/tenant/calendar?from=2026-11-30T00:00:00Z&to=2026-11-01T00:00:00Z")).hasStatus(400);
        assertThat(api.get(student, "/api/tenant/calendar?from=2026-01-01T00:00:00Z&to=2027-06-01T00:00:00Z")).hasStatus(400);
        assertThat(api.get(student, "/api/tenant/calendar?from=ayer&to=2026-11-01T00:00:00Z")).hasStatus(400);
        assertThat(api.get(student, "/api/tenant/calendar?to=2026-11-01T00:00:00Z")).hasStatus(400);
    }

    @Test
    void upcomingForCourseIsCappedAndOrdered() {
        for (int d = 3; d <= 6; d++) api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT.replace("2026-11-03", "2026-11-0" + d));
        var r = api.get(student, "/api/tenant/courses/" + courseId + "/calendar/upcoming?limit=3");
        assertThat(r).hasStatusOk();
        assertThat(r).headers().hasValue("Cache-Control", "no-store");
        assertThat(TenantApi.<List<String>>json(r, "$.events[*].startsAt")).containsExactly("2026-11-03T15:00:00Z", "2026-11-04T15:00:00Z", "2026-11-05T15:00:00Z");
        assertThat(api.get(student, "/api/tenant/courses/" + courseId + "/calendar/upcoming?limit=50")).hasStatus(400);
        assertThat(api.get(student, "/api/tenant/courses/" + courseId + "/calendar/upcoming?limit=0")).hasStatus(400);
    }

    @Test
    void forumActivityUsesCloseAtWhenNoDueAtAndDraftsStayWithEditors() {
        String sectionId = publishedSection();
        var act = api.post(teacher, "/api/tenant/courses/" + courseId + "/forum/activities",
                "{\"sectionId\":\"%s\",\"title\":\"Debate\",\"prompt\":\"Opina\",\"policy\":\"OPEN\",\"closeAt\":\"2026-11-02T05:00:00Z\"}".formatted(sectionId));
        assertThat(act).hasStatus(201);
        String activityItem = TenantApi.json(act, "$.itemId");
        publishItem(activityItem);
        publishedAssignment("2026-11-06T04:59:00Z");
        assignment(sectionId, "2026-11-08T04:59:00Z"); // en borrador: solo la ve quien edita
        var r = api.get(student, "/api/tenant/calendar?" + NOVEMBER);
        assertThat(TenantApi.<List<String>>json(r, "$.deadlines[*].kind")).containsExactly("ACTIVITY", "ASSIGNMENT");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].at")).isEqualTo("2026-11-02T05:00:00Z");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].title")).isEqualTo("Debate");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].href")).isEqualTo("/courses/" + courseId + "/community/activities/" + activityItem);
        assertThat(TenantApi.<List<String>>json(api.get(teacher, "/api/tenant/calendar?" + NOVEMBER), "$.deadlines[*].kind"))
                .containsExactly("ACTIVITY", "ASSIGNMENT", "ASSIGNMENT");
    }

    /** Sección y tarea publicadas con la fecha de entrega dada (rutas de AssignmentFlowSupport). */
    private void publishedAssignment(String dueAt) {
        publishItem(assignment(publishedSection(), dueAt));
    }

    private String publishedSection() {
        var s = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Unidad\"}");
        assertThat(s).hasStatus(201);
        String sectionId = TenantApi.json(s, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return sectionId;
    }

    /** Tarea «Ensayo» en borrador; devuelve su ítem. */
    private String assignment(String sectionId, String dueAt) {
        var a = api.post(teacher, "/api/tenant/courses/" + courseId + "/assignments/sections/" + sectionId, """
                {"title":"Ensayo","instructions":"Escribe un ensayo.","acceptFiles":true,"acceptText":true,"acceptLink":true,
                 "maxPoints":10,"dueAt":"%s"}""".formatted(dueAt));
        assertThat(a).hasStatus(201);
        return TenantApi.json(a, "$.itemId");
    }

    private void publishItem(String itemId) {
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    /** Matrícula manual, literal de ForumFlowSupport.enrol (ruta y JSON). */
    private void enrol(UUID userId, String roleCode) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, roleCode))).hasStatus(201);
    }
}
