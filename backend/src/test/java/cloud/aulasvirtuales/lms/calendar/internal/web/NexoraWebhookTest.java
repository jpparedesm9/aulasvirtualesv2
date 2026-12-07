package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.billing.UsageMeter;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeNexora;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Class: NexoraWebhookTest
 * Nexora webhook over real HTTP (spec 2026-12-06 §4.4 and §4.5): signature, tenant and event from {@code metadata}, idempotent
 * metering per session, out-of-order and repeated delivery, "live" state only for the event's current meeting, and nothing sensitive
 * in the logs.
 */
class NexoraWebhookTest extends AbstractIntegrationTest {
    static final String URI = "/api/webhooks/nexora";
    static final String SECRET = "whsec-test-nexora-0123456789abcdef";
    static final String MEETING = """
            {"title":"Clase en vivo","description":"","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","meetingProvider":"NEXORA"}""";
    static final String REF = "mtg_01JAF3Q7M8N9P0R1S2T3V4W5X7";
    static final String OTHER_REF = "mtg_01JAF3Q7M8N9P0R1S2T3V4W5Y8";
    static final Instant NOW = Instant.parse("2026-11-03T15:05:00Z");

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired DataSource dataSource;
    @Autowired PlatformSettings settings;
    @MockitoBean CalendarClock clock;
    @MockitoSpyBean UsageMeter usage;
    final FakeNexora nexora = FakeNexora.get();
    TestFixtures.ProvisionedTenant t, other;
    TenantApi api; String teacher, eventId;
    UUID rootId;
    int notice;

