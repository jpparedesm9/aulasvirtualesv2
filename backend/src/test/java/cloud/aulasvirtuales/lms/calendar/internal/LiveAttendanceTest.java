package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.LiveAttendance;
import cloud.aulasvirtuales.lms.calendar.LiveAttendance.Attendance;
import cloud.aulasvirtuales.lms.enrollment.Cohorts;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeRealtimeKit;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.sql.DataSource;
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

/**
 * Asistencia a sesiones en vivo para el certificado (spec frente C §4.2): cuentan las sesiones del curso que llegaron a iniciarse
 * ({@code meeting_held_at}) cuya audiencia incluye a la persona, y la entrada queda ligada al evento aunque la reunión se olvide.
 */
class LiveAttendanceTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired DataSource dataSource;
    @Autowired PlatformSettings settings;
    @Autowired LiveAttendance liveAttendance;
    @Autowired RecordingService recordings;
    @Autowired EventStore events;
    @Autowired Enrollments enrollments;
    @MockitoBean CalendarClock clock;
    @MockitoSpyBean Cohorts cohorts;
    @MockitoSpyBean CourseGroups courseGroups;
    final FakeRealtimeKit rtk = FakeRealtimeKit.get();
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, courseId, groupA, groupB, cohort;
    UUID rootId, studentA, studentB;

    // 15:00 a 16:00 UTC: la ventana de entrada es 14:45 a 18:00.
    static final String MEETING = """
            {"title":"%s","description":"","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","meetingProvider":"REALTIMEKIT"%s}""";
    static final String EXTERNAL = """
            {"title":"Sin reunión","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"}""";
    static final Instant BEFORE = Instant.parse("2026-11-02T15:00:00Z");
    static final Instant STARTED = Instant.parse("2026-11-03T15:02:00Z");
    static final Instant ENDED = Instant.parse("2026-11-03T16:00:00Z");
    static final Instant RESTARTED = Instant.parse("2026-11-03T16:10:00Z");

    @BeforeEach
    void seed() {
        rtk.reset();
        when(clock.now()).thenReturn(BEFORE);
        rootId = BunnyTestSettings.rootId(dataSource);
        configureRealtimeKit();
        t = fixtures.provision("liveatt");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"LIVE1\",\"fullName\":\"En vivo 1\"}"), "$.id");
        groupA = TenantApi.json(api.post(admin, course() + "/groups", "{\"name\":\"A\"}"), "$.id");
        groupB = TenantApi.json(api.post(admin, course() + "/groups", "{\"name\":\"B\"}"), "$.id");
        studentA = student("alumnaa", groupA);
        studentB = student("alumnob", groupB);
        cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"Turno noche\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(studentB))).hasStatusOk();
        superuser(j -> j.update("INSERT INTO tenant_quota(tenant_id, meetings_enabled) VALUES (?, true) "
                + "ON CONFLICT (tenant_id) DO UPDATE SET meetings_enabled = true", t.tenantId()));
    }

    @AfterEach
    void cleanUp() {
        for (String k : SettingKeys.REALTIMEKIT) settings.clear(rootId, k);
        if (t != null) superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
    }

    @Test
    void onlyHeldSessionsCount() {
        UUID held = meetingEvent("Celebrada", "");
        UUID neverStarted = meetingEvent("Nunca iniciada", "");
        UUID external = create(EXTERNAL);
        start(held, STARTED);
        as(() -> events.setMeeting(neverStarted, UUID.randomUUID()));
        assertThat(meetingIdOf(external)).isNull();

        Attendance a = attendance(studentA).get(studentA);
        assertThat(a.held()).isEqualTo(1);
        assertThat(a.attended()).isZero();
        assertThat(a.percent()).isZero();
    }

    @Test
    void joinIsTiedToTheEvent() {
        UUID eventId = meetingEvent("Clase", "");
        when(clock.now()).thenReturn(STARTED);
        String token = api.login("alumnaa", "ClaveUser123");
        assertThat(api.post(token, "/api/tenant/events/" + eventId + "/meeting/join", "")).hasStatusOk();   // MeetingService.join
        UUID meetingId = meetingIdOf(eventId);
        assertThat(meetingId).isNotNull();
        recordings.onMeetingStarted(meetingId);
        when(clock.now()).thenReturn(ENDED);
        recordings.onMeetingEnded(meetingId);
        assertThat(as(() -> events.clearMeeting(eventId))).isTrue();
        assertThat(meetingIdOf(eventId)).isNull();

        Map<UUID, Attendance> out = attendance(studentA, studentB);
        assertThat(out.get(studentA)).isEqualTo(new Attendance(1, 1));
        assertThat(out.get(studentA).percent()).isEqualTo(100);
        assertThat(out.get(studentB)).isEqualTo(new Attendance(1, 0));
    }

    @Test
    void joinsWithoutEventDoNotCount() {
        UUID eventId = meetingEvent("Clase", "");
        UUID meetingId = start(eventId, STARTED);
        // entrada anterior a este frente: sin event_id (spec §4.2: solo desde el despliegue)
        superuser(j -> j.update("INSERT INTO event_meeting_join (tenant_id, meeting_id, user_id) VALUES (?, ?, ?)",
                t.tenantId(), meetingId, studentA));

        assertThat(attendance(studentA).get(studentA)).isEqualTo(new Attendance(1, 0));
    }

    @Test
    void audienceByGroupAndCohort() {
        start(meetingEvent("Paralelo B", audience(null, groupB)), STARTED);
        Map<UUID, Attendance> byGroup = attendance(studentA, studentB);
        assertThat(byGroup.get(studentA).held()).isZero();
        assertThat(byGroup.get(studentA).percent()).isNull();
        assertThat(byGroup.get(studentB).held()).isEqualTo(1);

        start(meetingEvent("Cohorte", audience(cohort, null)), STARTED);
        Map<UUID, Attendance> both = attendance(studentA, studentB);
        assertThat(both.get(studentA).held()).isZero();
        assertThat(both.get(studentB).held()).isEqualTo(2);
    }

    @Test
    void endedOrSuspendedEnrolmentsStillCount() {
        UUID wide = meetingEvent("Todo el curso", "");
        UUID forB = meetingEvent("Paralelo B", audience(null, groupB));
        when(clock.now()).thenReturn(STARTED);
        assertThat(api.post(api.login("alumnob", "ClaveUser123"), "/api/tenant/events/" + wide + "/meeting/join", "")).hasStatusOk();
        UUID wideMeeting = meetingIdOf(wide);
        recordings.onMeetingStarted(wideMeeting);
        start(forB, STARTED);
        // B: en el paralelo B y con la matrícula suspendida después de entrar; C: matrícula cuya ventana ya terminó (sin paralelo)
        assertThat(api.patch(admin, course() + "/enrollments/" + enrolmentIdOf(studentB), "{\"suspended\":true}")).hasStatusOk();
        UUID studentC = UUID.fromString(api.createUser(admin, "alumnoc"));
        assertThat(api.post(admin, course() + "/enrollments", ("{\"userIds\":[\"%s\"],\"roleCode\":\"student\","
                + "\"startsAt\":\"2025-09-01T00:00:00Z\",\"endsAt\":\"2026-01-01T00:00:00Z\"}").formatted(studentC))).hasStatus(201);
        superuser(j -> j.update("INSERT INTO event_meeting_join (tenant_id, event_id, meeting_id, user_id) VALUES (?, ?, ?, ?)",
                t.tenantId(), wide, wideMeeting, studentC));
        UUID course = UUID.fromString(courseId);
        assertThat(as(() -> enrollments.isEnrolled(studentB, course))).isFalse();
        assertThat(as(() -> enrollments.isEnrolled(studentC, course))).isFalse();

        Map<UUID, Attendance> out = attendance(studentA, studentB, studentC);
        assertThat(out.get(studentA)).isEqualTo(new Attendance(1, 0));
        assertThat(out.get(studentB)).isEqualTo(new Attendance(2, 1));
        assertThat(out.get(studentC)).isEqualTo(new Attendance(1, 1));
        assertThat(out.get(studentC).reaches(80)).isTrue();
        assertThat(out.get(studentB).reaches(80)).isFalse();
    }

    @Test
    void membershipsAreReadInBatch() {
        start(meetingEvent("Paralelo B", audience(null, groupB)), STARTED);
        start(meetingEvent("Cohorte", audience(cohort, null)), STARTED);
        start(meetingEvent("Todo el curso", ""), STARTED);
        clearInvocations(cohorts, courseGroups);

        Map<UUID, Attendance> out = attendance(studentA, studentB, UUID.randomUUID());
        assertThat(out.get(studentA).held()).isEqualTo(1);
        assertThat(out.get(studentB).held()).isEqualTo(3);
        verify(cohorts, times(1)).cohortIdsByUser(any());
        verify(courseGroups, times(1)).groupsByUser(any(), any());
        verify(cohorts, never()).cohortIdsOf(any());
        verify(courseGroups, never()).seesGroup(any(), any(), any());
    }

    @Test
    void heldAtIsKeptAfterEnd() {
        UUID eventId = meetingEvent("Clase", "");
        UUID meetingId = start(eventId, STARTED);
        assertThat(heldAt(eventId)).isEqualTo(STARTED);
        when(clock.now()).thenReturn(ENDED);
        recordings.onMeetingEnded(meetingId);
        assertThat(heldAt(eventId)).isEqualTo(STARTED);
        assertThat(as(() -> events.find(eventId)).orElseThrow().meetingLiveSince()).isNull();
        when(clock.now()).thenReturn(RESTARTED);
        recordings.onMeetingStarted(meetingId);
        assertThat(heldAt(eventId)).isEqualTo(STARTED);
        assertThat(as(() -> events.find(eventId)).orElseThrow().meetingLiveSince()).isEqualTo(RESTARTED);
    }

    @Test
    void everyRequestedUserIsInTheResult() {
        UUID stranger = UUID.randomUUID();
        Map<UUID, Attendance> out = attendance(studentA, stranger);
        assertThat(out).containsOnlyKeys(studentA, stranger);
        assertThat(out.get(stranger)).isEqualTo(new Attendance(0, 0));
        assertThat(as(() -> liveAttendance.attendance(UUID.fromString(courseId), List.of()))).isEmpty();
    }

    @Test
    void reachesRules() {
        assertThat(new Attendance(0, 0).reaches(80)).isTrue();
        assertThat(new Attendance(5, 4).reaches(80)).isTrue();
        assertThat(new Attendance(5, 3).reaches(80)).isFalse();
        assertThat(new Attendance(5, 0).reaches(null)).isTrue();
        assertThat(new Attendance(0, 0).percent()).isNull();
        assertThat(new Attendance(3, 2).percent()).isEqualTo(66);
    }

    // --- apoyo ---

    private String course() { return "/api/tenant/courses/" + courseId; }

    private UUID student(String login, String group) {
        UUID id = UUID.fromString(api.createUser(admin, login));
        assertThat(api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(id))).hasStatus(201);
        assertThat(api.post(admin, course() + "/groups/" + group + "/members", "{\"userIds\":[\"%s\"]}".formatted(id))).hasStatusOk();
        return id;
    }

    private static String audience(String cohortId, String groupId) {
        return ",\"audience\":{\"cohortId\":%s,\"groupId\":%s}".formatted(cohortId == null ? "null" : "\"" + cohortId + "\"",
                groupId == null ? "null" : "\"" + groupId + "\"");
    }

    private UUID meetingEvent(String title, String audience) { return create(MEETING.formatted(title, audience)); }

    private UUID create(String body) {
        var r = api.post(admin, course() + "/events", body);
        assertThat(r).hasStatus(201);
        return UUID.fromString(TenantApi.json(r, "$.id"));
    }

    /** Da una reunión al evento y llega el aviso de inicio de RealtimeKit a la hora dada. Devuelve el id de la reunión. */
    private UUID start(UUID eventId, Instant at) {
        UUID meetingId = UUID.randomUUID();
        assertThat(as(() -> events.setMeeting(eventId, meetingId))).isTrue();
        when(clock.now()).thenReturn(at);
        recordings.onMeetingStarted(meetingId);
        return meetingId;
    }

    private Map<UUID, Attendance> attendance(UUID... users) {
        return as(() -> liveAttendance.attendance(UUID.fromString(courseId), List.of(users)));
    }

    private <T> T as(java.util.function.Supplier<T> action) { return TenantContext.runAs(t.tenantId(), action); }

    private UUID meetingIdOf(UUID eventId) { return query(j -> j.queryForObject("SELECT meeting_id FROM event WHERE id = ?", UUID.class, eventId)); }

    private UUID enrolmentIdOf(UUID userId) {
        return query(j -> j.queryForObject("SELECT id FROM enrollment WHERE user_id = ? AND course_id = ?", UUID.class, userId,
                UUID.fromString(courseId)));
    }

    private Instant heldAt(UUID eventId) {
        Timestamp ts = query(j -> j.queryForObject("SELECT meeting_held_at FROM event WHERE id = ?", Timestamp.class, eventId));
        return ts == null ? null : ts.toInstant();
    }

    private void configureRealtimeKit() {
        settings.update(rootId, Map.of(
                SettingKeys.REALTIMEKIT_ACCOUNT_ID, "0123456789abcdef0123456789abcdef",
                SettingKeys.REALTIMEKIT_APP_ID, "11111111-2222-3333-4444-555555555555",
                SettingKeys.REALTIMEKIT_API_TOKEN, "cf-api-token-AAAAAAAA",
                SettingKeys.REALTIMEKIT_INBOX_BUCKET, "inbox-bucket",
                SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY, "inbox-access-key",
                SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY, "inbox-secret-key",
                SettingKeys.REALTIMEKIT_PRESET_HOST, "preset_docente",
                SettingKeys.REALTIMEKIT_PRESET_PARTICIPANT, "preset_alumno"));
    }

    private <T> T query(Function<JdbcTemplate, T> work) {
        Object[] out = new Object[1];
        superuser(j -> out[0] = work.apply(j));
        @SuppressWarnings("unchecked") T v = (T) out[0];
        return v;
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
}
