package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.AttendanceStore;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.calendar.internal.EventService;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class CalendarQueryFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    // Reloj fijo (como EventFlowTest): «próximos» parte del 15 de octubre y las fechas de noviembre no caducan.
    @MockitoBean CalendarClock clock;
    // Para contar cuántas vistas de evento (≈7 consultas cada una) se construyen.
    @MockitoSpyBean EventService events;
    // Para comprobar que la asistencia de una lista sale de UNA consulta agregada y nunca de la lista de respuestas.
    @MockitoSpyBean AttendanceStore attendance;
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, outsider, courseId; UUID teacherId, studentId;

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
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        api.createUser(admin, "ajeno");
        enrol(courseId, teacherId, "teacher");
        enrol(courseId, studentId, "student");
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
        if (t == null) return; // el seed falló antes de crear la institución
        superuser(jdbc -> jdbc.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
    }

    /** Conexión de Flyway (superusuario, sin RLS): para sembrar filas directamente y para el borrado de la institución. */
    private void superuser(Consumer<JdbcTemplate> work) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try {
            work.accept(new JdbcTemplate(ds));
        } finally {
            ds.destroy();
        }
    }

    @Test
    void rangeListsCourseAndInstitutionEventsPlusDeadlines() {
        api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT);
        // Más tarde el mismo día: con la misma hora el desempate es por id (aleatorio) y el orden no sería fijo.
        api.post(admin, "/api/tenant/events", EVENT.replace("Clase en vivo", "Acto general").replace("T15:00", "T17:00"));
        publishedAssignment(courseId, "2026-11-06T04:59:00Z");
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
    void rangeForOneVisibleCourseAddsInstitutionEventsAndOnlyItsDeadlines() {
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CAL2\",\"fullName\":\"Calendario 2\"}"), "$.id");
        enrol(otherCourse, teacherId, "teacher");
        enrol(otherCourse, studentId, "student");
        api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT);
        api.post(teacher, "/api/tenant/courses/" + otherCourse + "/events", EVENT.replace("Clase en vivo", "Otra clase").replace("2026-11-03", "2026-11-04"));
        api.post(admin, "/api/tenant/events", EVENT.replace("Clase en vivo", "Acto general").replace("T15:00", "T17:00"));
        publishedAssignment(courseId, "2026-11-06T04:59:00Z");
        publishedAssignment(otherCourse, "2026-11-07T04:59:00Z");
        var all = api.get(student, "/api/tenant/calendar?" + NOVEMBER);
        assertThat(TenantApi.<List<String>>json(all, "$.events[*].title")).containsExactly("Clase en vivo", "Acto general", "Otra clase");
        assertThat(TenantApi.<List<String>>json(all, "$.deadlines[*].courseId")).containsExactly(courseId, otherCourse);
        var one = api.get(student, "/api/tenant/calendar?" + NOVEMBER + "&courseId=" + courseId);
        assertThat(one).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(one, "$.events[*].title")).containsExactly("Clase en vivo", "Acto general");
        assertThat(TenantApi.<List<String>>json(one, "$.deadlines[*].courseId")).containsExactly(courseId);
    }

    @Test
    void theRangeCarriesAttendanceWithOneAggregateQuery() {
        for (int d = 3; d <= 5; d++) api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT.replace("2026-11-03", "2026-11-0" + d));
        String first = TenantApi.<List<String>>json(api.get(student, "/api/tenant/calendar?" + NOVEMBER), "$.events[*].id").get(0);
        superuser(jdbc -> jdbc.update("INSERT INTO event_attendance (tenant_id, event_id, user_id, status) VALUES (?, ?, ?, 'GOING')",
                t.tenantId(), UUID.fromString(first), studentId));
        clearInvocations(attendance);
        var r = api.get(student, "/api/tenant/calendar?" + NOVEMBER);
        assertThat(r).hasStatusOk();
        verify(attendance, times(1)).summaries(argThat(ids -> ids.size() == 3), eq(studentId));
        verify(attendance, never()).responses(any());
        assertThat(TenantApi.<Integer>json(r, "$.events[0].attendance.going")).isEqualTo(1);
        assertThat(TenantApi.<String>json(r, "$.events[0].attendance.mine")).isEqualTo("GOING");
        assertThat(TenantApi.<Boolean>json(r, "$.events[0].attendance.canRespond")).isTrue();
        assertThat(TenantApi.<Integer>json(r, "$.events[1].attendance.going")).isZero();
        assertThat(TenantApi.<Object>json(r, "$.events[1].attendance.mine")).isNull();
        // el profesor matriculado también es de la audiencia; un administrador que no es del curso lo ve pero no responde (R2)
        assertThat(TenantApi.<Boolean>json(api.get(teacher, "/api/tenant/calendar?" + NOVEMBER), "$.events[0].attendance.canRespond")).isTrue();
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/calendar?" + NOVEMBER + "&courseId=" + courseId), "$.events[0].attendance.canRespond")).isFalse();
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
        api.post(admin, "/api/tenant/events", EVENT.replace("Clase en vivo", "Acto general").replace("2026-11-03T15:00", "2026-11-04T17:00"));
        String sectionId = publishedSection(courseId);
        for (int d = 7; d <= 10; d++) publishItem(assignment(courseId, sectionId, "2026-11-%02dT04:59:00Z".formatted(d)));
        clearInvocations(events); // las altas también construyen vistas
        var r = api.get(student, "/api/tenant/courses/" + courseId + "/calendar/upcoming?limit=3");
        assertThat(r).hasStatusOk();
        // 5 eventos visibles, límite 3: se recorta antes de construir las vistas (en lote, con cada serie leída una vez)
        // views(rows, viewer) es del paquete del calendario (su Viewer no es público): se miran las invocaciones del espía
        assertThat(mockingDetails(events).getInvocations().stream().filter(i -> i.getMethod().getName().equals("views"))
                .map(i -> ((List<?>) i.getArgument(0)).size()).toList()).containsExactly(3);
        assertThat(r).headers().hasValue("Cache-Control", "no-store");
        assertThat(TenantApi.<List<String>>json(r, "$.events[*].startsAt")).containsExactly("2026-11-03T15:00:00Z", "2026-11-04T15:00:00Z", "2026-11-04T17:00:00Z");
        assertThat(TenantApi.<List<String>>json(r, "$.events[*].title")).containsExactly("Clase en vivo", "Clase en vivo", "Acto general");
        assertThat(TenantApi.<List<String>>json(r, "$.deadlines[*].at"))
                .containsExactly("2026-11-07T04:59:00Z", "2026-11-08T04:59:00Z", "2026-11-09T04:59:00Z");
        assertThat(api.get(student, "/api/tenant/courses/" + courseId + "/calendar/upcoming?limit=50")).hasStatus(400);
        assertThat(api.get(student, "/api/tenant/courses/" + courseId + "/calendar/upcoming?limit=0")).hasStatus(400);
    }

    @Test
    void forumActivityUsesCloseAtWhenNoDueAtAndDraftsStayWithEditors() {
        String sectionId = publishedSection(courseId);
        var act = api.post(teacher, "/api/tenant/courses/" + courseId + "/forum/activities",
                "{\"sectionId\":\"%s\",\"title\":\"Debate\",\"prompt\":\"Opina\",\"policy\":\"OPEN\",\"closeAt\":\"2026-11-02T05:00:00Z\"}".formatted(sectionId));
        assertThat(act).hasStatus(201);
        String activityItem = TenantApi.json(act, "$.itemId");
        publishItem(activityItem);
        publishedAssignment(courseId, "2026-11-06T04:59:00Z");
        assignment(courseId, sectionId, "2026-11-08T04:59:00Z"); // en borrador: solo la ve quien edita
        var r = api.get(student, "/api/tenant/calendar?" + NOVEMBER);
        assertThat(TenantApi.<List<String>>json(r, "$.deadlines[*].kind")).containsExactly("ACTIVITY", "ASSIGNMENT");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].at")).isEqualTo("2026-11-02T05:00:00Z");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].title")).isEqualTo("Debate");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].href")).isEqualTo("/courses/" + courseId + "/community/activities/" + activityItem);
        assertThat(TenantApi.<List<String>>json(api.get(teacher, "/api/tenant/calendar?" + NOVEMBER), "$.deadlines[*].kind"))
                .containsExactly("ACTIVITY", "ASSIGNMENT", "ASSIGNMENT");
    }

    /** Sección y tarea publicadas con la fecha de entrega dada (rutas de AssignmentFlowSupport). */
    private void publishedAssignment(String course, String dueAt) {
        publishItem(assignment(course, publishedSection(course), dueAt));
    }

    private String publishedSection(String course) {
        var s = api.post(teacher, "/api/tenant/courses/" + course + "/sections", "{\"title\":\"Unidad\"}");
        assertThat(s).hasStatus(201);
        String sectionId = TenantApi.json(s, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return sectionId;
    }

    /** Tarea «Ensayo» en borrador; devuelve su ítem. */
    private String assignment(String course, String sectionId, String dueAt) {
        var a = api.post(teacher, "/api/tenant/courses/" + course + "/assignments/sections/" + sectionId, """
                {"title":"Ensayo","instructions":"Escribe un ensayo.","acceptFiles":true,"acceptText":true,"acceptLink":true,
                 "maxPoints":10,"dueAt":"%s"}""".formatted(dueAt));
        assertThat(a).hasStatus(201);
        return TenantApi.json(a, "$.itemId");
    }

    private void publishItem(String itemId) {
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    /** Matrícula manual, literal de ForumFlowSupport.enrol (ruta y JSON). */
    private void enrol(String course, UUID userId, String roleCode) {
        assertThat(api.post(admin, "/api/tenant/courses/" + course + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, roleCode))).hasStatus(201);
    }
}
