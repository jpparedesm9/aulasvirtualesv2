package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Cohorte del evento (fase 3C): crear, cambiar y quitar, series con «Todos», la regla de «solo este», la validación y las elegibles. */
class EventCohortFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @MockitoBean CalendarClock clock;
    final List<UUID> tenants = new ArrayList<>();
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, outsider, courseId, night, empty; UUID student2Id;

    static final String EVENT = """
            {"title":"Clase en vivo","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"%s}""";
    static final String WEEKLY = """
            {"title":"Clase semanal","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
             "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123",
             "recurrence":{"freq":"WEEKLY","interval":1,"weekdays":["TU"],"count":4}%s}""";
    static final String RANGE = "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z";

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z"));
        t = fixtures.provision("evc");
        tenants.add(t.tenantId());
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"EC1\",\"fullName\":\"Cohortes 1\"}"), "$.id");
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        UUID studentId = UUID.fromString(api.createUser(admin, "alumna"));
        student2Id = UUID.fromString(api.createUser(admin, "alumno"));
        UUID outsiderId = UUID.fromString(api.createUser(admin, "ajeno"));
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        enrol(student2Id, "student");
        night = cohort(api, admin, "Turno noche", studentId);
        empty = cohort(api, admin, "Vacía", outsiderId);          // tiene un miembro, pero ninguno matriculado en el curso
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        outsider = api.login("ajeno", "ClaveUser123");
    }

    @AfterEach
    void cleanUp() {
        for (UUID id : tenants) superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", id));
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

    private static String cohort(TenantApi api, String token, String name, UUID member) {
        String id = TenantApi.json(api.post(token, "/api/tenant/cohorts", "{\"name\":\"%s\"}".formatted(name)), "$.id");
        assertThat(api.post(token, "/api/tenant/cohorts/" + id + "/members", "{\"userIds\":[\"%s\"]}".formatted(member))).hasStatusOk();
        return id;
    }

    private static String audience(String cohortId) { return ",\"audience\":{\"cohortId\":\"%s\"}".formatted(cohortId); }
    private String events() { return "/api/tenant/courses/" + courseId + "/events"; }
    private String event(String id) { return "/api/tenant/events/" + id; }

    private List<String> cohortsOfSeries(String eventId) {
        List<String> out = new ArrayList<>();
        superuser(j -> j.queryForList("""
                SELECT cohort_id::text AS c FROM event WHERE series_id = (SELECT series_id FROM event WHERE id = ?::uuid) ORDER BY starts_at""",
                eventId).forEach(m -> out.add((String) m.get("c"))));
        return out;
    }

    @Test
    void createWithCohortShowsItInTheView() {
        var r = api.post(teacher, events(), EVENT.formatted(audience(night)));
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<String>json(r, "$.cohort.id")).isEqualTo(night);
        assertThat(TenantApi.<String>json(r, "$.cohort.name")).isEqualTo("Turno noche");
        String id = TenantApi.json(r, "$.id");
        assertThat(TenantApi.<String>json(api.get(teacher, event(id)), "$.cohort.name")).isEqualTo("Turno noche");
        var plain = api.post(teacher, events(), EVENT.formatted(""));
        assertThat(plain).hasStatus(201);
        assertThat(TenantApi.<Object>json(plain, "$.cohort")).isNull();
    }

    /** Review Focus 4: inexistente, sin matriculados en el curso o de otra institución ⇒ 422 y nada escrito. */
    @Test
    void invalidCohortsAre422() {
        var other = fixtures.provision("evc2");
        tenants.add(other.tenantId());
        var otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        String foreign = cohort(otherApi, otherAdmin, "Ajena", UUID.fromString(otherApi.createUser(otherAdmin, "fuera")));
        for (String c : List.of(UUID.randomUUID().toString(), empty, foreign)) {
            assertThat(api.post(teacher, events(), EVENT.formatted(audience(c)))).hasStatus(422)
                    .bodyJson().extractingPath("$.code").isEqualTo("EVENT_COHORT_INVALID");
            assertThat(api.post(teacher, events(), WEEKLY.formatted(audience(c)))).hasStatus(422)
                    .bodyJson().extractingPath("$.code").isEqualTo("EVENT_COHORT_INVALID");
        }
        assertThat(api.post(admin, "/api/tenant/events", EVENT.formatted(audience(foreign)))).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_COHORT_INVALID");
        superuser(j -> {
            assertThat(j.queryForObject("SELECT count(*) FROM event WHERE tenant_id = ?", Integer.class, t.tenantId())).isZero();
            assertThat(j.queryForObject("SELECT count(*) FROM event_series WHERE tenant_id = ?", Integer.class, t.tenantId())).isZero();
        });
    }

    @Test
    void patchChangesAndClearsTheCohort() {
        String id = TenantApi.json(api.post(teacher, events(), EVENT.formatted("")), "$.id");
        var set = api.patch(teacher, event(id), "{" + audience(night).substring(1) + "}");
        assertThat(set).hasStatusOk();
        assertThat(TenantApi.<String>json(set, "$.cohort.name")).isEqualTo("Turno noche");
        var untouched = api.patch(teacher, event(id), "{\"title\":\"Repaso\"}");
        assertThat(TenantApi.<String>json(untouched, "$.cohort.name")).isEqualTo("Turno noche");
        assertThat(api.patch(teacher, event(id), "{" + audience(empty).substring(1) + "}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_COHORT_INVALID");
        var cleared = api.patch(teacher, event(id), "{\"audience\":{\"cohortId\":null}}");
        assertThat(cleared).hasStatusOk();
        assertThat(TenantApi.<Object>json(cleared, "$.cohort")).isNull();
        assertThat(TenantApi.<Object>json(api.patch(teacher, event(id), "{\"title\":\"Otra\"}"), "$.cohort")).isNull();
    }

    /** R2, Review Focus 5: la serie y sus ocurrencias llevan la cohorte; «Todos» la quita de la serie y de las futuras, desprendidas incluidas. */
    @Test
    void seriesCopiesTheCohortAndAllChangesTheFuture() {
        String first = TenantApi.json(api.post(teacher, events(), WEEKLY.formatted(audience(night))), "$.id");
        List<String> ids = TenantApi.json(api.get(teacher, RANGE), "$.events[*].id");
        assertThat(ids).hasSize(4).startsWith(first);
        assertThat(cohortsOfSeries(first)).containsExactly(night, night, night, night);
        assertThat(api.patch(teacher, event(ids.get(2)) + "?scope=THIS", "{\"title\":\"Repaso\"}")).hasStatusOk();   // desprendida
        when(clock.now()).thenReturn(Instant.parse("2026-11-09T12:00:00Z"));                                           // la primera ya pasó
        var r = api.patch(teacher, event(ids.get(1)) + "?scope=ALL", "{\"audience\":{\"cohortId\":null}}");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Object>json(r, "$.cohort")).isNull();
        assertThat(cohortsOfSeries(first)).containsExactly(night, null, null, null);
        assertThat(TenantApi.<String>json(api.get(teacher, event(first)), "$.cohort.name")).isEqualTo("Turno noche");
        superuser(j -> assertThat(j.queryForObject("SELECT cohort_id FROM event_series WHERE id = (SELECT series_id FROM event WHERE id = ?::uuid)",
                UUID.class, first)).isNull());
        // y volver a ponerla con «Todos» desde la segunda: solo las futuras y la serie
        assertThat(api.patch(teacher, event(ids.get(1)) + "?scope=ALL", "{" + audience(night).substring(1) + "}")).hasStatusOk();
        assertThat(cohortsOfSeries(first)).containsExactly(night, night, night, night);
        superuser(j -> assertThat(j.queryForObject("SELECT cohort_id::text FROM event_series WHERE id = (SELECT series_id FROM event WHERE id = ?::uuid)",
                String.class, first)).isEqualTo(night));
    }

    /** R1: la cohorte de una ocurrencia de serie solo se cambia con «Todos». */
    @Test
    void thisScopeCannotChangeASeriesCohort() {
        TenantApi.json(api.post(teacher, events(), WEEKLY.formatted("")), "$.id");
        List<String> ids = TenantApi.json(api.get(teacher, RANGE), "$.events[*].id");
        assertThat(api.patch(teacher, event(ids.get(1)) + "?scope=THIS", "{" + audience(night).substring(1) + "}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_SCOPE_INVALID");
        assertThat(api.patch(teacher, event(ids.get(1)) + "?scope=THIS", "{\"audience\":{\"cohortId\":null}}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_SCOPE_INVALID");
        assertThat(cohortsOfSeries(ids.get(0))).containsOnlyNulls();
    }

    /** R5: con curso, las que tienen un matriculado (permisos de crear en el curso); sin curso, todas (`event:manage`). */
    @Test
    void eligibleCohorts() {
        var r = api.get(teacher, "/api/tenant/calendar/cohorts?courseId=" + courseId);
        assertThat(r).hasStatusOk();
        assertThat(r).headers().hasValue("Cache-Control", "no-store");
        assertThat(TenantApi.<List<String>>json(r, "$[*].name")).containsExactly("Turno noche");
        assertThat(TenantApi.<List<String>>json(r, "$[*].id")).containsExactly(night);
        assertThat(api.get(student, "/api/tenant/calendar/cohorts?courseId=" + courseId)).hasStatus(403);
        assertThat(api.get(outsider, "/api/tenant/calendar/cohorts?courseId=" + courseId)).hasStatus(404);
        assertThat(TenantApi.<List<String>>json(api.get(admin, "/api/tenant/calendar/cohorts"), "$[*].name")).containsExactly("Turno noche", "Vacía");
        assertThat(api.get(teacher, "/api/tenant/calendar/cohorts")).hasStatus(403);
    }

    /** Serie con la cohorte noche; con la primera ya pasada, «Todos» desde la segunda la cambia a {@code other}: noche, other, other, other. */
    private List<String> seriesWithCohortChangedFromTheSecond(String other) {
        String first = TenantApi.json(api.post(teacher, events(), WEEKLY.formatted(audience(night))), "$.id");
        List<String> ids = TenantApi.json(api.get(teacher, RANGE), "$.events[*].id");
        assertThat(ids).hasSize(4).startsWith(first);
        when(clock.now()).thenReturn(Instant.parse("2026-11-04T12:00:00Z"));                                           // la primera ya pasó
        assertThat(api.patch(teacher, event(ids.get(1)) + "?scope=ALL", "{" + audience(other).substring(1) + "}")).hasStatusOk();
        assertThat(cohortsOfSeries(first)).containsExactly(night, other, other, other);
        return ids;
    }

    /** Regenerar con «Todos» desde la primera (pasada, aún noche) sin audiencia: lo regenerado lleva la cohorte de la SERIE. */
    @Test
    void regeneratingFromAPastOccurrenceKeepsTheSeriesCohort() {
        String day = cohort(api, admin, "Turno día", student2Id);
        List<String> ids = seriesWithCohortChangedFromTheSecond(day);
        assertThat(api.patch(teacher, event(ids.get(0)) + "?scope=ALL", "{\"startsAt\":\"2026-11-05T15:00:00Z\"}")).hasStatusOk();
        assertThat(cohortsOfSeries(ids.get(0))).hasSize(4).containsOnly(day);
    }

    /** Lo mismo con audiencia en el PATCH: lo regenerado lleva la pedida. */
    @Test
    void regeneratingWithAudienceUsesTheRequestedCohort() {
        String day = cohort(api, admin, "Turno día", student2Id);
        List<String> ids = seriesWithCohortChangedFromTheSecond(day);
        assertThat(api.patch(teacher, event(ids.get(0)) + "?scope=ALL",
                "{\"startsAt\":\"2026-11-05T15:00:00Z\"" + audience(night) + "}")).hasStatusOk();
        assertThat(cohortsOfSeries(ids.get(0))).hasSize(4).containsOnly(night);
        superuser(j -> assertThat(j.queryForObject("SELECT cohort_id::text FROM event_series WHERE id = (SELECT series_id FROM event WHERE id = ?::uuid)",
                String.class, ids.get(0))).isEqualTo(night));
    }

    /** R3: pedir la cohorte que ya tiene la serie no la revalida aunque haya dejado de ser elegible (la editada tenía otra). */
    @Test
    void requestingTheSeriesCohortIsNotRevalidated() {
        String day = cohort(api, admin, "Turno día", student2Id);
        List<String> ids = seriesWithCohortChangedFromTheSecond(day);
        assertThat(api.delete(admin, "/api/tenant/cohorts/" + day + "/members/" + student2Id)).hasStatus2xxSuccessful();   // ya no es elegible
        assertThat(api.patch(teacher, event(ids.get(0)) + "?scope=ALL",
                "{\"startsAt\":\"2026-11-05T15:00:00Z\"" + audience(day) + "}")).hasStatusOk();
        assertThat(cohortsOfSeries(ids.get(0))).hasSize(4).containsOnly(day);
    }
}
