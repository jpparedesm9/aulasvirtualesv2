package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.calendar.internal.RecordingImportRequested;
import cloud.aulasvirtuales.lms.support.FakeRealtimeKit;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Webhook de RealtimeKit: firma, resolución de la institución por reunión, ciclo de estados de la grabación y estado «en curso» del evento. */
@RecordApplicationEvents
class RealtimeKitWebhookTest extends AbstractIntegrationTest {
    static final String URI = "/api/webhooks/realtimekit";
    static final String MEETING = """
            {"title":"Clase en vivo","description":"","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","meetingProvider":"REALTIMEKIT"}""";
    static final Instant NOW = Instant.parse("2026-11-03T15:05:00Z");

    /** Escucha la solicitud de importación en el hilo que la publica y mira, desde OTRA conexión, qué estado tiene ya la fila. */
    @TestConfiguration
    static class SeenAtPublish {
        static final List<String> STATUS_SEEN = new CopyOnWriteArrayList<>();

        @Bean
        PublishProbe publishProbe(Environment env) { return new PublishProbe(env); }
    }

    static class PublishProbe {
        private final Environment env;
        PublishProbe(Environment env) { this.env = env; }

        @EventListener
        void on(RecordingImportRequested e) {
            var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                    env.getRequiredProperty("spring.flyway.password"), true);
            try {
                SeenAtPublish.STATUS_SEEN.add(new JdbcTemplate(ds).queryForObject("SELECT status FROM event_recording WHERE id = ?", String.class, e.recordingId()));
            } finally {
                ds.destroy();
            }
        }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired ApplicationEvents events;
    @Autowired javax.sql.DataSource dataSource;
    @Autowired cloud.aulasvirtuales.lms.settings.PlatformSettings settings;
    UUID rootId;
    @MockitoBean CalendarClock clock;
    final FakeRealtimeKit rtk = FakeRealtimeKit.get();
    TestFixtures.ProvisionedTenant t; TenantApi api; String teacher, courseId, eventId;
    UUID meetingId;

