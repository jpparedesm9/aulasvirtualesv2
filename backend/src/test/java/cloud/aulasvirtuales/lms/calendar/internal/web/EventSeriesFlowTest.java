package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.calendar.internal.EventStore;
import cloud.aulasvirtuales.lms.calendar.internal.SeriesStore;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
import org.springframework.transaction.support.TransactionTemplate;

@Import(EventSeriesFlowTest.MemoryStorage.class)
class EventSeriesFlowTest extends AbstractIntegrationTest {
    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired SeriesStore seriesStore;
    @Autowired EventStore eventStore;
    @Autowired TransactionTemplate tx;
    // Reloj fijo: las fechas de las pruebas no caducan con el paso del tiempo real.
    @MockitoBean CalendarClock clock;
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, outsider, courseId;

    static final String WEEKLY = """
            {"title":"Clase semanal","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
             "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123",
             "recurrence":{"freq":"WEEKLY","interval":1,"weekdays":["TU","TH"],"count":6}}""";
    static final String SINGLE = """
            {"title":"Clase suelta","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
             "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"}""";

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z"));
        t = fixtures.provision("evs");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"EVS1\",\"fullName\":\"Eventos serie 1\"}"), "$.id");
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
    void teacherCreatesWeeklySeriesAndStudentSeesEveryOccurrence() {
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/events", WEEKLY);
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<String>json(r, "$.startsAt")).isEqualTo("2026-11-03T15:00:00Z");
        assertThat(TenantApi.<String>json(r, "$.series.freq")).isEqualTo("WEEKLY");
        assertThat(TenantApi.<List<String>>json(r, "$.series.weekdays")).containsExactly("TU", "TH");
        assertThat(TenantApi.<Integer>json(r, "$.series.count")).isEqualTo(6);
        assertThat(TenantApi.<String>json(r, "$.series.startDate")).isEqualTo("2026-11-03");
        assertThat(TenantApi.<Boolean>json(r, "$.detached")).isFalse();
        var cal = api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z&courseId=" + courseId);
        assertThat(TenantApi.<List<String>>json(cal, "$.events[*].startsAt")).containsExactly(
                "2026-11-03T15:00:00Z", "2026-11-05T15:00:00Z", "2026-11-10T15:00:00Z", "2026-11-12T15:00:00Z", "2026-11-17T15:00:00Z", "2026-11-19T15:00:00Z");
        assertThat(TenantApi.<List<String>>json(cal, "$.events[*].series.id")).hasSize(6).containsOnly(TenantApi.<String>json(r, "$.series.id"));
    }

    @Test
    void aWeeklyRuleWithoutTheStartDayStillIncludesIt() {
        String body = WEEKLY.replace("\"weekdays\":[\"TU\",\"TH\"],\"count\":6", "\"weekdays\":[\"TH\"],\"count\":3");
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/events", body);
        assertThat(r).hasStatus(201);
        // La regla se guarda y se devuelve normalizada con el día de inicio (martes).
        assertThat(TenantApi.<List<String>>json(r, "$.series.weekdays")).containsExactly("TU", "TH");
        var cal = api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z&courseId=" + courseId);
        assertThat(TenantApi.<List<String>>json(cal, "$.events[*].startsAt")).containsExactly(
                "2026-11-03T15:00:00Z", "2026-11-05T15:00:00Z", "2026-11-10T15:00:00Z");
    }

    @Test
    void creatingASeriesNotifiesOnce() {
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", WEEKLY)).hasStatus(201);
        var inbox = api.get(student, "/api/tenant/notifications");
        assertThat(TenantApi.<List<String>>json(inbox, "$.items[*].type")).containsExactly("event.created");
        assertThat(TenantApi.<List<String>>json(inbox, "$.items[*].body")).singleElement().asString()
                .contains("Clase semanal").contains("se repite cada semana (ma, ju)");
        assertThat(TenantApi.<List<String>>json(api.get(teacher, "/api/tenant/notifications"), "$.items[*].type")).isEmpty();
    }

    @Test
    void invalidRecurrenceIsRejectedAndCreatesNothing() {
        String daily200 = WEEKLY.replace("\"recurrence\":{\"freq\":\"WEEKLY\",\"interval\":1,\"weekdays\":[\"TU\",\"TH\"],\"count\":6}",
                "\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"until\":\"2027-05-20\"}");
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", daily200)).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_RECURRENCE_INVALID");
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", WEEKLY.replace("\"freq\":\"WEEKLY\"", "\"freq\":\"YEARLY\""))).hasStatus(422);
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", WEEKLY.replace("\"TH\"", "\"XX\""))).hasStatus(422);
        var cal = api.get(teacher, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2027-01-31T00:00:00Z&courseId=" + courseId);
        assertThat(TenantApi.<List<Object>>json(cal, "$.events")).isEmpty();
    }

    @Test
    void studentCannotCreateASeries() {
        assertThat(api.post(student, "/api/tenant/courses/" + courseId + "/events", WEEKLY)).hasStatus(403);
    }

    @Test
    void aSingleEventHasNoSeries() {
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/events", SINGLE);
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<Object>json(r, "$.series")).isNull();
        assertThat(TenantApi.<Boolean>json(r, "$.detached")).isFalse();
    }

    @Test
    void monthlyInstitutionSeriesOnThe31st() {
        String body = """
                {"title":"Consejo","startsAt":"2027-01-31T14:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
                 "locationKind":"IN_PERSON","locationAddress":"Aula magna","recurrence":{"freq":"MONTHLY","interval":1,"count":3}}""";
        assertThat(api.post(admin, "/api/tenant/events", body)).hasStatus(201);
        var cal = api.get(admin, "/api/tenant/calendar?from=2027-01-01T00:00:00Z&to=2027-04-01T00:00:00Z");
        assertThat(TenantApi.<List<String>>json(cal, "$.events[*].startsAt")).containsExactly("2027-01-31T14:00:00Z", "2027-03-31T14:00:00Z");
    }

    @Test
    void aWeeklyRuleWithoutWeekdaysIsRejected() {
        String body = WEEKLY.replace("\"weekdays\":[\"TU\",\"TH\"],\"count\":6", "\"count\":3");
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", body)).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_RECURRENCE_INVALID");
        assertThat(occurrences()).isEmpty();
    }

    private String createWeekly() { return TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", WEEKLY), "$.id"); }
    private List<Map<String, Object>> occurrences() {
        return TenantApi.json(api.get(teacher, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-15T00:00:00Z&courseId=" + courseId), "$.events");
    }
    private String idAt(String startsAt) {
        return occurrences().stream().filter(e -> startsAt.equals(e.get("startsAt"))).map(e -> (String) e.get("id")).findFirst().orElseThrow();
    }

    @Test
    void editingOnlyThisOccurrenceDetachesItAndLeavesTheRest() {
        createWeekly();
        String second = idAt("2026-11-05T15:00:00Z");
        assertThat(api.patch(teacher, "/api/tenant/events/" + second, "{\"title\":\"Clase especial\",\"startsAt\":\"2026-11-06T15:00:00Z\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.detached").isEqualTo(true);
        assertThat(occurrences()).extracting(e -> e.get("title")).containsOnly("Clase semanal", "Clase especial");
        assertThat(occurrences()).filteredOn(e -> "Clase especial".equals(e.get("title"))).extracting(e -> e.get("startsAt")).containsExactly("2026-11-06T15:00:00Z");
    }

    @Test
    void recurrenceCannotChangeForOnlyThisOccurrence() {
        String first = createWeekly();
        assertThat(api.patch(teacher, "/api/tenant/events/" + first, "{\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":3}}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_SCOPE_INVALID");
        assertThat(api.patch(teacher, "/api/tenant/events/" + first + "?scope=SOME", "{\"title\":\"x\"}")).hasStatus(422);
    }

    @Test
    void editingAllMovesFutureAttachedOccurrencesAndKeepsIds() {
        createWeekly();
        when(clock.now()).thenReturn(Instant.parse("2026-11-08T12:00:00Z"));          // ya pasaron el 3 y el 5
        String twelfth = idAt("2026-11-12T15:00:00Z");
        api.patch(teacher, "/api/tenant/events/" + twelfth, "{\"title\":\"Suelta\"}");   // desprendida
        String tenth = idAt("2026-11-10T15:00:00Z");
        List<Object> idsBefore = occurrences().stream().map(e -> e.get("id")).toList();
        assertThat(api.patch(teacher, "/api/tenant/events/" + tenth + "?scope=ALL",
                "{\"title\":\"Clase movida\",\"startsAt\":\"2026-11-10T17:00:00Z\"}")).hasStatusOk();   // mismo día local, 2 h más tarde
        var after = occurrences();
        assertThat(after.stream().map(e -> e.get("id")).toList()).containsExactlyInAnyOrderElementsOf(idsBefore);
        assertThat(after).extracting(e -> e.get("startsAt") + " " + e.get("title")).containsExactly(
                "2026-11-03T15:00:00Z Clase semanal",
                "2026-11-05T15:00:00Z Clase semanal",
                "2026-11-10T17:00:00Z Clase movida",
                "2026-11-12T15:00:00Z Suelta",
                "2026-11-17T17:00:00Z Clase movida",
                "2026-11-19T17:00:00Z Clase movida");
    }

    @Test
    void movingAllFromTuesdayToThursdayRegeneratesFromTheNewAnchor() {
        createWeekly();
        when(clock.now()).thenReturn(Instant.parse("2026-11-08T12:00:00Z"));          // ya pasaron el 3 y el 5
        String tenth = idAt("2026-11-10T15:00:00Z");
        String seriesId = TenantApi.json(api.get(teacher, "/api/tenant/events/" + tenth), "$.series.id");
        var before = occurrences();
        var moved = api.patch(teacher, "/api/tenant/events/" + tenth + "?scope=ALL", "{\"startsAt\":\"2026-11-12T15:00:00Z\"}");
        assertThat(moved).hasStatusOk();
        assertThat(TenantApi.<Integer>json(moved, "$.series.count")).isEqualTo(4);
        assertThat(TenantApi.<String>json(moved, "$.series.startDate")).isEqualTo("2026-11-12");
        var after = occurrences();
        // Las pasadas (3 y 5) no se tocan. El editado conserva su id y es el ancla nueva (jueves 12). Sin regla nueva, el total planificado
        // (6) se conserva: antes del 10 había 2 huecos, así que quedan 4 desde el ancla (12, 17, 19 y 24). Las futuras viejas se generan de nuevo.
        assertThat(after).extracting(e -> e.get("startsAt")).containsExactly(
                "2026-11-03T15:00:00Z", "2026-11-05T15:00:00Z", "2026-11-12T15:00:00Z", "2026-11-17T15:00:00Z", "2026-11-19T15:00:00Z",
                "2026-11-24T15:00:00Z");
        assertThat(idStartSequence(after.subList(0, 2))).isEqualTo(idStartSequence(before.subList(0, 2)));
        assertThat(after.get(2).get("id")).isEqualTo(tenth);
        var edited = api.get(teacher, "/api/tenant/events/" + tenth);
        assertThat(TenantApi.<String>json(edited, "$.startsAt")).isEqualTo("2026-11-12T15:00:00Z");
        assertThat(TenantApi.<String>json(edited, "$.series.id")).isEqualTo(seriesId);
    }

    @Test
    void aDetachedOccurrenceSurvivesRegeneration() {
        createWeekly();
        when(clock.now()).thenReturn(Instant.parse("2026-11-08T12:00:00Z"));
        String twelfth = idAt("2026-11-12T15:00:00Z");
        assertThat(api.patch(teacher, "/api/tenant/events/" + twelfth, "{\"title\":\"Suelta\"}")).hasStatusOk();
        String tenth = idAt("2026-11-10T15:00:00Z");
        assertThat(api.patch(teacher, "/api/tenant/events/" + tenth + "?scope=ALL",
                "{\"recurrence\":{\"freq\":\"WEEKLY\",\"interval\":1,\"weekdays\":[\"TU\",\"TH\"],\"count\":4}}")).hasStatusOk();
        // Desde el 10, 4 veces: 10, 12, 17 y 19. El 12 lo ocupa la desprendida, que se queda tal cual y no se duplica.
        assertThat(occurrences()).extracting(e -> e.get("startsAt") + " " + e.get("title")).containsExactly(
                "2026-11-03T15:00:00Z Clase semanal",
                "2026-11-05T15:00:00Z Clase semanal",
                "2026-11-10T15:00:00Z Clase semanal",
                "2026-11-12T15:00:00Z Suelta",
                "2026-11-17T15:00:00Z Clase semanal",
                "2026-11-19T15:00:00Z Clase semanal");
        assertThat(idAt("2026-11-12T15:00:00Z")).isEqualTo(twelfth);
    }

    @Test
    void movingTheAnchorOntoAKeptDetachedDayIsAConflict() {
        createWeekly();
        when(clock.now()).thenReturn(Instant.parse("2026-11-08T12:00:00Z"));
        assertThat(api.patch(teacher, "/api/tenant/events/" + idAt("2026-11-12T15:00:00Z"), "{\"title\":\"Suelta\"}")).hasStatusOk();
        String tenth = idAt("2026-11-10T15:00:00Z");
        var before = occurrences();
        assertThat(api.patch(teacher, "/api/tenant/events/" + tenth + "?scope=ALL", "{\"startsAt\":\"2026-11-12T15:00:00Z\"}")).hasStatus(409);
        assertThat(occurrences()).isEqualTo(before);
    }

    @Test
    void anInvalidNewRuleDeletesNothing() {
        String first = createWeekly();
        assertThat(api.patch(teacher, "/api/tenant/events/" + first + "?scope=ALL",
                "{\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"until\":\"2027-09-01\"}}")).hasStatus(422);
        assertThat(occurrences()).hasSize(6);
    }

    @Test
    void aSingleEventBecomesASeries() {
        String id = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", SINGLE), "$.id");
        assertThat(api.patch(teacher, "/api/tenant/events/" + id + "?scope=ALL", "{\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":3}}")).hasStatusOk()
                .bodyJson().extractingPath("$.series.freq").isEqualTo("DAILY");
        assertThat(occurrences()).extracting(e -> e.get("startsAt")).containsExactly("2026-11-03T15:00:00Z", "2026-11-04T15:00:00Z", "2026-11-05T15:00:00Z");
        assertThat(occurrences().get(0).get("id")).isEqualTo(id);
        assertThat(api.get(teacher, "/api/tenant/events/" + id)).bodyJson().extractingPath("$.series.startDate").isEqualTo("2026-11-03");
    }

    @Test
    void concurrentRuleChangesDoNotDuplicateOccurrences() throws Exception {
        String first = createWeekly();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        String body = "{\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":10}}";
        var a = pool.submit(() -> { start.await(); return api.patch(teacher, "/api/tenant/events/" + first + "?scope=ALL", body); });
        var b = pool.submit(() -> { start.await(); return api.patch(teacher, "/api/tenant/events/" + first + "?scope=ALL", body); });
        start.countDown();
        assertThat(a.get()).hasStatusOk();
        assertThat(b.get()).hasStatusOk();
        pool.shutdown();
        assertThat(occurrences()).hasSize(10);
    }

    private boolean seriesExists(String seriesId) {
        return Boolean.TRUE.equals(TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> seriesStore.find(UUID.fromString(seriesId)).isPresent())));
    }
    private List<String> bell(String token) { return TenantApi.json(api.get(token, "/api/tenant/notifications"), "$.items[*].type"); }
    private List<String> cancelledBodies(String token) {
        return TenantApi.json(api.get(token, "/api/tenant/notifications"), "$.items[?(@.type == 'event.cancelled')].body");
    }

    @Test
    void deletingOnlyThisRemovesOneOccurrence() {
        createWeekly();
        assertThat(api.delete(teacher, "/api/tenant/events/" + idAt("2026-11-05T15:00:00Z"))).hasStatus(204);
        assertThat(occurrences()).hasSize(5);
        assertThat(bell(student)).containsExactlyInAnyOrder("event.created", "event.cancelled");
        assertThat(cancelledBodies(student)).singleElement().asString().doesNotContain("se cancelan también");
    }

    @Test
    void deletingAllKeepsPastOccurrencesAndEndsTheSeriesThere() {
        createWeekly();
        when(clock.now()).thenReturn(Instant.parse("2026-11-08T12:00:00Z"));
        String tenth = idAt("2026-11-10T15:00:00Z");
        assertThat(api.delete(teacher, "/api/tenant/events/" + tenth + "?scope=ALL")).hasStatus(204);
        assertThat(occurrences()).extracting(e -> e.get("startsAt")).containsExactly("2026-11-03T15:00:00Z", "2026-11-05T15:00:00Z");
        assertThat(api.get(teacher, "/api/tenant/events/" + idAt("2026-11-03T15:00:00Z"))).bodyJson().extractingPath("$.series.until").isEqualTo("2026-11-05");
        // Se borraron cuatro ocurrencias futuras y el alumno recibe un solo event.cancelled, que dice que caen también las otras tres.
        assertThat(bell(student)).containsExactlyInAnyOrder("event.created", "event.cancelled");
        assertThat(cancelledBodies(student)).singleElement().asString().contains("Clase semanal").contains("10 nov 2026")
                .contains(" · se cancelan también las siguientes de la serie (3)");
    }

    @Test
    void deletingAPastOccurrenceDoesNotNotify() {
        createWeekly();
        when(clock.now()).thenReturn(Instant.parse("2026-11-08T12:00:00Z"));
        assertThat(api.delete(teacher, "/api/tenant/events/" + idAt("2026-11-03T15:00:00Z"))).hasStatus(204);
        assertThat(bell(student)).containsExactly("event.created");
    }

    @Test
    void deletingAllOfAFutureSeriesRemovesTheSeries() {
        String first = createWeekly();
        String seriesId = TenantApi.json(api.get(teacher, "/api/tenant/events/" + first), "$.series.id");
        assertThat(api.delete(teacher, "/api/tenant/events/" + first + "?scope=ALL")).hasStatus(204);
        assertThat(occurrences()).isEmpty();
        assertThat(api.get(teacher, "/api/tenant/events/" + first)).hasStatus(404);
        // La fila de la serie también desaparece, no solo sus ocurrencias.
        assertThat(seriesExists(seriesId)).isFalse();
        assertThat(bell(student)).containsExactlyInAnyOrder("event.created", "event.cancelled");
    }

    @Test
    void deletingTheLastRemainingOccurrenceRemovesTheSeries() {
        String body = WEEKLY.replace("\"count\":6", "\"count\":2");
        String first = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", body), "$.id");
        String seriesId = TenantApi.json(api.get(teacher, "/api/tenant/events/" + first), "$.series.id");
        assertThat(api.delete(teacher, "/api/tenant/events/" + first)).hasStatus(204);
        assertThat(seriesExists(seriesId)).isTrue();
        assertThat(api.delete(teacher, "/api/tenant/events/" + idAt("2026-11-05T15:00:00Z"))).hasStatus(204);
        assertThat(seriesExists(seriesId)).isFalse();
    }

    @Test
    void deleteWithAnUnknownScopeIsRejectedAndOnlyEditorsCanDelete() {
        String first = createWeekly();
        assertThat(api.delete(teacher, "/api/tenant/events/" + first + "?scope=SOME")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_SCOPE_INVALID");
        assertThat(api.delete(student, "/api/tenant/events/" + first + "?scope=ALL")).hasStatus(403);
        assertThat(api.delete(outsider, "/api/tenant/events/" + first + "?scope=ALL")).hasStatus(404);
        assertThat(occurrences()).hasSize(6);
    }

    @Test
    void changingTheRuleRegeneratesWithoutResurrectingDeletedDays() {
        createWeekly();
        assertThat(api.delete(teacher, "/api/tenant/events/" + idAt("2026-11-10T15:00:00Z"))).hasStatus(204);   // THIS por defecto
        String first = idAt("2026-11-03T15:00:00Z");
        assertThat(api.patch(teacher, "/api/tenant/events/" + first + "?scope=ALL",
                "{\"recurrence\":{\"freq\":\"WEEKLY\",\"interval\":1,\"weekdays\":[\"TU\"],\"until\":\"2026-11-24\"}}")).hasStatusOk();
        assertThat(occurrences()).extracting(e -> e.get("startsAt")).containsExactly(
                "2026-11-03T15:00:00Z", "2026-11-17T15:00:00Z", "2026-11-24T15:00:00Z");
        assertThat(api.get(teacher, "/api/tenant/events/" + first)).bodyJson().extractingPath("$.series.until").isEqualTo("2026-11-24");
    }

    @Test
    void seriesIcsHasEveryFutureOccurrence() throws Exception {
        String first = createWeekly();
        var r = api.get(student, "/api/tenant/events/" + first + ".ics?scope=ALL");
        assertThat(r).hasStatusOk();
        String seriesId = TenantApi.json(api.get(student, "/api/tenant/events/" + first), "$.series.id");
        assertThat(r.getResponse().getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"serie-" + seriesId + ".ics\"");
        String body = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body.split("BEGIN:VEVENT", -1)).hasSize(7);   // 6 VEVENT
        assertThat(body.split("BEGIN:VCALENDAR", -1)).hasSize(2);
        assertThat(api.get(outsider, "/api/tenant/events/" + first + ".ics?scope=ALL")).hasStatus(404);
        // Sin scope (o THIS) sigue siendo solo esa ocurrencia.
        assertThat(api.get(student, "/api/tenant/events/" + first + ".ics").getResponse().getContentAsString(StandardCharsets.UTF_8).split("BEGIN:VEVENT", -1)).hasSize(2);
        assertThat(api.get(student, "/api/tenant/events/" + first + ".ics?scope=SOME")).hasStatus(422);
    }

    @Test
    void seriesIcsOfASingleEventIsJustThatEvent() throws Exception {
        String id = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", SINGLE), "$.id");
        var r = api.get(student, "/api/tenant/events/" + id + ".ics?scope=ALL");
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"evento-" + id + ".ics\"");
        assertThat(r.getResponse().getContentAsString(StandardCharsets.UTF_8).split("BEGIN:VEVENT", -1)).hasSize(2);
    }

    private EventStore.Row row(String id) {
        return TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> eventStore.find(UUID.fromString(id)).orElseThrow()));
    }
    private void remind(String id) {
        TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> eventStore.markReminded(UUID.fromString(id), Instant.parse("2026-10-15T12:00:00Z"))));
    }
    private static List<String> idStartSequence(List<Map<String, Object>> events) {
        return events.stream().map(e -> e.get("id") + " " + e.get("startsAt") + " " + e.get("sequence")).toList();
    }

    @Test
    void editingAllFromAnOccurrenceMovedInTimeKeepsTheOtherTimesAndReattachesIt() {
        createWeekly();
        String twelfth = idAt("2026-11-12T15:00:00Z");
        assertThat(api.patch(teacher, "/api/tenant/events/" + twelfth, "{\"startsAt\":\"2026-11-12T17:00:00Z\"}")).hasStatusOk();   // solo esta, 2 h más tarde
        String seventeenth = idAt("2026-11-17T15:00:00Z");
        String nineteenth = idAt("2026-11-19T15:00:00Z");
        remind(seventeenth);
        remind(nineteenth);
        var before = occurrences();
        assertThat(api.patch(teacher, "/api/tenant/events/" + twelfth + "?scope=ALL", "{\"locationUrl\":\"https://zoom.us/j/999\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.detached").isEqualTo(false);
        var after = occurrences();
        // Solo cambió el enlace: ninguna ocurrencia se mueve a la hora de la editada; todas reciben el enlace y conservan su id.
        assertThat(after).extracting(e -> e.get("id") + " " + e.get("startsAt") + " " + e.get("locationUrl")).containsExactly(
                before.get(0).get("id") + " 2026-11-03T15:00:00Z https://zoom.us/j/999",
                before.get(1).get("id") + " 2026-11-05T15:00:00Z https://zoom.us/j/999",
                before.get(2).get("id") + " 2026-11-10T15:00:00Z https://zoom.us/j/999",
                twelfth + " 2026-11-12T17:00:00Z https://zoom.us/j/999",
                seventeenth + " 2026-11-17T15:00:00Z https://zoom.us/j/999",
                nineteenth + " 2026-11-19T15:00:00Z https://zoom.us/j/999");
        // El enlace es un cambio visible (sequence sube una sola vez); como ninguna se movió, ningún recordatorio se desarma.
        for (int i : new int[] {0, 1, 2, 4, 5}) assertThat(after.get(i).get("sequence")).isEqualTo((Integer) before.get(i).get("sequence") + 1);
        assertThat(row(seventeenth).reminderSentAt()).isNotNull();
        assertThat(row(nineteenth).reminderSentAt()).isNotNull();
        assertThat(row(twelfth).detached()).isFalse();
    }

    @Test
    void editingAllFromAnOccurrenceMovedToAnotherDayDoesNotRegenerate() {
        createWeekly();
        String twelfth = idAt("2026-11-12T15:00:00Z");
        assertThat(api.patch(teacher, "/api/tenant/events/" + twelfth, "{\"startsAt\":\"2026-11-13T15:00:00Z\"}")).hasStatusOk();   // solo esta, al viernes
        var before = occurrences();
        assertThat(api.patch(teacher, "/api/tenant/events/" + twelfth + "?scope=ALL", "{\"title\":\"Algebra\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.detached").isEqualTo(false);
        var after = occurrences();
        // Mismos ids, días, horas y sequence (el título no es un cambio visible); solo cambia el título.
        assertThat(idStartSequence(after)).containsExactlyElementsOf(idStartSequence(before));
        assertThat(after).extracting(e -> e.get("title")).containsOnly("Algebra");
    }

    @Test
    void editingAllFromAnOccurrenceInAnotherZoneComparesWithTheSeriesZone() {
        createWeekly();
        String twelfth = idAt("2026-11-12T15:00:00Z");
        // Solo esta pasa a Bogotá (mismo instante y día); después, «Todos» sin zona en el PATCH no es un cambio de zona de la serie.
        assertThat(api.patch(teacher, "/api/tenant/events/" + twelfth, "{\"timezone\":\"America/Bogota\"}")).hasStatusOk();
        var before = occurrences();
        assertThat(api.patch(teacher, "/api/tenant/events/" + twelfth + "?scope=ALL", "{\"title\":\"Algebra\"}")).hasStatusOk();
        var after = occurrences();
        assertThat(idStartSequence(after)).containsExactlyElementsOf(idStartSequence(before));
        assertThat(after).filteredOn(e -> !twelfth.equals(e.get("id"))).extracting(e -> e.get("timezone")).containsOnly("America/Guayaquil");
    }

    @Test
    void movingTheDayOfADailySeriesBackwardsKeepsThePlannedTotal() {
        String daily = WEEKLY.replace("\"freq\":\"WEEKLY\",\"interval\":1,\"weekdays\":[\"TU\",\"TH\"]", "\"freq\":\"DAILY\",\"interval\":1");
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", daily)).hasStatus(201);   // del 3 al 8 de noviembre
        String first = idAt("2026-11-03T15:00:00Z");
        String third = idAt("2026-11-05T15:00:00Z");
        var moved = api.patch(teacher, "/api/tenant/events/" + third + "?scope=ALL", "{\"startsAt\":\"2026-11-04T15:00:00Z\"}");
        assertThat(moved).hasStatusOk();
        assertThat(TenantApi.<Integer>json(moved, "$.series.count")).isEqualTo(5);
        assertThat(TenantApi.<String>json(moved, "$.series.startDate")).isEqualTo("2026-11-04");
        // La 1ª (anterior al ancla nuevo) se queda; desde el 4 se generan las 5 que faltan: siguen siendo 6 en total.
        assertThat(occurrences()).extracting(e -> e.get("startsAt")).containsExactly("2026-11-03T15:00:00Z", "2026-11-04T15:00:00Z",
                "2026-11-05T15:00:00Z", "2026-11-06T15:00:00Z", "2026-11-07T15:00:00Z", "2026-11-08T15:00:00Z");
        assertThat(idAt("2026-11-03T15:00:00Z")).isEqualTo(first);
        assertThat(idAt("2026-11-04T15:00:00Z")).isEqualTo(third);
    }

    @Test
    void regeneratingFromALaterOccurrenceKeepsTheEarlierOnes() {
        createWeekly();   // el reloj (15 de octubre) va antes de todas
        var before = occurrences();
        String fourth = idAt("2026-11-12T15:00:00Z");
        assertThat(api.patch(teacher, "/api/tenant/events/" + fourth + "?scope=ALL",
                "{\"recurrence\":{\"freq\":\"WEEKLY\",\"interval\":1,\"weekdays\":[\"TH\",\"FR\"],\"count\":4}}")).hasStatusOk()
                .bodyJson().extractingPath("$.series.startDate").isEqualTo("2026-11-12");
        var after = occurrences();
        // Las tres primeras (3, 5 y 10) no cambian; desde la 4ª (jueves 12) rige la regla nueva: 12, 13, 19 y 20.
        assertThat(idStartSequence(after.subList(0, 3))).isEqualTo(idStartSequence(before.subList(0, 3)));
        assertThat(after).extracting(e -> e.get("startsAt")).containsExactly("2026-11-03T15:00:00Z", "2026-11-05T15:00:00Z", "2026-11-10T15:00:00Z",
                "2026-11-12T15:00:00Z", "2026-11-13T15:00:00Z", "2026-11-19T15:00:00Z", "2026-11-20T15:00:00Z");
        assertThat(after.get(3).get("id")).isEqualTo(fourth);
    }

    private void enrol(UUID userId, String roleCode) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, roleCode))).hasStatus(201);
    }
}
