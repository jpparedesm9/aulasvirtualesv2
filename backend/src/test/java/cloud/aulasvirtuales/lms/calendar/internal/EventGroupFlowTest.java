package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Eventos dirigidos a un paralelo: los ve quien ve el paralelo (miembros y docentes que lo ven) y solo a ellos se avisa y se recuerda.
 * Vive en el paquete del calendario para disparar el recordatorio con {@link CalendarJobs#tick}, como {@code CohortAudienceFlowTest}.
 */
class EventGroupFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired CalendarJobs jobs;
    @MockitoBean Notifications notifications;
    @MockitoBean CalendarClock clock;
    @MockitoSpyBean CourseGroups courseGroups;
    TestFixtures.ProvisionedTenant t; TenantApi api;
    String admin, a1, b1, s0, profeA, profeB, profeLibre, courseId, groupA, groupB;
    UUID a1Id, b1Id, s0Id, profeAId, profeBId, profeLibreId;

    static final AtomicInteger IPS = new AtomicInteger();
    static final String EVENT = """
            {"title":"Clase en vivo","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"%s}""";
    static final String WEEKLY = """
            {"title":"Clase semanal","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
             "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123",
             "recurrence":{"freq":"WEEKLY","interval":1,"weekdays":["TU"],"count":4}%s}""";
    static final String RANGE = "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z";
    static final Instant REMIND_AT = Instant.parse("2026-11-02T20:00:00Z");

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z"));
        t = fixtures.provision("egf");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"EG1\",\"fullName\":\"Paralelos 1\"}"), "$.id");
        groupA = createGroup(courseId, "A");
        groupB = createGroup(courseId, "B");
        a1Id = user("alumnoa1", "student");
        b1Id = user("alumnob1", "student");
        s0Id = user("alumnos0", "student");
        profeAId = user("profea", "teacher");
        profeBId = user("profeb", "teacher");
        profeLibreId = user("profelibre", "teacher");
        addMembers(groupA, a1Id, profeAId);
        addMembers(groupB, b1Id, profeBId);
        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        a1 = api.login("alumnoa1", "ClaveUser123");
        b1 = api.login("alumnob1", "ClaveUser123");
        s0 = api.login("alumnos0", "ClaveUser123");
        profeA = api.login("profea", "ClaveUser123");
        profeB = api.login("profeb", "ClaveUser123");
        profeLibre = api.login("profelibre", "ClaveUser123");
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

    private String course() { return "/api/tenant/courses/" + courseId; }

    private String createGroup(String course, String name) {
        var r = api.post(admin, "/api/tenant/courses/" + course + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private UUID user(String login, String role) {
        UUID id = UUID.fromString(api.createUser(admin, login));
        assertThat(api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(id, role))).hasStatus(201);
        return id;
    }

    private void addMembers(String group, UUID... ids) {
        String users = String.join("\",\"", java.util.Arrays.stream(ids).map(UUID::toString).toList());
        assertThat(api.post(admin, course() + "/groups/" + group + "/members", "{\"userIds\":[\"" + users + "\"]}")).hasStatusOk();
    }

    private static String audience(String cohortId, String groupId) {
        return ",\"audience\":{\"cohortId\":%s,\"groupId\":%s}".formatted(cohortId == null ? "null" : "\"" + cohortId + "\"",
                groupId == null ? "null" : "\"" + groupId + "\"");
    }
    private static String forGroup(String groupId) { return audience(null, groupId); }

    private String create(String token, String body) {
        var r = api.post(token, course() + "/events", body);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private static String event(String id) { return "/api/tenant/events/" + id; }
    /** Los eventos del curso en noviembre (acotada al curso: el calendario general de quien no está matriculado, como el admin, no los trae). */
    private List<String> listed(String token) { return TenantApi.json(api.get(token, RANGE + "&courseId=" + courseId), "$.events[*].id"); }
    private void assertInvalidGroup(MvcTestResult r) {
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("EVENT_GROUP_INVALID");
    }

    private List<List<UUID>> recipients(String type) {
        var captor = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notifications, atLeast(0)).publish(captor.capture());
        return captor.getAllValues().stream().filter(r -> type.equals(r.type())).map(r -> (List<UUID>) List.copyOf(r.recipients())).toList();
    }

    private void remind() { TenantContext.runAs(t.tenantId(), () -> jobs.tick(REMIND_AT)); }

    @Test
    void anEventForAGroupIsSeenByItsMembersAndTheTeachersWhoSeeIt() {
        String id = create(admin, EVENT.formatted(forGroup(groupA)));

        for (String who : List.of(a1, profeA, profeLibre, admin)) {
            assertThat(api.get(who, event(id))).hasStatusOk();
            assertThat(listed(who)).contains(id);
        }
        for (String who : List.of(b1, s0, profeB)) {
            assertThat(api.get(who, event(id))).hasStatus(404);
            assertThat(api.get(who, event(id) + ".ics")).hasStatus(404);
            assertThat(listed(who)).doesNotContain(id);
        }
        var view = api.get(a1, event(id));
        assertThat(TenantApi.<String>json(view, "$.group.id")).isEqualTo(groupA);
        assertThat(TenantApi.<String>json(view, "$.group.name")).isEqualTo("A");
        assertThat(TenantApi.<Object>json(view, "$.cohort")).isNull();
        // Quien edita pero no ve el paralelo tampoco puede cambiar ni borrar el evento (404, como si no existiera).
        assertThat(api.patch(profeB, event(id), "{\"title\":\"Otro\"}")).hasStatus(404);
        assertThat(api.delete(profeB, event(id))).hasStatus(404);
        assertThat(api.patch(profeA, event(id), "{\"title\":\"Otro\"}")).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.get(admin, event(id)), "$.canEdit")).isTrue();
    }

    @Test
    void onlyThoseWhoSeeItAreNotifiedAndReminded() {
        String id = create(admin, EVENT.formatted(forGroup(groupA)));
        assertThat(recipients(CalendarNotificationTypes.CREATED)).hasSize(1);
        assertThat(recipients(CalendarNotificationTypes.CREATED).get(0)).containsExactlyInAnyOrder(a1Id, profeAId, profeLibreId);

        clearInvocations(courseGroups);
        remind();
        assertThat(recipients(CalendarNotificationTypes.REMINDER).get(0)).containsExactlyInAnyOrder(a1Id, profeAId, profeLibreId);
        // Una consulta en bloque, no una pregunta por cada matriculado.
        verify(courseGroups, times(1)).enrolledWhoSeeGroup(any(), any());
        verify(courseGroups, never()).seesGroup(any(), any(), any());

        assertThat(api.get(profeA, event(id) + "/attendees")).hasStatusOk();
        assertThat(TenantApi.<Integer>json(api.get(profeA, event(id) + "/attendees"), "$.noResponse")).isEqualTo(3);
        assertThat(api.delete(admin, event(id))).hasStatus(204);
        assertThat(recipients(CalendarNotificationTypes.CANCELLED).get(0)).containsExactlyInAnyOrder(a1Id, profeAId, profeLibreId);
    }

    @Test
    void theSubscribedCalendarFeedRespectsTheGroup() {
        create(admin, EVENT.formatted(forGroup(groupA)).replace("Clase en vivo", "Clase del paralelo A"));
        create(admin, EVENT.formatted("").replace("Clase en vivo", "Clase de todos"));

        String forA = body(fetch(subscribe(a1)));
        assertThat(forA).contains("SUMMARY:Clase del paralelo A\r\n", "SUMMARY:Clase de todos\r\n");
        String forB = body(fetch(subscribe(b1)));
        assertThat(forB).contains("SUMMARY:Clase de todos\r\n").doesNotContain("Clase del paralelo A");
        String forProfeB = body(fetch(subscribe(profeB)));
        assertThat(forProfeB).contains("SUMMARY:Clase de todos\r\n").doesNotContain("Clase del paralelo A");
        assertThat(body(fetch(subscribe(profeLibre)))).contains("SUMMARY:Clase del paralelo A\r\n");
    }

    private String subscribe(String user) {
        var r = api.post(user, "/api/tenant/calendar/feed", "");
        assertThat(r).hasStatus(201);
        String url = TenantApi.json(r, "$.url");
        return url.substring(("https://" + t.host()).length());
    }

    private MvcTestResult fetch(String path) {
        int n = IPS.incrementAndGet();
        return mvc.get().uri(path).header("Host", t.host()).header(TrustedProxyResolver.TOKEN_HEADER, env.getRequiredProperty("app.proxy.token"))
                .header("X-Forwarded-For", "10.78." + (n / 250) + "." + (n % 250 + 1)).exchange();
    }

    private static String body(MvcTestResult r) {
        assertThat(r).hasStatusOk();
        return TenantApi.body(r);
    }

    @Test
    void aGroupOfAnotherCourseOrAnInstitutionEventIsRejected() {
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"EG2\",\"fullName\":\"Otro curso\"}"), "$.id");
        String foreign = createGroup(other, "X");

        assertInvalidGroup(api.post(admin, course() + "/events", EVENT.formatted(forGroup(foreign))));
        assertInvalidGroup(api.post(admin, course() + "/events", EVENT.formatted(forGroup(UUID.randomUUID().toString()))));
        assertInvalidGroup(api.post(admin, "/api/tenant/events", EVENT.formatted(forGroup(groupA))));

        String id = create(admin, EVENT.formatted(""));
        assertInvalidGroup(api.patch(admin, event(id), "{" + forGroup(foreign).substring(1) + "}"));
        assertThat(api.get(a1, event(id))).hasStatusOk();
    }

    @Test
    void aRestrictedTeacherCannotAddressAnEventToASectionSheDoesNotSee() {
        assertInvalidGroup(api.post(profeB, course() + "/events", EVENT.formatted(forGroup(groupA))));
        String own = create(profeB, EVENT.formatted(forGroup(groupB)));
        assertThat(api.get(b1, event(own))).hasStatusOk();
        assertInvalidGroup(api.patch(profeB, event(own), "{" + forGroup(groupA).substring(1) + "}"));
        assertThat(create(profeLibre, EVENT.formatted(forGroup(groupA)))).isNotBlank();
    }

    @Test
    void cohortAndGroupTogetherAreRejected() {
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"Turno noche\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(a1Id))).hasStatusOk();

        assertInvalidGroup(api.post(admin, course() + "/events", EVENT.formatted(audience(cohort, groupA))));

        String id = create(admin, EVENT.formatted(audience(cohort, null)));
        assertInvalidGroup(api.patch(admin, event(id), "{" + audience(cohort, groupA).substring(1) + "}"));
        assertThat(TenantApi.<String>json(api.get(admin, event(id)), "$.cohort.id")).isEqualTo(cohort);
        // La audiencia pedida reemplaza a la anterior entera: pasar de la cohorte al paralelo quita la cohorte (cohortId nulo).
        assertThat(api.patch(admin, event(id), "{" + audience(null, groupA).substring(1) + "}")).hasStatusOk();
        var view = api.get(admin, event(id));
        assertThat(TenantApi.<Object>json(view, "$.cohort")).isNull();
        assertThat(TenantApi.<String>json(view, "$.group.id")).isEqualTo(groupA);
        // Y al revés.
        assertThat(api.patch(admin, event(id), "{" + audience(cohort, null).substring(1) + "}")).hasStatusOk();
        assertThat(TenantApi.<Object>json(api.get(admin, event(id)), "$.group")).isNull();
    }

    @Test
    void deletingTheGroupMakesTheEventCourseWide() {
        String id = create(admin, EVENT.formatted(forGroup(groupA)));
        String first = create(admin, WEEKLY.formatted(forGroup(groupA)));
        assertThat(listed(b1)).isEmpty();

        assertThat(api.delete(admin, course() + "/groups/" + groupA)).hasStatus2xxSuccessful();

        assertThat(TenantApi.<Object>json(api.get(admin, event(id)), "$.group")).isNull();
        assertThat(api.get(b1, event(id))).hasStatusOk();
        assertThat(api.get(b1, event(first))).hasStatusOk();
        assertThat(listed(b1)).hasSize(5).contains(id, first);
        assertThat(listed(s0)).hasSize(5);
        superuser(j -> {
            assertThat(j.queryForObject("SELECT count(*) FROM event_series WHERE tenant_id = ? AND group_id IS NOT NULL", Integer.class, t.tenantId())).isZero();
            assertThat(j.queryForObject("SELECT count(*) FROM event WHERE tenant_id = ? AND group_id IS NOT NULL", Integer.class, t.tenantId())).isZero();
        });
    }

    @Test
    void aSeriesKeepsItsGroupFromAGivenDateOn() {
        create(admin, WEEKLY.formatted(""));
        List<String> ids = TenantApi.json(api.get(admin, RANGE + "&courseId=" + courseId), "$.events[?(@.title == 'Clase semanal')].id");
        assertThat(ids).hasSize(4);
        // Cambiar el paralelo de una sola ocurrencia no es posible: la audiencia de una serie es una sola (igual que la cohorte).
        assertThat(api.patch(admin, event(ids.get(1)) + "?scope=THIS", "{" + forGroup(groupA).substring(1) + "}")).hasStatus(422);

        when(clock.now()).thenReturn(Instant.parse("2026-11-03T15:30:00Z"));   // la primera está en curso: conserva su audiencia
        assertThat(api.patch(admin, event(ids.get(1)) + "?scope=ALL", "{" + forGroup(groupA).substring(1) + "}")).hasStatusOk();

        assertThat(TenantApi.<Object>json(api.get(admin, event(ids.get(0))), "$.group")).isNull();
        for (int i = 1; i < 4; i++) assertThat(TenantApi.<String>json(api.get(admin, event(ids.get(i))), "$.group.id")).isEqualTo(groupA);
        assertThat(api.get(b1, event(ids.get(0)))).hasStatusOk();
        for (int i = 1; i < 4; i++) assertThat(api.get(b1, event(ids.get(i)))).hasStatus(404);
        assertThat(listed(a1)).hasSize(4);
        assertThat(listed(b1)).containsExactly(ids.get(0));
        superuser(j -> assertThat(j.queryForObject("SELECT count(*) FROM event_series WHERE tenant_id = ? AND group_id = ?::uuid", Integer.class,
                t.tenantId(), groupA)).isEqualTo(1));

        // Lo que se regenera después nace con el paralelo de la serie.
        assertThat(api.patch(admin, event(ids.get(1)) + "?scope=ALL", "{\"startsAt\":\"2026-11-11T15:00:00Z\"}")).hasStatusOk();
        List<String> regenerated = TenantApi.json(api.get(admin, RANGE + "&courseId=" + courseId), "$.events[?(@.title == 'Clase semanal' && @.group != null)].id");
        assertThat(regenerated).hasSize(3);
        assertThat(listed(b1)).hasSize(1);
    }

    @Test
    void aSeriesCreatedForAGroupCarriesItToEveryOccurrence() {
        create(admin, WEEKLY.formatted(forGroup(groupB)));
        assertThat(listed(b1)).hasSize(4);
        assertThat(listed(a1)).isEmpty();
        assertThat(listed(profeA)).isEmpty();
        assertThat(listed(profeB)).hasSize(4);
        assertThat(recipients(CalendarNotificationTypes.CREATED).get(0)).containsExactlyInAnyOrder(b1Id, profeBId, profeLibreId);
    }

    @Test
    void eventsWithoutGroupBehaveAsBefore() {
        String id = create(admin, EVENT.formatted(""));
        for (String who : List.of(a1, b1, s0, profeA, profeB, profeLibre, admin)) {
            assertThat(api.get(who, event(id))).hasStatusOk();
            assertThat(listed(who)).contains(id);
        }
        assertThat(TenantApi.<Object>json(api.get(b1, event(id)), "$.group")).isNull();
        assertThat(recipients(CalendarNotificationTypes.CREATED).get(0))
                .containsExactlyInAnyOrder(a1Id, b1Id, s0Id, profeAId, profeBId, profeLibreId);
        assertThat(api.patch(profeB, event(id), "{\"title\":\"Otro\"}")).hasStatusOk();
    }

    /** I-1: una ocurrencia pasada conserva su paralelo viejo; con ella en la mano no se reescribe ni se borra la serie que hoy es de otro paralelo. */
    @Test
    void aRestrictedEditorCannotTouchASeriesNowAddressedToASectionSheDoesNotSee() {
        create(admin, WEEKLY.formatted(forGroup(groupA)));
        String scoped = RANGE + "&courseId=" + courseId;
        List<String> ids = TenantApi.json(api.get(admin, scoped), "$.events[?(@.title == 'Clase semanal')].id");
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T15:30:00Z"));   // la primera ya empezó: conserva A
        assertThat(api.patch(admin, event(ids.get(1)) + "?scope=ALL", "{" + forGroup(groupB).substring(1) + "}")).hasStatusOk();
        assertThat(api.get(profeA, event(ids.get(0)))).hasStatusOk();
        clearInvocations(notifications);

        assertThat(api.patch(profeA, event(ids.get(0)) + "?scope=ALL", "{\"title\":\"Secuestrada\"}")).hasStatus(404);
        assertThat(api.patch(profeA, event(ids.get(0)) + "?scope=ALL", "{" + forGroup(null).substring(1) + "}")).hasStatus(404);
        assertThat(api.delete(profeA, event(ids.get(0)) + "?scope=ALL")).hasStatus(404);

        for (int i = 1; i < 4; i++) {
            var view = api.get(admin, event(ids.get(i)));
            assertThat(TenantApi.<String>json(view, "$.group.id")).isEqualTo(groupB);
            assertThat(TenantApi.<String>json(view, "$.title")).isEqualTo("Clase semanal");
        }
        verify(notifications, never()).publish(any());

        assertThat(api.patch(profeLibre, event(ids.get(0)) + "?scope=ALL", "{\"title\":\"Nueva\"}")).hasStatusOk();
        assertThat(api.delete(profeLibre, event(ids.get(0)) + "?scope=ALL")).hasStatus(204);
        assertThat(TenantApi.<List<String>>json(api.get(admin, scoped), "$.events[*].id")).hasSize(1);
    }

    /** M-3: la lista de asistencia solo muestra a la audiencia actual, no a quien respondió antes de que el evento fuera de un paralelo. */
    @Test
    void theAttendeeListFollowsTheCurrentAudience() {
        String id = create(admin, EVENT.formatted(""));
        assertThat(api.put(a1, event(id) + "/attendance?scope=THIS", "{\"status\":\"GOING\"}")).hasStatusOk();
        assertThat(api.put(b1, event(id) + "/attendance?scope=THIS", "{\"status\":\"GOING\"}")).hasStatusOk();
        assertThat(api.patch(admin, event(id), "{" + forGroup(groupA).substring(1) + "}")).hasStatusOk();

        var list = api.get(admin, event(id) + "/attendees");
        assertThat(TenantApi.<List<String>>json(list, "$.going[*].id")).containsExactly(a1Id.toString());
    }

    /**
     * I-2: en un evento de todo el curso, la lista de asistencia de una docente restringida solo nombra (y solo cuenta) a quienes ella ve
     * (sus estudiantes y el personal, como en la lista de participantes), sin una consulta por persona. Quien no está restringido, y el
     * curso en NONE, la ven entera.
     */
    @Test
    void theAttendeesOfAWholeCourseEventOnlyNameWhoARestrictedTeacherSees() {
        String id = create(admin, EVENT.formatted(""));
        assertThat(api.put(a1, event(id) + "/attendance?scope=THIS", "{\"status\":\"GOING\"}")).hasStatusOk();
        assertThat(api.put(b1, event(id) + "/attendance?scope=THIS", "{\"status\":\"GOING\"}")).hasStatusOk();
        assertThat(api.put(s0, event(id) + "/attendance?scope=THIS", "{\"status\":\"NOT_GOING\"}")).hasStatusOk();

        clearInvocations(courseGroups);
        var restricted = api.get(profeA, event(id) + "/attendees");
        assertThat(restricted).hasStatusOk();
        assertThat(TenantApi.body(restricted)).doesNotContain("alumnob1").doesNotContain("alumnos0");
        assertThat(TenantApi.<List<String>>json(restricted, "$.going[*].id")).containsExactly(a1Id.toString());
        assertThat(TenantApi.<List<String>>json(restricted, "$.notGoing[*].id")).isEmpty();
        assertThat(TenantApi.<Integer>json(restricted, "$.noResponse")).isEqualTo(3);       // los tres docentes; b1 y s0 no cuentan
        verify(courseGroups, never()).canSeePerson(any(), any(), any());

        var free = api.get(profeLibre, event(id) + "/attendees");
        assertThat(TenantApi.<List<String>>json(free, "$.going[*].id")).containsExactlyInAnyOrder(a1Id.toString(), b1Id.toString());
        assertThat(TenantApi.<List<String>>json(free, "$.notGoing[*].id")).containsExactly(s0Id.toString());
        assertThat(TenantApi.<Integer>json(free, "$.noResponse")).isEqualTo(3);           // los tres docentes

        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"NONE\"}")).hasStatusOk();
        var none = api.get(profeA, event(id) + "/attendees");
        assertThat(TenantApi.<List<String>>json(none, "$.going[*].id")).containsExactlyInAnyOrder(a1Id.toString(), b1Id.toString());
        assertThat(TenantApi.<Integer>json(none, "$.noResponse")).isEqualTo(3);
    }

    /** M-4: un estudiante de otro paralelo no responde, no entra a la reunión; un docente que no lo ve tampoco ve las grabaciones. */
    @Test
    void otherSectionsCannotAnswerJoinOrSeeRecordings() {
        String id = create(admin, EVENT.formatted(forGroup(groupA)));
        assertThat(api.put(b1, event(id) + "/attendance?scope=THIS", "{\"status\":\"GOING\"}")).hasStatus(404);
        assertThat(api.post(b1, event(id) + "/meeting/join", "")).hasStatus(404);
        assertThat(api.get(profeB, event(id) + "/recordings")).hasStatus(404);
    }
}
