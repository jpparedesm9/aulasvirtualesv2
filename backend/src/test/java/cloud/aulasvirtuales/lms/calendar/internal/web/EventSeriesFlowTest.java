package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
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

@Import(EventSeriesFlowTest.MemoryStorage.class)
class EventSeriesFlowTest extends AbstractIntegrationTest {
    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    // Reloj fijo: las fechas de las pruebas no caducan con el paso del tiempo real.
    @MockitoBean CalendarClock clock;
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, courseId;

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
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
    }

    @Test
    void teacherCreatesWeeklySeriesAndStudentSeesEveryOccurrence() {
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/events", WEEKLY);
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<String>json(r, "$.startsAt")).isEqualTo("2026-11-03T15:00:00Z");
        assertThat(TenantApi.<String>json(r, "$.series.freq")).isEqualTo("WEEKLY");
        assertThat(TenantApi.<List<String>>json(r, "$.series.weekdays")).containsExactly("TU", "TH");
        assertThat(TenantApi.<Integer>json(r, "$.series.count")).isEqualTo(6);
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

    private void enrol(UUID userId, String roleCode) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, roleCode))).hasStatus(201);
    }
}
