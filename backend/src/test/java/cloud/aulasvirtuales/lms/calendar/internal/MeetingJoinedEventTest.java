package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.MeetingJoined;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeRealtimeKit;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Cada entrada a la reunión de un evento de curso publica {@link MeetingJoined}; la de un evento de institución, no. */
@RecordApplicationEvents
class MeetingJoinedEventTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired DataSource dataSource;
    @Autowired PlatformSettings settings;
    @Autowired ApplicationEvents events;
    @MockitoBean CalendarClock clock;
    final FakeRealtimeKit rtk = FakeRealtimeKit.get();
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, courseId;
    UUID rootId, teacherId, studentId;

    static final String MEETING = """
            {"title":"Clase en vivo","description":"","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","meetingProvider":"REALTIMEKIT"}""";

    @BeforeEach
    void seed() {
        rtk.reset();
        when(clock.now()).thenReturn(Instant.parse("2026-11-02T15:00:00Z"));
        rootId = BunnyTestSettings.rootId(dataSource);
        settings.update(rootId, Map.of(
                SettingKeys.REALTIMEKIT_ACCOUNT_ID, "0123456789abcdef0123456789abcdef",
                SettingKeys.REALTIMEKIT_APP_ID, "11111111-2222-3333-4444-555555555555",
                SettingKeys.REALTIMEKIT_API_TOKEN, "cf-api-token-AAAAAAAA",
                SettingKeys.REALTIMEKIT_INBOX_BUCKET, "inbox-bucket",
                SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY, "inbox-access-key",
                SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY, "inbox-secret-key",
                SettingKeys.REALTIMEKIT_PRESET_HOST, "preset_docente",
                SettingKeys.REALTIMEKIT_PRESET_PARTICIPANT, "preset_alumno"));
        t = fixtures.provision("mjoined");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MJE1\",\"fullName\":\"Evento de entrada\"}"), "$.id");
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        superuser(j -> j.update("INSERT INTO tenant_quota(tenant_id, meetings_enabled) VALUES (?, true) "
                + "ON CONFLICT (tenant_id) DO UPDATE SET meetings_enabled = true", t.tenantId()));
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T15:05:00Z"));
        events.clear();
    }

    @AfterEach
    void cleanUp() {
        for (String k : SettingKeys.REALTIMEKIT) settings.clear(rootId, k);
        if (t == null) return;
        superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
    }

    private void enrol(UUID userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    private void superuser(Consumer<JdbcTemplate> work) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try {
            work.accept(new JdbcTemplate(ds));
        } finally {
            ds.destroy();
        }
    }

    private void join(String token, String eventId) {
        assertThat(api.post(token, "/api/tenant/events/" + eventId + "/meeting/join", "")).hasStatusOk();
    }

    @Test
    void everyJoinToACourseEventPublishesWithTheCourse() {
        String eventId = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", MEETING), "$.id");
        events.clear();
        UUID event = UUID.fromString(eventId), course = UUID.fromString(courseId);

        join(student, eventId);
        join(teacher, eventId);
        join(student, eventId);   // volver a entrar es otra entrada

        assertThat(events.stream(MeetingJoined.class)).containsExactly(
                new MeetingJoined(event, course, studentId),
                new MeetingJoined(event, course, teacherId),
                new MeetingJoined(event, course, studentId));
    }

    @Test
    void institutionEventWithoutCourseDoesNotPublish() {
        String eventId = TenantApi.json(api.post(admin, "/api/tenant/events", MEETING), "$.id");
        events.clear();

        join(student, eventId);
        join(admin, eventId);

        assertThat(events.stream(MeetingJoined.class)).isEmpty();
        assertThat(rtk.participants()).hasSize(2);
    }

    @Test
    void failedJoinDoesNotPublish() {
        String eventId = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", MEETING), "$.id");
        events.clear();
        rtk.failNextWith(500);

        assertThat(api.post(student, "/api/tenant/events/" + eventId + "/meeting/join", "")).hasStatus(502);

        assertThat(events.stream(MeetingJoined.class)).isEmpty();
    }
}
