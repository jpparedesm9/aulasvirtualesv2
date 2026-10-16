package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.enrollment.Cohorts;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * La audiencia por cohorte (fase 3C) decide ver, listar, avisar y asistir. Vive en el paquete del calendario (no en {@code web}) para
 * disparar el recordatorio con {@link CalendarJobs#tick}, como {@code CalendarJobsTest}.
 */
class CohortAudienceFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired CalendarJobs jobs;
    @MockitoBean Notifications notifications;
    @MockitoBean CalendarClock clock;
    @MockitoSpyBean Cohorts cohorts;
    @MockitoSpyBean Enrollments enrollments;
    @MockitoSpyBean Materials materials;
    TestFixtures.ProvisionedTenant t; TenantApi api;
    String admin, teacher, student, student2, outsider, courseId, night;
    UUID teacherId, studentId, student2Id, outsiderId;

    static final String EVENT = """
            {"title":"Clase en vivo","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"%s}""";
    static final String WEEKLY = """
            {"title":"Clase semanal","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
             "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123",
             "recurrence":{"freq":"WEEKLY","interval":1,"weekdays":["TU"],"count":4}%s}""";
    static final String RANGE = "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z";
    static final String GOING = "{\"status\":\"GOING\"}";
    /** El recordatorio de un evento del 3 nov a las 15:00 UTC (dentro de las 24 h previas). */
    static final Instant REMIND_AT = Instant.parse("2026-11-02T20:00:00Z");

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z"));
        t = fixtures.provision("cau");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CA1\",\"fullName\":\"Audiencia 1\"}"), "$.id");
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        student2Id = UUID.fromString(api.createUser(admin, "alumno"));
        outsiderId = UUID.fromString(api.createUser(admin, "ajeno"));
        enrol(teacherId, "teacher");          // profesor matriculado, fuera de la cohorte
        enrol(studentId, "student");          // en la cohorte
        enrol(student2Id, "student");         // fuera de la cohorte
        night = cohort("Turno noche", studentId);
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        student2 = api.login("alumno", "ClaveUser123");
        outsider = api.login("ajeno", "ClaveUser123");
        clearInvocations(notifications);
    }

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

    private String cohort(String name, UUID member) {
        String id = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"%s\"}".formatted(name)), "$.id");
        addMember(id, member);
        return id;
    }

    private void addMember(String cohortId, UUID member) {
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohortId + "/members", "{\"userIds\":[\"%s\"]}".formatted(member))).hasStatusOk();
    }

    private static String audience(String cohortId) { return ",\"audience\":{\"cohortId\":\"%s\"}".formatted(cohortId); }
    private String createInCourse(String body) {
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/events", body);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }
    private static String event(String id) { return "/api/tenant/events/" + id; }
    private List<String> listed(String token) { return TenantApi.json(api.get(token, RANGE), "$.events[*].id"); }
    private List<String> upcoming(String token) {
        return TenantApi.json(api.get(token, "/api/tenant/courses/" + courseId + "/calendar/upcoming?limit=10"), "$.events[*].id");
    }

    /** Destinatarios de cada aviso publicado de ese tipo, en orden. */
    private List<List<UUID>> recipients(String type) {
        var captor = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notifications, atLeast(0)).publish(captor.capture());
        return captor.getAllValues().stream().filter(r -> type.equals(r.type())).map(r -> (List<UUID>) List.copyOf(r.recipients())).toList();
    }

    private void remind() { TenantContext.runAs(t.tenantId(), () -> jobs.tick(REMIND_AT)); }

    @Test
    void onlyCohortMembersSeeACourseEvent() {
        String id = createInCourse(EVENT.formatted(audience(night)));
        String first = createInCourse(WEEKLY.formatted(audience(night)));

        assertThat(listed(student)).contains(id, first);
        assertThat(upcoming(student)).contains(id, first);
        assertThat(api.get(student, event(id))).hasStatusOk();
        assertThat(api.get(student, event(id) + ".ics")).hasStatusOk();
        assertThat(api.get(student, event(first) + ".ics?scope=ALL")).hasStatusOk();

        assertThat(listed(student2)).doesNotContain(id, first).isEmpty();
        assertThat(upcoming(student2)).isEmpty();
        assertThat(api.get(student2, event(id))).hasStatus(404);
        assertThat(api.get(student2, event(id) + ".ics")).hasStatus(404);
        assertThat(api.get(student2, event(first) + ".ics?scope=ALL")).hasStatus(404);
        assertThat(api.put(student2, event(id) + "/attendance?scope=THIS", GOING)).hasStatus(404);

        // R4: quien edita lo ve aunque no sea de la cohorte
        assertThat(listed(teacher)).contains(id, first);
        assertThat(upcoming(teacher)).contains(id, first);
        assertThat(api.get(teacher, event(id))).hasStatusOk();
    }

    /** R4, Review Focus 3: los avisos van solo a la cohorte; el profesor fuera de ella no es audiencia. */
    @Test
    void noticesGoOnlyToTheCohort() {
        String id = createInCourse(EVENT.formatted(audience(night)));
        assertThat(recipients(CalendarNotificationTypes.CREATED)).containsExactly(List.of(studentId));

        remind();
        assertThat(recipients(CalendarNotificationTypes.REMINDER)).containsExactly(List.of(studentId));

        var attendees = api.get(teacher, event(id) + "/attendees");
        assertThat(attendees).hasStatusOk();
        assertThat(TenantApi.<Integer>json(attendees, "$.noResponse")).isEqualTo(1);
        assertThat(TenantApi.<Boolean>json(api.get(teacher, event(id)), "$.attendance.canRespond")).isFalse();
        assertThat(TenantApi.<Boolean>json(api.get(student, event(id)), "$.attendance.canRespond")).isTrue();
        assertThat(api.put(teacher, event(id) + "/attendance?scope=THIS", GOING)).hasStatus(403);
        assertThat(api.put(student, event(id) + "/attendance?scope=THIS", GOING)).hasStatusOk();

        assertThat(api.delete(teacher, event(id))).hasStatus(204);
        assertThat(recipients(CalendarNotificationTypes.CANCELLED)).containsExactly(List.of(studentId));
    }

    @Test
    void institutionEventWithCohort() {
        String staff = cohort("Personal", outsiderId);
        var r = api.post(admin, "/api/tenant/events", EVENT.formatted(audience(staff)));
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.id");

        assertThat(api.get(outsider, event(id))).hasStatusOk();              // miembro sin matrícula en ningún curso
        assertThat(listed(outsider)).containsExactly(id);
        for (String who : List.of(student, student2, teacher)) {
            assertThat(api.get(who, event(id))).hasStatus(404);
            assertThat(listed(who)).doesNotContain(id);
        }
        assertThat(api.get(admin, event(id))).hasStatusOk();                 // event:manage
        assertThat(listed(admin)).contains(id);
    }

    /** Review Focus 1: la audiencia se calcula al consultar. */
    @Test
    void membershipChangesApplyAtOnce() {
        String id = createInCourse(EVENT.formatted(audience(night)));
        assertThat(api.get(student2, event(id))).hasStatus(404);

        addMember(night, student2Id);
        assertThat(api.get(student2, event(id))).hasStatusOk();
        assertThat(listed(student2)).containsExactly(id);

        assertThat(api.delete(admin, "/api/tenant/cohorts/" + night + "/members/" + student2Id)).hasStatus2xxSuccessful();
        assertThat(api.get(student2, event(id))).hasStatus(404);
        assertThat(listed(student2)).isEmpty();

        remind();
        assertThat(recipients(CalendarNotificationTypes.REMINDER)).containsExactly(List.of(studentId));
    }

    /** Review Focus 2: borrar la cohorte abre el evento y la serie a todo el curso; lo regenerado después nace sin cohorte. */
    @Test
    void deletingTheCohortOpensTheEvent() {
        String id = createInCourse(EVENT.formatted(audience(night)));
        String first = createInCourse(WEEKLY.formatted(audience(night)));
        assertThat(listed(student2)).isEmpty();

        assertThat(api.delete(admin, "/api/tenant/cohorts/" + night)).hasStatus2xxSuccessful();

        assertThat(TenantApi.<Object>json(api.get(teacher, event(id)), "$.cohort")).isNull();
        assertThat(TenantApi.<Object>json(api.get(teacher, event(first)), "$.cohort")).isNull();
        superuser(j -> assertThat(j.queryForObject("SELECT count(*) FROM event_series WHERE tenant_id = ? AND cohort_id IS NULL",
                Integer.class, t.tenantId())).isEqualTo(1));
        List<String> seen = listed(student2);
        assertThat(seen).hasSize(5).contains(id, first);
        assertThat(api.get(student2, event(id))).hasStatusOk();

        List<String> series = TenantApi.json(api.get(teacher, RANGE), "$.events[?(@.title == 'Clase semanal')].id");
        assertThat(api.patch(teacher, event(series.get(1)) + "?scope=ALL", "{\"startsAt\":\"2026-11-11T15:00:00Z\"}")).hasStatusOk();
        superuser(j -> {
            assertThat(j.queryForObject("SELECT count(*) FROM event WHERE tenant_id = ? AND series_id IS NOT NULL", Integer.class, t.tenantId()))
                    .isGreaterThan(1);
            assertThat(j.queryForObject("SELECT count(*) FROM event WHERE tenant_id = ? AND cohort_id IS NOT NULL", Integer.class, t.tenantId()))
                    .isZero();
        });
        assertThat(listed(student2)).hasSameSizeAs(listed(teacher));
    }

    /** R7: las cohortes del usuario se leen una vez por petición y los nombres en una consulta por lista. */
    @Test
    void listsDoNotQueryCohortsPerEvent() {
        for (String day : List.of("2026-11-03", "2026-11-04", "2026-11-05")) createInCourse(EVENT.replace("2026-11-03", day).formatted(audience(night)));
        clearInvocations(cohorts);
        assertThat(listed(student)).hasSize(3);
        verify(cohorts, times(1)).cohortIdsOf(any());
        verify(cohorts, times(1)).names(any());
        clearInvocations(cohorts);
        assertThat(listed(teacher)).hasSize(3);
        verify(cohorts, times(1)).cohortIdsOf(any());
        verify(cohorts, times(1)).names(any());
    }

    /** El filtro de visibilidad se decide una vez por (curso, cohorte): más eventos del mismo curso y cohorte no cuestan más consultas. */
    @Test
    void visibilityFilterCostDoesNotGrowWithEvents() {
        for (String day : List.of("2026-11-03", "2026-11-04", "2026-11-05")) createInCourse(EVENT.replace("2026-11-03", day).formatted(audience(night)));
        clearInvocations(enrollments, materials);
        assertThat(listed(student)).hasSize(3);
        int enrolledChecks = Mockito.mockingDetails(enrollments).getInvocations().stream().filter(i -> i.getMethod().getName().equals("isEnrolled")).toList().size();
        clearInvocations(enrollments, materials);
        assertThat(listed(teacher)).hasSize(3);
        int editChecks = Mockito.mockingDetails(materials).getInvocations().stream().filter(i -> i.getMethod().getName().equals("canEdit")).toList().size();

        for (String day : List.of("2026-11-06", "2026-11-07", "2026-11-09")) createInCourse(EVENT.replace("2026-11-03", day).formatted(audience(night)));
        clearInvocations(enrollments, materials);
        assertThat(listed(student)).hasSize(6);
        assertThat(Mockito.mockingDetails(enrollments).getInvocations().stream().filter(i -> i.getMethod().getName().equals("isEnrolled")).toList())
                .hasSize(enrolledChecks);
        clearInvocations(enrollments, materials);
        assertThat(listed(teacher)).hasSize(6);
        // Un editor que no es de la cohorte: el filtro cuesta un canEdit por (curso, cohorte); lo único que crece es el canEdit de la vista (uno por evento).
        assertThat(Mockito.mockingDetails(materials).getInvocations().stream().filter(i -> i.getMethod().getName().equals("canEdit")).toList())
                .hasSize(editChecks + 3);
    }

    /** Lo mismo para el {@code .ics} de «toda la serie»: una consulta de audiencia por (curso, cohorte), no por ocurrencia. */
    @Test
    void seriesIcsCostDoesNotGrowWithOccurrences() {
        String four = createInCourse(WEEKLY.formatted(audience(night)));
        clearInvocations(enrollments);
        assertThat(api.get(student, event(four) + ".ics?scope=ALL")).hasStatusOk();
        int withFour = Mockito.mockingDetails(enrollments).getInvocations().stream().filter(i -> i.getMethod().getName().equals("isEnrolled")).toList().size();

        String eight = createInCourse(WEEKLY.replace("\"count\":4", "\"count\":8").formatted(audience(night)));
        clearInvocations(enrollments);
        assertThat(api.get(student, event(eight) + ".ics?scope=ALL")).hasStatusOk();
        assertThat(Mockito.mockingDetails(enrollments).getInvocations().stream().filter(i -> i.getMethod().getName().equals("isEnrolled")).toList())
                .hasSize(withFour);
    }

    /** Asistencia {@code ALL}: solo las ocurrencias destino que el alumno ve; las que pasaron a otra cohorte no reciben su respuesta. */
    @Test
    void attendanceAllSkipsOccurrencesOfAnotherCohort() {
        String day = cohort("Turno día", student2Id);
        createInCourse(WEEKLY.formatted(audience(night)));
        List<String> ids = TenantApi.json(api.get(teacher, RANGE), "$.events[?(@.title == 'Clase semanal')].id");
        assertThat(ids).hasSize(4);
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T15:30:00Z"));   // la primera está en curso: conserva su cohorte
        assertThat(api.patch(teacher, event(ids.get(1)) + "?scope=ALL", "{" + audience(day).substring(1) + "}")).hasStatusOk();

        assertThat(api.put(student, event(ids.get(0)) + "/attendance?scope=ALL", GOING)).hasStatusOk();
        superuser(j -> {
            assertThat(j.queryForObject("SELECT count(*) FROM event_attendance WHERE event_id = ?", Integer.class, UUID.fromString(ids.get(0)))).isEqualTo(1);
            assertThat(j.queryForObject("SELECT count(*) FROM event_attendance WHERE tenant_id = ?", Integer.class, t.tenantId())).isEqualTo(1);
        });
    }
}
