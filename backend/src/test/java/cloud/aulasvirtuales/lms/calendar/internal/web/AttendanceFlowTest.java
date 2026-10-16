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
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Asistencia: responder, cambiar, retirar, quién puede, cuándo se cierra, «también las siguientes» y la lista para editores. */
class AttendanceFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @MockitoBean CalendarClock clock;
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, student2, outsider, courseId; UUID studentId, student2Id;

    static final String EVENT = """
            {"title":"Clase en vivo","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"}""";
    static final String WEEKLY = """
            {"title":"Clase semanal","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
             "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123",
             "recurrence":{"freq":"WEEKLY","interval":1,"weekdays":["TU"],"count":4}}""";
    static final String GOING = "{\"status\":\"GOING\"}", NOT_GOING = "{\"status\":\"NOT_GOING\"}";

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z"));
        t = fixtures.provision("att");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"AT1\",\"fullName\":\"Asistencia 1\"}"), "$.id");
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        student2Id = UUID.fromString(api.createUser(admin, "alumno"));
        api.createUser(admin, "ajeno");
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        enrol(student2Id, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        student2 = api.login("alumno", "ClaveUser123");
        outsider = api.login("ajeno", "ClaveUser123");
    }

    /** Como CalendarQueryFlowTest: no dejar instituciones sueltas para las pruebas de migración que cuentan filas. */
    @AfterEach
    void cleanUp() {
        if (t != null) superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
    }

    private void superuser(Consumer<JdbcTemplate> work) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try { work.accept(new JdbcTemplate(ds)); } finally { ds.destroy(); }
    }

    private void enrol(UUID userId, String roleCode) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, roleCode))).hasStatus(201);
    }

    private String create(String body) { return TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", body), "$.id"); }
    private String attendance(String id, String scope) { return "/api/tenant/events/" + id + "/attendance?scope=" + scope; }

    @Test
    void respondChangeAndWithdraw() {
        String id = create(EVENT);
        var r = api.put(student, attendance(id, "THIS"), GOING);
        assertThat(r).hasStatusOk();
        assertThat(r).headers().hasValue("Cache-Control", "no-store");
        assertThat(TenantApi.<Integer>json(r, "$.attendance.going")).isEqualTo(1);
        assertThat(TenantApi.<String>json(r, "$.attendance.mine")).isEqualTo("GOING");
        assertThat(TenantApi.<String>json(api.put(student, attendance(id, "THIS"), NOT_GOING), "$.attendance.mine")).isEqualTo("NOT_GOING");
        api.put(student2, attendance(id, "THIS"), GOING);
        var seen = api.get(student2, "/api/tenant/events/" + id);
        assertThat(TenantApi.<Integer>json(seen, "$.attendance.going")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(seen, "$.attendance.notGoing")).isEqualTo(1);
        assertThat(api.delete(student, attendance(id, "THIS"))).hasStatus(204);
        assertThat(TenantApi.<Object>json(api.get(student, "/api/tenant/events/" + id), "$.attendance.mine")).isNull();
        assertThat(api.put(student, attendance(id, "THIS"), "{\"status\":\"MAYBE\"}")).hasStatus(422);
        assertThat(api.put(student, attendance(id, "SOME"), GOING)).hasStatus(422);
    }

    @Test
    void whoCanAnswer() {
        String id = create(EVENT);
        assertThat(api.put(outsider, attendance(id, "THIS"), GOING)).hasStatus(404);       // no lo ve (R1)
        assertThat(api.put(admin, attendance(id, "THIS"), GOING)).hasStatus(403);          // lo ve sin matrícula (R1, Review Focus 1)
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/events/" + id), "$.attendance.canRespond")).isFalse();
        assertThat(api.put(teacher, attendance(id, "THIS"), GOING)).hasStatusOk();          // el profesor matriculado es de la audiencia
        String inst = TenantApi.json(api.post(admin, "/api/tenant/events", EVENT), "$.id");
        assertThat(api.put(outsider, attendance(inst, "THIS"), GOING)).hasStatusOk();       // de institución: cualquiera
    }

    @Test
    void canRespondIsTrueForAnyoneOnAnInstitutionEvent() {
        String inst = TenantApi.json(api.post(admin, "/api/tenant/events", EVENT), "$.id");
        for (String who : List.of(student, outsider, admin))
            assertThat(TenantApi.<Boolean>json(api.get(who, "/api/tenant/events/" + inst), "$.attendance.canRespond")).isTrue();
    }

    /** Un curso oculto para el alumno matriculado: el evento deja de existir para él (404, ni lista ni respuesta); el profesor sigue pudiendo responder. */
    @Test
    void anEnrolledStudentOfAHiddenCourseCannotSeeNorAnswerItsEvents() {
        String id = create(EVENT);
        assertThat(TenantApi.<Boolean>json(api.get(student, "/api/tenant/events/" + id), "$.attendance.canRespond")).isTrue();
        api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}");
        assertThat(api.get(student, "/api/tenant/events/" + id)).hasStatus(404);
        assertThat(api.put(student, attendance(id, "THIS"), GOING)).hasStatus(404);
        assertThat(TenantApi.<List<Object>>json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z"), "$.events")).isEmpty();
        assertThat(TenantApi.<Boolean>json(api.get(teacher, "/api/tenant/events/" + id), "$.attendance.canRespond")).isTrue();
    }

    @Test
    void answersCloseWhenTheEventEnds() {
        String id = create(EVENT);
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T15:30:00Z"));               // en curso: aún se responde
        assertThat(api.put(student, attendance(id, "THIS"), GOING)).hasStatusOk();
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T16:00:00Z"));               // fin exacto: cerrado (Review Focus 2)
        assertThat(api.put(student, attendance(id, "THIS"), NOT_GOING)).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_ATTENDANCE_CLOSED");
        assertThat(api.delete(student, attendance(id, "THIS"))).hasStatus(422);
        var seen = api.get(student, "/api/tenant/events/" + id);
        assertThat(TenantApi.<String>json(seen, "$.attendance.mine")).isEqualTo("GOING");   // congelada
        assertThat(TenantApi.<Boolean>json(seen, "$.attendance.canRespond")).isFalse();
    }

    @Test
    void allAnswersThisAndTheNextOccurrencesThatHaveNotEnded() {
        create(WEEKLY);
        List<String> ids = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z"), "$.events[*].id");
        assertThat(ids).hasSize(4);
        // la tercera se edita aparte (desprendida): «también las siguientes» la incluye igual
        assertThat(api.patch(teacher, "/api/tenant/events/" + ids.get(2) + "?scope=THIS", "{\"title\":\"Repaso\"}")).hasStatusOk();
        when(clock.now()).thenReturn(Instant.parse("2026-11-09T12:00:00Z"));                // la primera ya terminó
        assertThat(api.put(student, attendance(ids.get(1), "ALL"), GOING)).hasStatusOk();
        List<Object> mine = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z"), "$.events[*].attendance.mine");
        assertThat(mine).containsExactly(null, "GOING", "GOING", "GOING");                  // la anterior no cambia (Review Focus 3)
        assertThat(api.delete(student, attendance(ids.get(2), "ALL"))).hasStatus(204);     // R3: retirar también admite ALL
        mine = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z"), "$.events[*].attendance.mine");
        assertThat(mine).containsExactly(null, "GOING", null, null);
    }

    @Test
    void attendeesListIsForEditorsOnlyAndCountsTheCurrentAudience() {
        String id = create(EVENT);
        api.put(student, attendance(id, "THIS"), GOING);
        api.put(teacher, attendance(id, "THIS"), NOT_GOING);
        assertThat(api.get(student, "/api/tenant/events/" + id + "/attendees")).hasStatus(403);
        assertThat(api.get(outsider, "/api/tenant/events/" + id + "/attendees")).hasStatus(404);
        var r = api.get(teacher, "/api/tenant/events/" + id + "/attendees");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.going[*].name")).hasSize(1);
        assertThat(TenantApi.<List<String>>json(r, "$.going[*].id")).containsExactly(studentId.toString());
        assertThat(TenantApi.<List<String>>json(r, "$.notGoing[*].id")).hasSize(1);
        assertThat(TenantApi.<Integer>json(r, "$.noResponse")).isEqualTo(1);               // alumno2
        // quien respondió y deja el curso sigue en los totales; noResponse solo cuenta a la audiencia actual (R5, Review Focus 4)
        superuser(j -> j.update("DELETE FROM enrollment WHERE user_id = ?", studentId));
        r = api.get(teacher, "/api/tenant/events/" + id + "/attendees");
        assertThat(TenantApi.<List<String>>json(r, "$.going[*].id")).containsExactly(studentId.toString());
        assertThat(TenantApi.<Integer>json(r, "$.noResponse")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(api.get(teacher, "/api/tenant/events/" + id), "$.attendance.going")).isEqualTo(1);
    }

    @Test
    void deletingAnOccurrenceDeletesItsAnswersAndSeriesEditsFollowR4() {
        create(WEEKLY);
        List<String> ids = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z"), "$.events[*].id");
        assertThat(api.put(student, attendance(ids.get(0), "ALL"), GOING)).hasStatusOk();
        assertThat(api.delete(teacher, "/api/tenant/events/" + ids.get(3) + "?scope=THIS")).hasStatus(204);
        superuser(j -> assertThat(j.queryForObject("SELECT count(*) FROM event_attendance WHERE event_id = ?", Integer.class, UUID.fromString(ids.get(3)))).isZero());
        // desplazar la hora de toda la serie conserva ids y respuestas
        assertThat(api.patch(teacher, "/api/tenant/events/" + ids.get(0) + "?scope=ALL", "{\"startsAt\":\"2026-11-03T16:00:00Z\"}")).hasStatusOk();
        List<Object> mine = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z"), "$.events[*].attendance.mine");
        assertThat(mine).containsExactly("GOING", "GOING", "GOING");
        // cambiar el día regenera: solo la editada conserva su respuesta (R4, Review Focus 5)
        assertThat(api.patch(teacher, "/api/tenant/events/" + ids.get(0) + "?scope=ALL", "{\"startsAt\":\"2026-11-04T16:00:00Z\"}")).hasStatusOk();
        var after = api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z");
        List<String> afterIds = TenantApi.json(after, "$.events[*].id");
        List<Object> afterMine = TenantApi.json(after, "$.events[*].attendance.mine");
        assertThat(afterMine.get(afterIds.indexOf(ids.get(0)))).isEqualTo("GOING");
        assertThat(afterMine.stream().filter("GOING"::equals).count()).isEqualTo(1);
    }
}
