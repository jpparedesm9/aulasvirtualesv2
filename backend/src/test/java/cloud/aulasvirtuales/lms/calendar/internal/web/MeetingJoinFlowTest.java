package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.calendar.internal.MeetingService.MeetingJoin;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeNexora;
import cloud.aulasvirtuales.lms.support.FakeRealtimeKit;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Entrada a la reunión de un evento: presets por rol, ventana, creación única de la reunión, token con vencimiento y sin rastro en logs. */
class MeetingJoinFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired DataSource dataSource;
    @Autowired PlatformSettings settings;
    @MockitoBean CalendarClock clock;
    final FakeRealtimeKit rtk = FakeRealtimeKit.get();
    final FakeNexora nexora = FakeNexora.get();
    TestFixtures.ProvisionedTenant t; TenantApi api; String teacher, student, outsider, courseId, eventId;
    UUID rootId, teacherId, studentId;

    // 15:00 a 16:00 UTC: la ventana de entrada es 14:45 a 18:00.
    static final String MEETING = """
            {"title":"Clase en vivo","description":"","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","meetingProvider":"REALTIMEKIT"}""";
    static final Instant IN_WINDOW = Instant.parse("2026-11-03T15:05:00Z");
    static final String CLOSES = "2026-11-03T18:00:00Z";

    @BeforeEach
    void seed() {
        rtk.reset();
        nexora.reset();
        when(clock.now()).thenReturn(Instant.parse("2026-11-02T15:00:00Z"));
        rootId = BunnyTestSettings.rootId(dataSource);
        configureRealtimeKit();
        t = fixtures.provision("join");
        api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"JOIN1\",\"fullName\":\"Entrada 1\"}"), "$.id");
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        api.createUser(admin, "ajena");
        enrol(admin, teacherId, "teacher");
        enrol(admin, studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        outsider = api.login("ajena", "ClaveUser123");
        superuser(j -> j.update("INSERT INTO tenant_quota(tenant_id, meetings_enabled) VALUES (?, true) "
                + "ON CONFLICT (tenant_id) DO UPDATE SET meetings_enabled = true", t.tenantId()));
        eventId = TenantApi.json(api.post(teacher, events(), MEETING), "$.id");
        when(clock.now()).thenReturn(IN_WINDOW);
    }

    @AfterEach
    void cleanUp() {
        for (String k : SettingKeys.REALTIMEKIT) settings.clear(rootId, k);
        for (String k : SettingKeys.NEXORA) settings.clear(rootId, k);
        if (t == null) return;
        superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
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

    private void enrol(String admin, UUID userId, String role) {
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

    private String events() { return "/api/tenant/courses/" + courseId + "/events"; }

    private MvcTestResult join(String token) { return api.post(token, "/api/tenant/events/" + eventId + "/meeting/join", ""); }

    private UUID meetingId() {
        UUID[] out = new UUID[1];
        superuser(j -> out[0] = j.queryForObject("SELECT meeting_id FROM event WHERE id = ?", UUID.class, UUID.fromString(eventId)));
        return out[0];
    }

    @Test
    void hostGetsHostPresetAndParticipantGetsParticipantPreset() {
        var host = join(teacher);
        assertThat(host).hasStatusOk();
        assertThat(TenantApi.<String>json(host, "$.role")).isEqualTo("HOST");
        assertThat(TenantApi.<String>json(host, "$.title")).isEqualTo("Clase en vivo");
        assertThat(TenantApi.<String>json(host, "$.token")).isNotBlank();
        assertThat(host.getResponse().getHeader("Cache-Control")).contains("no-store");
        var guest = join(student);
        assertThat(guest).hasStatusOk();
        assertThat(TenantApi.<String>json(guest, "$.role")).isEqualTo("PARTICIPANT");
        List<FakeRealtimeKit.Participant> ps = rtk.participants();
        assertThat(ps).hasSize(2);
        assertThat(ps.get(0).body().path("preset_name").asString("")).isEqualTo("preset_docente");
        assertThat(ps.get(1).body().path("preset_name").asString("")).isEqualTo("preset_alumno");
        assertThat(ps.get(1).body().path("name").asString("")).isNotBlank();
        assertThat(ps.get(0).meetingId()).isEqualTo(ps.get(1).meetingId()).isEqualTo(meetingId());
        assertThat(rtk.meetingsCreated()).isEqualTo(1);
    }

    @Test
    void joinOutsideWindowIs409WithOpensAt() {
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T14:00:00Z"));
        var early = join(student);
        assertThat(early).hasStatus(409);
        assertThat(TenantApi.<String>json(early, "$.code")).isEqualTo("MEETING_CLOSED");
        assertThat(TenantApi.<String>json(early, "$.opensAt")).isEqualTo("2026-11-03T14:45:00Z");
        assertThat(TenantApi.<String>json(early, "$.closesAt")).isEqualTo(CLOSES);
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T18:00:01Z"));
        assertThat(join(teacher)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETING_CLOSED");
        assertThat(rtk.meetingsCreated()).isZero();
        assertThat(meetingId()).isNull();
        // los bordes de la ventana entran
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T14:45:00Z"));
        assertThat(join(student)).hasStatusOk();
    }

    @Test
    void meetingIsCreatedOnce() throws Exception {
        rtk.setCreateMeetingDelayMillis(300);   // la creación dura lo bastante como para que las demás entradas coincidan con ella
        int callers = 4;
        List<MvcTestResult> results = joinConcurrently(callers, null);
        for (MvcTestResult r : results) assertThat(r).hasStatusOk();
        assertThat(rtk.meetingsCreated()).isEqualTo(1);
        assertThat(rtk.participants()).hasSize(callers);
        assertThat(rtk.participants()).extracting(FakeRealtimeKit.Participant::meetingId).containsOnly(meetingId());
    }

    /**
     * Regresión de inanición del pool: con más entradas simultáneas que conexiones, quien espera a que otro cree la reunión no retiene
     * ninguna, así que una petición ajena sigue atendiéndose al instante mientras la reunión se crea.
     */
    @Test
    void waitersDoNotHoldPooledConnections() throws Exception {
        int poolSize = dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize();
        int callers = poolSize + 2;
        String range = "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z";
        assertThat(api.get(student, range)).hasStatusOk();   // calienta: la primera petición paga inicializaciones
        rtk.setCreateMeetingDelayMillis(2000);
        long[] elapsed = new long[1];
        List<MvcTestResult> results = joinConcurrently(callers, () -> {
            sleepQuietly(600);   // el creador ya está dentro de la llamada REST y los demás esperando
            long start = System.nanoTime();
            assertThat(api.get(student, range)).hasStatusOk();
            elapsed[0] = (System.nanoTime() - start) / 1_000_000;
        });
        for (MvcTestResult r : results) assertThat(r).hasStatusOk();
        assertThat(elapsed[0]).as("petición ajena durante la creación (ms), pool de %d", poolSize).isLessThan(800);
        assertThat(rtk.meetingsCreated()).isEqualTo(1);
        assertThat(rtk.participants()).hasSize(callers);
        assertThat(rtk.participants()).extracting(FakeRealtimeKit.Participant::meetingId).containsOnly(meetingId());
    }

    /** Lanza {@code callers} entradas a la vez (docente y alumna alternados) y, si hay {@code during}, lo ejecuta mientras corren. */
    private List<MvcTestResult> joinConcurrently(int callers, ThrowingRunnable during) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<MvcTestResult>> futures = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                String who = i % 2 == 0 ? teacher : student;
                futures.add(pool.submit(() -> {
                    go.await();
                    return join(who);
                }));
            }
            go.countDown();
            if (during != null) during.run();
            List<MvcTestResult> results = new ArrayList<>();
            for (Future<MvcTestResult> f : futures) results.add(f.get());
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable { void run() throws Exception; }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void studentJoinsInstitutionWideEventAsParticipant() {
        String admin = api.login(t.adminEmail(), t.adminPassword());
        var created = api.post(admin, "/api/tenant/events", MEETING);
        assertThat(created).hasStatus(201);
        String wide = TenantApi.json(created, "$.id");
        var guest = api.post(student, "/api/tenant/events/" + wide + "/meeting/join", "");
        assertThat(guest).hasStatusOk();
        assertThat(TenantApi.<String>json(guest, "$.role")).isEqualTo("PARTICIPANT");
        assertThat(api.post(outsider, "/api/tenant/events/" + wide + "/meeting/join", "")).hasStatusOk();
        var host = api.post(admin, "/api/tenant/events/" + wide + "/meeting/join", "");
        assertThat(host).hasStatusOk();
        assertThat(TenantApi.<String>json(host, "$.role")).isEqualTo("HOST");
        assertThat(rtk.meetingsCreated()).isEqualTo(1);
    }

    @Test
    void tokenExpiresAtWindowEnd() {
        var r = join(student);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.expiresAt")).isEqualTo(CLOSES);
        assertThat(rtk.participants().getFirst().body().path("token").path("expires_on").asString("")).isEqualTo(CLOSES);
    }

    @Test
    void meetingIsCreatedWithTheRemainingWindowAndTenantStoragePath() {
        assertThat(join(teacher)).hasStatusOk();
        var rec = rtk.lastCreateMeeting().path("recording_config");
        assertThat(rec.path("max_seconds").asInt()).isEqualTo(10_500);   // 15:05 a 18:00
        assertThat(rec.path("file_name_prefix").asString("")).isEqualTo(eventId.replace("-", "") + "_");
        assertThat(rec.path("storage_config").path("path").asString("")).isEqualTo(t.tenantId() + "/" + eventId);
        assertThat(rtk.lastCreateMeeting().path("title").asString("")).isEqualTo("Clase en vivo");
    }

    @Test
    void maxSecondsHasAFloorOfOneMinute() {
        when(clock.now()).thenReturn(Instant.parse(CLOSES));
        assertThat(join(teacher)).hasStatusOk();
        assertThat(rtk.lastCreateMeeting().path("recording_config").path("max_seconds").asInt()).isEqualTo(60);
    }

    @Test
    void joinWithoutProviderIs409() {
        String plain = TenantApi.json(api.post(teacher, events(),
                MEETING.replace(",\"meetingProvider\":\"REALTIMEKIT\"", ",\"locationUrl\":\"https://zoom.us/j/1\"")), "$.id");
        var r = api.post(student, "/api/tenant/events/" + plain + "/meeting/join", "");
        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("MEETING_NOT_AVAILABLE");
        assertThat(rtk.requests()).isEmpty();
    }

    @Test
    void outsiderGets404() {
        assertThat(join(outsider)).hasStatus(404);
        assertThat(api.post(student, "/api/tenant/events/" + UUID.randomUUID() + "/meeting/join", "")).hasStatus(404);
        assertThat(rtk.requests()).isEmpty();
    }

    @Test
    void disabledSwitchIs409() {
        superuser(j -> j.update("UPDATE tenant_quota SET meetings_enabled = false WHERE tenant_id = ?", t.tenantId()));
        assertThat(join(student)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_ENABLED");
        assertThat(rtk.requests()).isEmpty();
    }

    @Test
    void notConfiguredIs409() {
        for (String k : SettingKeys.REALTIMEKIT) settings.clear(rootId, k);
        assertThat(join(student)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        assertThat(rtk.requests()).isEmpty();
    }

    @Test
    void providerErrorIs502AndLeavesNoMeetingId() {
        rtk.failNextWith(500);
        var r = join(teacher);
        assertThat(r).hasStatus(502);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("MEETING_PROVIDER_ERROR");
        assertThat(TenantApi.body(r)).doesNotContain("secret");
        assertThat(meetingId()).isNull();
        // y la siguiente entrada sí crea la reunión
        assertThat(join(teacher)).hasStatusOk();
        assertThat(meetingId()).isNotNull();
        assertThat(rtk.meetingsCreated()).isEqualTo(1);
    }

    @Test
    void failureAddingTheParticipantKeepsTheCreatedMeeting() {
        assertThat(join(teacher)).hasStatusOk();
        UUID created = meetingId();
        rtk.failNextWith(500);
        assertThat(join(student)).hasStatus(502).bodyJson().extractingPath("$.code").isEqualTo("MEETING_PROVIDER_ERROR");
        assertThat(meetingId()).isEqualTo(created);
        assertThat(rtk.meetingsCreated()).isEqualTo(1);
    }

    @Test
    void tokenIsNeverLogged() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level before = root.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        root.setLevel(Level.DEBUG);
        String token;
        try {
            var r = join(teacher);
            assertThat(r).hasStatusOk();
            token = TenantApi.json(r, "$.token");
            // un 502 también pasa por el logging de errores
            rtk.failNextWith(500);
            assertThat(join(student)).hasStatus(502);
        } finally {
            root.detachAppender(appender);
            root.setLevel(before);
        }
        assertThat(token).isNotBlank();
        assertThat(appender.list).isNotEmpty();
        for (ILoggingEvent e : appender.list) {
            assertThat(e.getFormattedMessage()).doesNotContain(token);
            for (IThrowableProxy p = e.getThrowableProxy(); p != null; p = p.getCause()) assertThat(p.getMessage()).doesNotContain(token);
            assertThat(String.valueOf(e.getArgumentArray() == null ? "" : List.of(e.getArgumentArray()))).doesNotContain(token);
        }
    }

    // --- Nexora (spec 2026-12-06 §4.3) ---

    /** Connects Nexora (the fake) and makes {@code eventId} a NEXORA event created the day before; the clock ends inside its window. */
    private void nexoraEvent() {
        settings.update(rootId, nexora.connectedSettings());
        // explicit NEXORA is only accepted in an institution whose provider is NEXORA
        superuser(j -> j.update("UPDATE tenant_quota SET meetings_provider = 'NEXORA' WHERE tenant_id = ?", t.tenantId()));
        when(clock.now()).thenReturn(Instant.parse("2026-11-02T15:00:00Z"));
        var created = api.post(teacher, events(), MEETING.replace("REALTIMEKIT", "NEXORA"));
        assertThat(created.getResponse().getStatus()).as(TenantApi.body(created)).isEqualTo(201);
        eventId = TenantApi.json(created, "$.id");
        when(clock.now()).thenReturn(IN_WINDOW);
    }

    private String meetingRef() {
        String[] out = new String[1];
        superuser(j -> out[0] = j.queryForObject("SELECT meeting_ref FROM event WHERE id = ?", String.class, UUID.fromString(eventId)));
        return out[0];
    }

    @Test
    void nexoraWithoutMediaProfilesStillOpensTheClassWithoutAProfile() {
        nexora.setMediaProfilesEnabled(false);
        nexoraEvent();
        assertThat(join(teacher)).hasStatusOk();
        // refused with the profile, created without it: one meeting, and the next join reuses it
        assertThat(nexora.meetingsCreated()).isEqualTo(1);
        assertThat(nexora.lastCreateMeeting().has("mediaProfile")).isFalse();
        assertThat(join(student)).hasStatusOk();
        assertThat(nexora.meetingsCreated()).isEqualTo(1);
    }

    @Test
    void nexoraJoinCreatesMeetingOnceAndIssuesHostToken() {
        nexoraEvent();
        var host = join(teacher);
        assertThat(host).hasStatusOk();
        assertThat(TenantApi.<String>json(host, "$.role")).isEqualTo("HOST");
        assertThat(TenantApi.<String>json(host, "$.provider")).isEqualTo("NEXORA");
        assertThat(TenantApi.<String>json(host, "$.serverUrl")).isEqualTo(nexora.baseUrl());
        assertThat(TenantApi.<Boolean>json(host, "$.recordingAllowed")).isFalse();
        assertThat(TenantApi.<String>json(host, "$.token")).isEqualTo("fake-nexora-token-" + teacherId);
        assertThat(host.getResponse().getHeader("Cache-Control")).contains("no-store");
        var created = nexora.lastCreateMeeting();
        assertThat(created.path("title").asString("")).isEqualTo("Clase en vivo");
        assertThat(created.path("metadata").asString("")).isEqualTo(t.tenantId() + "/" + eventId);
        assertThat(created.has("maxParticipants")).isFalse();
        assertThat(created.has("permissions")).isFalse();
        // the media profile caps the video each person receives (app.calendar.nexora.media-profile, "classroom" by default)
        assertThat(created.path("mediaProfile").asString("")).isEqualTo("classroom");
        assertThat(nexora.participants().getFirst().body().path("role").asString("")).isEqualTo("host");
        // our key is the event's own id; Nexora's id lives in meeting_ref
        assertThat(meetingId()).isEqualTo(UUID.fromString(eventId));
        assertThat(meetingRef()).isEqualTo(nexora.participants().getFirst().meetingId()).startsWith("mtg_");
        assertThat(join(student)).hasStatusOk();
        assertThat(join(teacher)).hasStatusOk();
        assertThat(nexora.meetingsCreated()).isEqualTo(1);
        assertThat(nexora.participants()).extracting(FakeNexora.Participant::meetingId).containsOnly(meetingRef());
        assertThat(rtk.requests()).isEmpty();
    }

    @Test
    void nexoraJoinIssuesParticipantTokenWithExpiryAtWindowClose() {
        nexoraEvent();
        var r = join(student);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.role")).isEqualTo("PARTICIPANT");
        assertThat(TenantApi.<String>json(r, "$.expiresAt")).isEqualTo(CLOSES);
        var body = nexora.participants().getFirst().body();
        assertThat(body.path("role").asString("")).isEqualTo("participant");
        assertThat(body.path("externalId").asString("")).isEqualTo(studentId.toString());
        assertThat(body.path("name").asString("")).isNotBlank();
        assertThat(Instant.parse(body.path("expiresAt").asString(""))).isEqualTo(Instant.parse(CLOSES));
    }

    @Test
    void nexoraConcurrentFirstEntriesCreateOneMeeting() throws Exception {
        nexoraEvent();
        nexora.setCreateMeetingDelayMillis(300);   // the creation lasts long enough for the other entries to overlap with it
        int callers = 4;
        List<MvcTestResult> results = joinConcurrently(callers, null);
        for (MvcTestResult r : results) assertThat(r).hasStatusOk();
        assertThat(nexora.meetingsCreated()).isEqualTo(1);
        assertThat(nexora.participants()).hasSize(callers);
        assertThat(nexora.participants()).extracting(FakeNexora.Participant::meetingId).containsOnly(meetingRef());
        assertThat(meetingId()).isEqualTo(UUID.fromString(eventId));
    }

    @Test
    void nexoraJoinRecordsJoinWithEventIdAsMeetingKey() {
        nexoraEvent();
        assertThat(join(student)).hasStatusOk();
        assertThat(join(student)).hasStatusOk();   // a re-entry is not a second row
        List<Map<String, Object>> rows = new ArrayList<>();
        superuser(j -> rows.addAll(j.queryForList("SELECT meeting_id, user_id FROM event_meeting_join WHERE event_id = ?", UUID.fromString(eventId))));
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().get("meeting_id")).isEqualTo(UUID.fromString(eventId));
        assertThat(rows.getFirst().get("user_id")).isEqualTo(studentId);
    }

    @Test
    void nexoraJoinWhenUnconfiguredIs409NotConfigured() {
        nexoraEvent();
        for (String k : SettingKeys.NEXORA) settings.clear(rootId, k);
        assertThat(join(student)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        assertThat(nexora.requests()).isEmpty();
        assertThat(meetingId()).isNull();
    }

    @Test
    void nexoraJoinWithKeyButNotConnectedIs409NotConfigured() {
        nexoraEvent();
        // the key is saved but "Conectar" was never pressed: no webhook would arrive, so nobody may rely on Nexora yet
        settings.clear(rootId, SettingKeys.NEXORA_WEBHOOK_SECRET);
        assertThat(join(teacher)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        assertThat(nexora.requests()).isEmpty();
        assertThat(meetingId()).isNull();
    }

    @Test
    void nexoraJoinWithALongDisplayNameIsClampedToNexoraLimit() {
        nexoraEvent();
        // display names have no length cap here; Nexora rejects a participant name over 100 (the title is capped at 200 by the event's
        // own CHECK, Nexora's limit too; NexoraMeetingBackendTest covers the defensive title clamp)
        superuser(j -> j.update("UPDATE app_user SET display_name = ? WHERE id = ?", "N".repeat(150), teacherId));
        assertThat(join(teacher)).hasStatusOk();
        assertThat(nexora.participants().getFirst().body().path("name").asString("")).isEqualTo("N".repeat(100));
    }

    @Test
    void nexoraSuspendedMapsToServiceSuspendedCode() {
        nexoraEvent();
        nexora.failNextWith(402, "TENANT_SUSPENDED");
        var r = join(teacher);
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETING_SERVICE_SUSPENDED");
        assertThat(TenantApi.body(r)).doesNotContain(FakeNexora.ERROR_MARKER);
        assertThat(meetingId()).isNull();
        assertThat(meetingRef()).isNull();
        nexora.failNextWith(403, "SERVICE_DISABLED");
        assertThat(join(teacher)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETING_SERVICE_DISABLED");
        nexora.failNextWith(403, "KEY_SERVICE_MISMATCH");
        assertThat(join(teacher)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETING_SERVICE_DISABLED");
        nexora.failNextWith(401, "INVALID_KEY");
        assertThat(join(teacher)).hasStatus(502).bodyJson().extractingPath("$.code").isEqualTo("MEETING_PROVIDER_ERROR");
        nexora.failNextWith(429, "RATE_LIMITED");
        assertThat(join(teacher)).hasStatus(502).bodyJson().extractingPath("$.code").isEqualTo("MEETING_PROVIDER_ERROR");
        nexora.failNextWith(503, "UNAVAILABLE");
        assertThat(join(teacher)).hasStatus(502).bodyJson().extractingPath("$.code").isEqualTo("MEETING_PROVIDER_ERROR");
        assertThat(meetingId()).isNull();
        // and the next entry does create it
        assertThat(join(teacher)).hasStatusOk();
        assertThat(nexora.meetingsCreated()).isEqualTo(1);
    }

    @Test
    void nexoraBudgetMapsToBudgetCode() {
        nexoraEvent();
        nexora.failNextWith(402, "BUDGET_EXCEEDED");
        assertThat(join(teacher)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETING_SERVICE_BUDGET_EXCEEDED");
        // also when the meeting exists and the token is what fails: the meeting is kept
        assertThat(join(teacher)).hasStatusOk();
        String ref = meetingRef();
        nexora.failNextWith(402, "BUDGET_EXCEEDED");
        assertThat(join(student)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETING_SERVICE_BUDGET_EXCEEDED");
        assertThat(meetingRef()).isEqualTo(ref);
        assertThat(nexora.meetingsCreated()).isEqualTo(1);
    }

    @Test
    void realtimeKitJoinUnchanged() {
        var r = join(teacher);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.provider")).isEqualTo("REALTIMEKIT");
        assertThat(TenantApi.<Object>json(r, "$.serverUrl")).isNull();
        assertThat(rtk.meetingsCreated()).isEqualTo(1);
        assertThat(nexora.requests()).isEmpty();
        assertThat(meetingId()).isNotNull().isNotEqualTo(UUID.fromString(eventId));
    }

    @Test
    void joinResponseToStringHidesToken() {
        var j = new MeetingJoin("secret-participant-token", "HOST", Instant.parse(CLOSES), "Clase", false, "NEXORA", nexora.baseUrl());
        assertThat(j.toString()).doesNotContain("secret-participant-token").contains("token=****").contains("NEXORA").contains(nexora.baseUrl());
    }

    @Test
    void closedWindowStillMeetingClosed() {
        nexoraEvent();
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T14:00:00Z"));
        var r = join(student);
        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("MEETING_CLOSED");
        assertThat(TenantApi.<String>json(r, "$.closesAt")).isEqualTo(CLOSES);
        assertThat(nexora.requests()).isEmpty();
        assertThat(meetingId()).isNull();
    }
}