    @BeforeEach
    void seed() {
        nexora.reset();
        nexora.setSecret(SECRET);
        when(clock.now()).thenReturn(Instant.parse("2026-11-02T15:00:00Z"));
        rootId = BunnyTestSettings.rootId(dataSource);
        settings.update(rootId, Map.of(SettingKeys.NEXORA_API_KEY, "nx_TestKeySecret9876abcd", SettingKeys.NEXORA_BASE_URL, nexora.baseUrl(),
                SettingKeys.NEXORA_WEBHOOK_SECRET, SECRET));
        t = fixtures.provision("nxhook");
        api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"NXH1\",\"fullName\":\"Nexora 1\"}"), "$.id");
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(teacherId))).hasStatus(201);
        teacher = api.login("profe", "ClaveUser123");
        // explicit NEXORA is only accepted in an institution whose provider is NEXORA
        superuser(j -> j.update("INSERT INTO tenant_quota(tenant_id, meetings_enabled, meetings_provider) VALUES (?, true, 'NEXORA') "
                + "ON CONFLICT (tenant_id) DO UPDATE SET meetings_enabled = true, meetings_provider = 'NEXORA'", t.tenantId()));
        MvcTestResult created = api.post(teacher, "/api/tenant/courses/" + courseId + "/events", MEETING);
        assertThat(created.getResponse().getStatus()).as(TenantApi.body(created)).isEqualTo(201);
        eventId = TenantApi.json(created, "$.id");
        // the meeting was created at Nexora: our key is the event id, Nexora's id is the reference
        superuser(j -> j.update("UPDATE event SET meeting_id = id, meeting_ref = ? WHERE id = ?", REF, UUID.fromString(eventId)));
        when(clock.now()).thenReturn(NOW);
    }

    @AfterEach
    void cleanUp() {
        for (String k : SettingKeys.NEXORA) settings.clear(rootId, k);
        if (t != null) superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
        if (other != null) superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", other.tenantId()));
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

    // ---- helpers ----

    private String metadata() { return t.tenantId() + "/" + eventId; }

    private String envelope(String type, String data) {
        return """
                {"id":"evt_%s","type":"%s","createdAt":"2026-11-03T16:00:00.000Z","data":%s}""".formatted(eventSuffix(), type, data);
    }

    private String eventSuffix() { return "01JAF3Q7M8N9P0R1S2T3V4W" + String.format("%03d", ++notice); }

    private static String quoted(String metadata) { return metadata == null ? "null" : "\"" + metadata + "\""; }

    private String started(String ref, String session, String startedAt, String metadata) {
        return envelope("meeting.started", """
                {"meetingId":"%s","sessionId":"%s","startedAt":"%s","metadata":%s}""".formatted(ref, session, startedAt, quoted(metadata)));
    }

    private String ended(String ref, String session, String startedAt, String endedAt, String minutes, String metadata) {
        return envelope("meeting.ended", """
                {"meetingId":"%s","sessionId":"%s","startedAt":"%s","endedAt":"%s","participantSeconds":121,"participantMinutes":%s,"metadata":%s}"""
                .formatted(ref, session, startedAt, endedAt, minutes, quoted(metadata)));
    }

    private String ended(String session, String minutes) {
        return ended(REF, session, "2026-11-03T15:00:00.000Z", "2026-11-03T16:00:00.000Z", minutes, metadata());
    }

    private MvcTestResult send(byte[] body, String signature) {
        var req = mvc.post().uri(URI).header("Host", "api.aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON).content(body);
        if (signature != null) req = req.header("Nexora-Signature", signature);
        return req.exchange();
    }

    private MvcTestResult signed(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        return send(body, nexora.signWebhook(body, Instant.now().getEpochSecond()));
    }

    private int meteredMinutes() { return meteredMinutes(t.tenantId()); }

    private int meteredMinutes(UUID tenantId) {
        int[] out = new int[1];
        superuser(j -> out[0] = j.queryForObject("SELECT COALESCE(SUM(meeting_minutes), 0) FROM tenant_usage_month WHERE tenant_id = ?",
                Integer.class, tenantId));
        return out[0];
    }

    /** The stored row of a session, whatever its event (null when it is not stored). */
    private Map<String, Object> session(String sessionId) {
        List<Map<String, Object>> out = new ArrayList<>();
        superuser(j -> out.addAll(j.queryForList("SELECT * FROM event_meeting_session WHERE session_id = ?", sessionId)));
        return out.isEmpty() ? null : out.getFirst();
    }

    private List<Map<String, Object>> sessions() {
        List<Map<String, Object>> out = new ArrayList<>();
        superuser(j -> out.addAll(j.queryForList("SELECT * FROM event_meeting_session WHERE event_id = ?", UUID.fromString(eventId))));
        return out;
    }

    private boolean live() { return TenantApi.<Boolean>json(api.get(teacher, "/api/tenant/events/" + eventId), "$.meeting.live"); }

    private Instant column(String name) {
        Instant[] out = new Instant[1];
        superuser(j -> {
            Timestamp ts = j.queryForObject("SELECT " + name + " FROM event WHERE id = ?", Timestamp.class, UUID.fromString(eventId));
            out[0] = ts == null ? null : ts.toInstant();
        });
        return out[0];
    }

    // ---- tests ----

    @Test
    void badSignatureIs400() {
        byte[] body = ended("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "2.01").getBytes(StandardCharsets.UTF_8);
        long now = Instant.now().getEpochSecond();
        assertThat(send(body, null)).hasStatus(400);
        assertThat(send(body, "t=1,v1=abc")).hasStatus(400);
        assertThat(send(body, nexora.signWebhook("otro cuerpo".getBytes(StandardCharsets.UTF_8), now))).hasStatus(400);
        assertThat(send(body, nexora.signWebhook(body, now - 301))).as("replayed old attempt").hasStatus(400);
        nexora.setSecret("whsec-another-secret-000000");
        assertThat(send(body, nexora.signWebhook(body, now))).as("signed with another secret").hasStatus(400);
        nexora.setSecret(SECRET);
        settings.clear(rootId, SettingKeys.NEXORA_WEBHOOK_SECRET);
        assertThat(send(body, nexora.signWebhook(body, now))).as("no secret configured").hasStatus(400);
        assertThat(sessions()).isEmpty();
        assertThat(meteredMinutes()).isZero();
    }

    @Test
    void unreadableBodyWithValidSignatureIs400() {
        assertThat(signed("esto no es json")).hasStatus(400);
    }

    @Test
    void unknownEventTypeIs200() {
        assertThat(signed(envelope("meeting.recorded", "{\"meetingId\":\"%s\",\"metadata\":\"%s\"}".formatted(REF, metadata())))).hasStatusOk();
        assertThat(signed("{\"id\":\"evt_x\"}")).hasStatusOk();
        assertThat(signed("[]")).hasStatusOk();
        assertThat(sessions()).isEmpty();
        assertThat(live()).isFalse();
    }

    @Test
    void unknownTenantOrMalformedMetadataIs200AndIgnored() {
        String session = "rms_01JAF3Q7M8N9P0R1S2T3V4W5X8";
        for (String metadata : new String[] {
                UUID.randomUUID() + "/" + eventId,         // no such institution
                "course-42", t.tenantId().toString(), eventId + "/" + t.tenantId() + "/x", "", null}) {
            assertThat(signed(ended(REF, session, "2026-11-03T15:00:00.000Z", "2026-11-03T16:00:00.000Z", "2.01", metadata)))
                    .as("metadata %s", metadata).hasStatusOk();
            assertThat(signed(started(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", "2026-11-03T15:00:00.000Z", metadata))).hasStatusOk();
        }
        assertThat(signed(envelope("meeting.ended", "{\"meetingId\":\"%s\",\"sessionId\":\"%s\",\"participantMinutes\":2}".formatted(REF, session))))
                .as("no metadata at all").hasStatusOk();
        assertThat(session(session)).isNull();
        assertThat(meteredMinutes()).isZero();
        assertThat(live()).isFalse();
    }

    @Test
    void eventUnknownToTheSignedTenantIsMeteredToThatTenantWithoutAnEvent() {
        // the metadata is ours (signed with our secret): the minutes were spent at ComputeHub, so the named institution pays them
        other = fixtures.provision("nxhook2");
        String foreign = "rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", missing = "rms_01JAF3Q7M8N9P0R1S2T3V4W5X9";
        assertThat(signed(ended(REF, foreign, "2026-11-03T15:00:00.000Z", "2026-11-03T16:00:00.000Z", "2.01", other.tenantId() + "/" + eventId)))
                .hasStatusOk();
        assertThat(signed(started(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5Y1", "2026-11-03T15:00:00.000Z", other.tenantId() + "/" + eventId))).hasStatusOk();
        assertThat(meteredMinutes(other.tenantId())).isEqualTo(3);
        assertThat(session(foreign)).containsEntry("tenant_id", other.tenantId()).containsEntry("event_id", null);
        assertThat(signed(ended(REF, missing, "2026-11-03T15:00:00.000Z", "2026-11-03T16:00:00.000Z", "4", t.tenantId() + "/" + UUID.randomUUID())))
                .hasStatusOk();
        assertThat(meteredMinutes()).isEqualTo(4);
        assertThat(session(missing)).containsEntry("tenant_id", t.tenantId()).containsEntry("event_id", null);
        // the real event was not touched by either
        assertThat(sessions()).isEmpty();
        assertThat(live()).isFalse();
    }

    @Test
    void lateEndedForADeletedEventIsMeteredOnceWithoutAnEvent() {
        superuser(j -> j.update("DELETE FROM event WHERE id = ?", UUID.fromString(eventId)));
        String body = ended("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "7.5");
        assertThat(signed(body)).hasStatusOk();
        assertThat(signed(body)).hasStatusOk();   // Nexora's retry
        assertThat(meteredMinutes()).isEqualTo(8);
        assertThat(session("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8")).containsEntry("event_id", null).containsEntry("tenant_id", t.tenantId())
                .containsEntry("minutes", 8);
    }

    @Test
    void deletingTheEventKeepsItsSessionRows() {
        assertThat(signed(ended("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "3"))).hasStatusOk();
        assertThat(sessions()).hasSize(1);
        assertThat(api.delete(teacher, "/api/tenant/events/" + eventId)).hasStatus(204);
        assertThat(session("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8")).as("the billing record outlives the event").containsEntry("event_id", null)
                .containsEntry("minutes", 3);
        // so a repeated notice still meters nothing
        assertThat(signed(ended("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "3"))).hasStatusOk();
        assertThat(meteredMinutes()).isEqualTo(3);
    }

    @Test
    void meteringFailureRollsTheSessionBackAndTheRetryMetersOnce() {
        doThrow(new IllegalStateException("metering down")).doCallRealMethod().when(usage).addMeetingMinutesInTransaction(any(), anyInt());
        String body = ended("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "10.5");
        assertThat(signed(body).getResponse().getStatus()).as("Nexora must retry").isGreaterThanOrEqualTo(500);
        assertThat(session("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8")).as("rolled back with the metering").isNull();
        assertThat(meteredMinutes()).isZero();
        // Nexora delivers it again: recorded and metered exactly once
        assertThat(signed(body)).hasStatusOk();
        assertThat(signed(body)).hasStatusOk();
        assertThat(meteredMinutes()).isEqualTo(11);
        assertThat(sessions()).hasSize(1);
    }

    @Test
    void endedMetersCeilOfParticipantMinutes() {
        assertThat(signed(ended("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "2.01"))).hasStatusOk();
        assertThat(meteredMinutes()).isEqualTo(3);
        List<Map<String, Object>> rows = sessions();
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().get("session_id")).isEqualTo("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8");
        assertThat(rows.getFirst().get("minutes")).isEqualTo(3);
        assertThat(rows.getFirst().get("tenant_id")).isEqualTo(t.tenantId());
        // a whole number is not rounded up
        assertThat(signed(ended("rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", "4"))).hasStatusOk();
        assertThat(meteredMinutes()).isEqualTo(7);
    }

    @Test
    void zeroOrNegativeMinutesRecordTheSessionButMeterNothing() {
        assertThat(signed(ended("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "0"))).hasStatusOk();
        assertThat(signed(ended("rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", "-1.5"))).hasStatusOk();
        assertThat(sessions()).hasSize(2).allSatisfy(r -> assertThat(r.get("minutes")).isEqualTo(0));
        assertThat(meteredMinutes()).isZero();
    }

    @Test
    void duplicateEndedMetersOnce() {
        String body = ended("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "10.5");
        assertThat(signed(body)).hasStatusOk();
        assertThat(signed(body)).hasStatusOk();                                     // the same delivery again
        assertThat(signed(ended("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "10.5"))).hasStatusOk();   // same session, another notice id
        assertThat(meteredMinutes()).isEqualTo(11);
        assertThat(sessions()).hasSize(1);
    }

    @Test
    void endedBeforeStartedStillMeters() {
        String session = "rms_01JAF3Q7M8N9P0R1S2T3V4W5X8";
        assertThat(signed(ended(session, "30"))).hasStatusOk();
        assertThat(meteredMinutes()).isEqualTo(30);
        assertThat(column("meeting_held_at")).as("the session was held").isEqualTo(Instant.parse("2026-11-03T15:00:00Z"));
        // the start arrives late: the session is already over, so the event does not become "live"
        assertThat(signed(started(REF, session, "2026-11-03T15:00:00.000Z", metadata()))).hasStatusOk();
        assertThat(live()).isFalse();
        assertThat(meteredMinutes()).isEqualTo(30);
    }

    @Test
    void startedSetsLiveOnlyWhenRefMatches() {
        assertThat(signed(started(OTHER_REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "2026-11-03T15:01:00.000Z", metadata()))).hasStatusOk();
        assertThat(live()).isFalse();
        assertThat(column("meeting_held_at")).isNull();

        assertThat(signed(started(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "2026-11-03T15:01:00.000Z", metadata()))).hasStatusOk();
        assertThat(live()).isTrue();
        assertThat(column("meeting_live_since")).isEqualTo(Instant.parse("2026-11-03T15:01:00Z"));
        assertThat(column("meeting_held_at")).isEqualTo(Instant.parse("2026-11-03T15:01:00Z"));

        // an ended notice of another meeting does not clear it; the one of the current meeting does
        assertThat(signed(ended(OTHER_REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5Y1", "2026-11-03T15:00:00.000Z", "2026-11-03T15:30:00.000Z", "1",
                metadata()))).hasStatusOk();
        assertThat(live()).isTrue();
        assertThat(signed(ended(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "2026-11-03T15:01:00.000Z", "2026-11-03T16:00:00.000Z", "1",
                metadata()))).hasStatusOk();
        assertThat(live()).isFalse();
    }

    @Test
    void lateEndedOfAnEarlierSessionDoesNotClearANewerSession() {
        assertThat(signed(started(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", "2026-11-03T15:40:00.000Z", metadata()))).hasStatusOk();
        // the end of the first session (15:00-15:30) arrives after the second one started
        assertThat(signed(ended(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "2026-11-03T15:00:00.000Z", "2026-11-03T15:30:00.000Z", "5",
                metadata()))).hasStatusOk();
        assertThat(meteredMinutes()).isEqualTo(5);
        assertThat(live()).isTrue();
        // and a late start of the first session does not move "live since" back
        assertThat(signed(started(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5X7", "2026-11-03T15:20:00.000Z", metadata()))).hasStatusOk();
        assertThat(column("meeting_live_since")).isEqualTo(Instant.parse("2026-11-03T15:40:00Z"));
    }

    @Test
    void staleEndedAfterHourChangeStillMetersAndKeepsNewLiveState() {
        assertThat(signed(started(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "2026-11-03T15:00:00.000Z", metadata()))).hasStatusOk();
        assertThat(live()).isTrue();
        // the hour changed: the meeting was discarded and a new one created for the event
        superuser(j -> j.update("UPDATE event SET meeting_live_since = NULL, meeting_ref = ? WHERE id = ?", OTHER_REF, UUID.fromString(eventId)));
        assertThat(signed(started(OTHER_REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5Y1", "2026-11-03T15:10:00.000Z", metadata()))).hasStatusOk();
        assertThat(live()).isTrue();
        // the end of the discarded meeting arrives late: it is billed, and the new meeting stays live
        assertThat(signed(ended(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "2026-11-03T15:00:00.000Z", "2026-11-03T15:20:00.000Z", "12.3",
                metadata()))).hasStatusOk();
        assertThat(meteredMinutes()).isEqualTo(13);
        assertThat(live()).isTrue();
        assertThat(column("meeting_live_since")).isEqualTo(Instant.parse("2026-11-03T15:10:00Z"));
    }

    @Test
    void participantEventsIgnored() {
        assertThat(signed(envelope("participant.joined", """
                {"meetingId":"%s","sessionId":"rms_01JAF3Q7M8N9P0R1S2T3V4W5X8","participantId":"ptc_01JAF3Q7M8N9P0R1S2T3V4W5X9","externalId":"u",
                 "role":"host","joinedAt":"2026-11-03T15:00:00.000Z","metadata":"%s"}""".formatted(REF, metadata())))).hasStatusOk();
        assertThat(signed(envelope("participant.left", """
                {"meetingId":"%s","sessionId":"rms_01JAF3Q7M8N9P0R1S2T3V4W5X8","participantId":"ptc_01JAF3Q7M8N9P0R1S2T3V4W5X9","externalId":"u",
                 "joinedAt":"2026-11-03T15:00:00.000Z","leftAt":"2026-11-03T15:30:00.000Z","seconds":1800,"metadata":"%s"}"""
                .formatted(REF, metadata())))).hasStatusOk();
        assertThat(sessions()).isEmpty();
        assertThat(meteredMinutes()).isZero();
        assertThat(live()).isFalse();
    }

    @Test
    void oversizedBodyIs400() {
        String head = envelope("participant.joined", "{\"metadata\":\"" + metadata() + "\"},\"pad\":\"");
        head = head.substring(0, head.length() - 1);   // drop the closing brace: the pad goes inside the envelope
        byte[] big = (head + "x".repeat(256 * 1024) + "\"}").getBytes(StandardCharsets.UTF_8);
        long now = Instant.now().getEpochSecond();
        assertThat(send(big, nexora.signWebhook(big, now))).hasStatus(400);
        // exactly at the limit, with a valid signature, it is accepted
        String tail = "\"}";
        byte[] exact = (head + "x".repeat(256 * 1024 - head.getBytes(StandardCharsets.UTF_8).length - tail.length()) + tail).getBytes(StandardCharsets.UTF_8);
        assertThat(exact).hasSize(256 * 1024);
        assertThat(send(exact, nexora.signWebhook(exact, now))).hasStatusOk();
    }

    @Test
    void logsContainNoBodyOrSignature() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level before = root.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        root.setLevel(Level.DEBUG);
        String marker = "nexora-body-marker-0000";
        List<String> signatures = new ArrayList<>();
        try {
            for (String json : List.of(
                    ended(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", marker, "2026-11-03T16:00:00.000Z", "2.01", metadata()),
                    started(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", marker, metadata()),
                    ended(REF, "rms_01JAF3Q7M8N9P0R1S2T3V4W5Y1", marker, "2026-11-03T16:00:00.000Z", "1", "course-" + marker),
                    "{\"marker\":\"" + marker + "\"")) {
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                String sig = nexora.signWebhook(body, Instant.now().getEpochSecond());
                signatures.add(sig);
                send(body, sig);
                send(body, sig.replace("v1=", "v1=0"));
            }
        } finally {
            root.detachAppender(appender);
            root.setLevel(before);
        }
        assertThat(appender.list).isNotEmpty();
        for (ILoggingEvent e : appender.list) {
            List<String> texts = new ArrayList<>();
            texts.add(e.getFormattedMessage());
            texts.add(String.valueOf(e.getArgumentArray() == null ? "" : List.of(e.getArgumentArray())));
            for (IThrowableProxy p = e.getThrowableProxy(); p != null; p = p.getCause()) texts.add(String.valueOf(p.getMessage()));
            for (String text : texts) {
                assertThat(text).doesNotContain(marker).doesNotContain(SECRET).doesNotContain(metadata());
                for (String sig : signatures) assertThat(text).doesNotContain(sig.substring(sig.indexOf("v1=") + 3));
            }
        }
    }
}