    @BeforeEach
    void seed() {
        rtk.reset();
        SeenAtPublish.STATUS_SEEN.clear();
        rootId = cloud.aulasvirtuales.lms.support.BunnyTestSettings.rootId(dataSource);
        when(clock.now()).thenReturn(Instant.parse("2026-11-02T15:00:00Z"));
        t = fixtures.provision("rtkhook");
        api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"HOOK1\",\"fullName\":\"Webhook 1\"}"), "$.id");
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(teacherId))).hasStatus(201);
        teacher = api.login("profe", "ClaveUser123");
        superuser(j -> j.update("INSERT INTO tenant_quota(tenant_id, meetings_enabled) VALUES (?, true) "
                + "ON CONFLICT (tenant_id) DO UPDATE SET meetings_enabled = true", t.tenantId()));
        eventId = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", MEETING), "$.id");
        meetingId = UUID.randomUUID();
        superuser(j -> j.update("UPDATE event SET meeting_id = ? WHERE id = ?", meetingId, UUID.fromString(eventId)));
        when(clock.now()).thenReturn(NOW);
    }

    @AfterEach
    void cleanUp() {
        if (rootId != null) for (String k : cloud.aulasvirtuales.lms.settings.SettingKeys.REALTIMEKIT) settings.clear(rootId, k);
        if (t == null) return;
        superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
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

    private List<Map<String, Object>> rows(UUID recordingId) {
        List<Map<String, Object>> out = new ArrayList<>();
        superuser(j -> out.addAll(j.queryForList("SELECT * FROM event_recording WHERE rtk_recording_id = ?", recordingId)));
        return out;
    }

    private Map<String, Object> row(UUID recordingId) {
        List<Map<String, Object>> r = rows(recordingId);
        assertThat(r).hasSize(1);
        return r.getFirst();
    }

    private MvcTestResult send(byte[] body, String signature) {
        var req = mvc.post().uri(URI).header("Host", "api.aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON).content(body);
        if (signature != null) req = req.header("rtk-signature", signature);
        return req.exchange();
    }

    private MvcTestResult signed(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        return send(body, rtk.sign(body));
    }

    private String recordingEvent(UUID meeting, UUID recording, String status, String extra) {
        return """
                {"event":"recording.statusUpdate","meeting":{"id":"%s","title":"Clase en vivo"},
                 "recording":{"id":"%s","status":"%s"%s}}""".formatted(meeting, recording, status, extra);
    }

    private static final String UPLOADED_EXTRA = """
            ,"outputFileName":"clase_abc.mp4","fileSize":987654,"duration":3599,"startedTime":"2026-11-03T15:00:05Z",
             "stoppedTime":"2026-11-03T16:00:04Z","downloadUrl":"https://r2.test/clase_abc.mp4?X-Amz-Signature=secretsig",
             "sessionId":"%s\"""".formatted(UUID.randomUUID());

    @Test
    void invalidSignatureIs400() {
        UUID rec = UUID.randomUUID();
        byte[] body = recordingEvent(meetingId, rec, "UPLOADING", "").getBytes(StandardCharsets.UTF_8);
        assertThat(send(body, "AAAA")).hasStatus(400);
        assertThat(send(body, null)).hasStatus(400);
        assertThat(send(body, rtk.sign("otro cuerpo".getBytes(StandardCharsets.UTF_8)))).hasStatus(400);
        assertThat(rows(rec)).isEmpty();
    }

    @Test
    void unknownMeetingIs200AndWritesNothing() {
        UUID rec = UUID.randomUUID();
        assertThat(signed(recordingEvent(UUID.randomUUID(), rec, "UPLOADING", ""))).hasStatusOk();
        assertThat(rows(rec)).isEmpty();
        // eventos desconocidos, estados que se ignoran y datos inválidos: 200 y nada escrito
        assertThat(signed("{\"event\":\"meeting.participantJoined\",\"meeting\":{\"id\":\"%s\"}}".formatted(meetingId))).hasStatusOk();
        assertThat(signed(recordingEvent(meetingId, rec, "INVOKED", ""))).hasStatusOk();
        assertThat(signed(recordingEvent(meetingId, rec, "PAUSED", ""))).hasStatusOk();
        assertThat(signed("{\"event\":\"recording.statusUpdate\",\"meeting\":{\"id\":\"no-uuid\"},\"recording\":{\"id\":\"%s\",\"status\":\"RECORDING\"}}".formatted(rec))).hasStatusOk();
        assertThat(signed("{\"event\":\"recording.statusUpdate\"}")).hasStatusOk();
        assertThat(rows(rec)).isEmpty();
    }

    @Test
    void recordingLifecycleRecordingUploadingUploaded() {
        UUID rec = UUID.randomUUID();
        assertThat(signed(recordingEvent(meetingId, rec, "RECORDING", ",\"startedTime\":\"2026-11-03T15:00:05Z\""))).hasStatusOk();
        Map<String, Object> r = row(rec);
        assertThat(r.get("status")).isEqualTo("RECORDING");
        assertThat(r.get("rtk_meeting_id")).isEqualTo(meetingId);
        assertThat(r.get("event_id")).isEqualTo(UUID.fromString(eventId));
        assertThat(r.get("tenant_id")).isEqualTo(t.tenantId());
        assertThat(((Timestamp) r.get("started_at")).toInstant()).isEqualTo(Instant.parse("2026-11-03T15:00:05Z"));

        assertThat(signed(recordingEvent(meetingId, rec, "UPLOADING", ""))).hasStatusOk();
        assertThat(row(rec).get("status")).isEqualTo("UPLOADING");
        assertThat(events.stream(RecordingImportRequested.class).count()).isZero();

        assertThat(signed(recordingEvent(meetingId, rec, "UPLOADED", UPLOADED_EXTRA))).hasStatusOk();
        r = row(rec);
        assertThat(rows(rec)).hasSize(1);
        assertThat(r.get("status")).isEqualTo("IMPORTING");
        assertThat(r.get("inbox_key")).isEqualTo(t.tenantId() + "/" + eventId + "/clase_abc.mp4");
        assertThat(r.get("size_bytes")).isEqualTo(987654L);
        assertThat(r.get("duration_seconds")).isEqualTo(3599);
        assertThat(((Timestamp) r.get("stopped_at")).toInstant()).isEqualTo(Instant.parse("2026-11-03T16:00:04Z"));
        assertThat(r.get("error")).isNull();
        assertThat(events.stream(RecordingImportRequested.class).count()).isEqualTo(1);
    }

    @Test
    void lateRecordingEventDoesNotRegress() {
        UUID rec = UUID.randomUUID();
        assertThat(signed(recordingEvent(meetingId, rec, "UPLOADED", UPLOADED_EXTRA))).hasStatusOk();
        assertThat(row(rec).get("status")).isEqualTo("IMPORTING");
        assertThat(signed(recordingEvent(meetingId, rec, "RECORDING", ",\"startedTime\":\"2026-11-03T14:00:00Z\""))).hasStatusOk();
        assertThat(signed(recordingEvent(meetingId, rec, "UPLOADING", ""))).hasStatusOk();
        assertThat(signed(recordingEvent(meetingId, rec, "UPLOADED", UPLOADED_EXTRA))).hasStatusOk();   // reentrega
        Map<String, Object> r = row(rec);
        assertThat(r.get("status")).isEqualTo("IMPORTING");
        assertThat(r.get("inbox_key")).isEqualTo(t.tenantId() + "/" + eventId + "/clase_abc.mp4");
        assertThat(events.stream(RecordingImportRequested.class).count()).as("la reentrega no vuelve a encolar la importación").isEqualTo(1);
    }

    @Test
    void erroredBecomesFailed() {
        UUID rec = UUID.randomUUID();
        assertThat(signed(recordingEvent(meetingId, rec, "RECORDING", ""))).hasStatusOk();
        assertThat(signed(recordingEvent(meetingId, rec, "ERRORED", ""))).hasStatusOk();
        Map<String, Object> r = row(rec);
        assertThat(r.get("status")).isEqualTo("FAILED");
        assertThat(r.get("error")).isEqualTo("rtk-errored");
        // una grabación que se ve por primera vez ERRORED (menos de 5 s) también queda registrada
        UUID first = UUID.randomUUID();
        assertThat(signed(recordingEvent(meetingId, first, "ERRORED", ""))).hasStatusOk();
        assertThat(row(first).get("status")).isEqualTo("FAILED");
        // y un FAILED no se reabre con un RECORDING tardío
        assertThat(signed(recordingEvent(meetingId, rec, "UPLOADING", ""))).hasStatusOk();
        assertThat(row(rec).get("status")).isEqualTo("FAILED");
    }

    @Test
    void erroredNeverOverwritesAReadyRecording() {
        UUID rec = UUID.randomUUID();
        assertThat(signed(recordingEvent(meetingId, rec, "UPLOADED", UPLOADED_EXTRA))).hasStatusOk();
        UUID asset = UUID.randomUUID();
        superuser(j -> {
            j.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose) "
                    + "VALUES (?, ?, ?, 'video/mp4', 10, 'g.mp4', 'PRIVATE', 'READY', 'COURSE_VIDEO')", asset, t.tenantId(), "rtkhook/" + asset);
            j.update("UPDATE event_recording SET status = 'READY', asset_id = ? WHERE rtk_recording_id = ?", asset, rec);
        });
        assertThat(signed(recordingEvent(meetingId, rec, "ERRORED", ""))).hasStatusOk();
        assertThat(signed(recordingEvent(meetingId, rec, "UPLOADED", UPLOADED_EXTRA))).hasStatusOk();
        assertThat(row(rec).get("status")).isEqualTo("READY");
        assertThat(events.stream(RecordingImportRequested.class).count()).as("solo la primera UPLOADED encoló la importación").isEqualTo(1);
    }

    @Test
    void meetingStartedAndEndedToggleLive() {
        String view = "/api/tenant/events/" + eventId;
        assertThat(TenantApi.<Boolean>json(api.get(teacher, view), "$.meeting.live")).isFalse();
        assertThat(signed("{\"event\":\"meeting.started\",\"meeting\":{\"id\":\"%s\",\"sessionId\":\"%s\"}}".formatted(meetingId, UUID.randomUUID()))).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.get(teacher, view), "$.meeting.live")).isTrue();
        superuser(j -> assertThat(j.queryForObject("SELECT meeting_live_since FROM event WHERE id = ?", Timestamp.class, UUID.fromString(eventId)).toInstant())
                .isEqualTo(NOW));
        assertThat(signed("{\"event\":\"meeting.ended\",\"meeting\":{\"id\":\"%s\"},\"reason\":\"HOST_ENDED_MEETING\"}".formatted(meetingId))).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.get(teacher, view), "$.meeting.live")).isFalse();
        // reunión ajena: 200 y nada cambia
        assertThat(signed("{\"event\":\"meeting.started\",\"meeting\":{\"id\":\"%s\"}}".formatted(UUID.randomUUID()))).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.get(teacher, view), "$.meeting.live")).isFalse();
    }

    @Test
    void recordingOfFormerMeetingStillResolves() {
        UUID former = UUID.randomUUID(), earlier = UUID.randomUUID();
        superuser(j -> {
            j.update("UPDATE event SET meeting_id = NULL WHERE id = ?", UUID.fromString(eventId));
            j.update("INSERT INTO event_recording(tenant_id, event_id, rtk_recording_id, rtk_meeting_id, status) VALUES (?, ?, ?, ?, 'RECORDING')",
                    t.tenantId(), UUID.fromString(eventId), earlier, former);
        });
        assertThat(signed(recordingEvent(former, earlier, "UPLOADING", ""))).hasStatusOk();
        assertThat(row(earlier).get("status")).isEqualTo("UPLOADING");
        // una grabación nueva de esa misma reunión anterior (primera vez que se ve) cuelga del mismo evento
        UUID later = UUID.randomUUID();
        assertThat(signed(recordingEvent(former, later, "UPLOADED", UPLOADED_EXTRA))).hasStatusOk();
        Map<String, Object> r = row(later);
        assertThat(r.get("event_id")).isEqualTo(UUID.fromString(eventId));
        assertThat(r.get("status")).isEqualTo("IMPORTING");
        assertThat(r.get("inbox_key")).isEqualTo(t.tenantId() + "/" + eventId + "/clase_abc.mp4");
    }

    @Test
    void bodyOver256KbIs400() {
        byte[] big = ("{\"event\":\"meeting.started\",\"pad\":\"" + "x".repeat(256 * 1024) + "\"}").getBytes(StandardCharsets.UTF_8);
        assertThat(send(big, rtk.sign(big))).hasStatus(400);
        // en el límite exacto, con firma válida, se acepta
        String head = "{\"event\":\"meeting.started\",\"meeting\":{\"id\":\"%s\"},\"pad\":\"".formatted(meetingId), tail = "\"}";
        byte[] exact = (head + "x".repeat(256 * 1024 - head.length() - tail.length()) + tail).getBytes(StandardCharsets.UTF_8);
        assertThat(exact).hasSize(256 * 1024);
        assertThat(send(exact, rtk.sign(exact))).hasStatusOk();
    }

    @Test
    void unreadableBodyWithValidSignatureIs400() {
        assertThat(signed("esto no es json")).hasStatus(400);
    }

    @Test
    void importRequestedEventIsPublishedAfterCommit() {
        UUID rec = UUID.randomUUID();
        assertThat(signed(recordingEvent(meetingId, rec, "UPLOADED", UPLOADED_EXTRA))).hasStatusOk();
        List<RecordingImportRequested> published = events.stream(RecordingImportRequested.class).toList();
        assertThat(published).hasSize(1);
        RecordingImportRequested e = published.getFirst();
        assertThat(e.tenantId()).isEqualTo(t.tenantId());
        assertThat(e.recordingId()).isEqualTo(UUID.fromString(row(rec).get("id").toString()));
        // el evento lleva solo ids: la URL del aviso (no fiable) ni se lee ni viaja; la importación la pide a la API autenticada
        assertThat(RecordingImportRequested.class.getRecordComponents()).extracting(java.lang.reflect.RecordComponent::getName)
                .containsExactly("tenantId", "recordingId");
        assertThat(SeenAtPublish.STATUS_SEEN).as("desde otra conexión la fila ya era IMPORTING: se publicó tras el commit").containsExactly("IMPORTING");
        // y la URL del aviso tampoco queda en ninguna columna
        superuser(j -> assertThat(j.queryForObject(
                "SELECT count(*) FROM event_recording WHERE row_to_json(event_recording)::text LIKE '%secretsig%' OR row_to_json(event_recording)::text LIKE '%r2.test%'",
                Integer.class)).isZero());
    }


    /** RealtimeKit configurado (como MeetingJoinFlowTest) solo para la prueba que entra a la reunión; el resto de la clase prueba el webhook sin API. */
    private void configureRealtimeKit() {
        settings.update(rootId, java.util.Map.of(
                cloud.aulasvirtuales.lms.settings.SettingKeys.REALTIMEKIT_ACCOUNT_ID, "0123456789abcdef0123456789abcdef",
                cloud.aulasvirtuales.lms.settings.SettingKeys.REALTIMEKIT_APP_ID, "11111111-2222-3333-4444-555555555555",
                cloud.aulasvirtuales.lms.settings.SettingKeys.REALTIMEKIT_API_TOKEN, "cf-api-token-AAAAAAAA",
                cloud.aulasvirtuales.lms.settings.SettingKeys.REALTIMEKIT_INBOX_BUCKET, "inbox-bucket",
                cloud.aulasvirtuales.lms.settings.SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY, "inbox-access-key",
                cloud.aulasvirtuales.lms.settings.SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY, "inbox-secret-key",
                cloud.aulasvirtuales.lms.settings.SettingKeys.REALTIMEKIT_PRESET_HOST, "preset_docente",
                cloud.aulasvirtuales.lms.settings.SettingKeys.REALTIMEKIT_PRESET_PARTICIPANT, "preset_alumno"));
    }

    /** ADR-0101: al terminar la reunión se suman minutos × personas que entraron; la grabación suma sus minutos una sola vez. */
    @Test
    void meetingEndedMetersMinutesTimesParticipantsAndRecordingMinutesOnce() {
        configureRealtimeKit();
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String join = "/api/tenant/events/" + eventId + "/meeting/join";
        MvcTestResult first = api.post(teacher, join, "{}");
        assertThat(first.getResponse().getStatus()).as(TenantApi.body(first)).isEqualTo(200);
        assertThat(api.post(teacher, join, "{}")).hasStatusOk();   // repetir la entrada no duplica la persona
        assertThat(api.post(admin, join, "{}")).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.post(admin, join, "{}"), "$.recordingAllowed")).isTrue();
        superuser(j -> assertThat(j.queryForObject("SELECT count(*) FROM event_meeting_join WHERE meeting_id = ?", Integer.class, meetingId)).isEqualTo(2));

        assertThat(signed("{\"event\":\"meeting.started\",\"meeting\":{\"id\":\"%s\"}}".formatted(meetingId))).hasStatusOk();
        when(clock.now()).thenReturn(NOW.plusSeconds(30 * 60 + 10));   // 30 min y 10 s ⇒ 31 min redondeando hacia arriba
        assertThat(signed("{\"event\":\"meeting.ended\",\"meeting\":{\"id\":\"%s\"}}".formatted(meetingId))).hasStatusOk();
        superuser(j -> assertThat(j.queryForObject("SELECT meeting_minutes FROM tenant_usage_month WHERE tenant_id = ?", Integer.class, t.tenantId())).isEqualTo(62));
        // un segundo aviso de fin no vuelve a contar
        assertThat(signed("{\"event\":\"meeting.ended\",\"meeting\":{\"id\":\"%s\"}}".formatted(meetingId))).hasStatusOk();
        superuser(j -> assertThat(j.queryForObject("SELECT meeting_minutes FROM tenant_usage_month WHERE tenant_id = ?", Integer.class, t.tenantId())).isEqualTo(62));

        UUID rec = UUID.randomUUID();
        assertThat(signed(recordingEvent(meetingId, rec, "UPLOADED", UPLOADED_EXTRA))).hasStatusOk();   // 3599 s ⇒ 60 min
        assertThat(signed(recordingEvent(meetingId, rec, "UPLOADED", UPLOADED_EXTRA))).hasStatusOk();
        superuser(j -> {
            assertThat(j.queryForObject("SELECT recording_minutes FROM tenant_usage_month WHERE tenant_id = ?", Integer.class, t.tenantId())).isEqualTo(60);
            assertThat(j.queryForObject("SELECT billed_seconds FROM event_recording WHERE rtk_recording_id = ?", Integer.class, rec)).isEqualTo(3599);
        });
    }
}
