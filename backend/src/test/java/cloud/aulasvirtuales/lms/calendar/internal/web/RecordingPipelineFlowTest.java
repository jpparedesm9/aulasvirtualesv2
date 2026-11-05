package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeRealtimeKit;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * La costura entera, de punta a punta y por HTTP (spec 2026-11-03 §5): el webhook {@code recording.statusUpdate UPLOADED} firmado entra por
 * {@code POST /api/webhooks/realtimekit}, la cola de importación REAL mueve el objeto de la bandeja al almacén principal como
 * {@code t/<tenant>/prv/<año>/<assetId>}, la fila llega a {@code READY} y el docente la publica en el curso, donde el ítem queda en BORRADOR y el
 * alumno no lo ve. Cada tramo tiene su propio test ({@code RealtimeKitWebhookTest}, {@code RecordingImportJobTest}, {@code EventRecordingFlowTest});
 * este fija que encajan, sin poner la fila en {@code READY} por SQL ni sustituir ninguna pieza salvo el almacenamiento (en memoria) y el reloj.
 */
@Import(RecordingPipelineFlowTest.MemoryStorage.class)
class RecordingPipelineFlowTest extends AbstractIntegrationTest {
    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    static final String INBOX = "pipeline-inbox";
    static final String MEETING = """
            {"title":"Clase en vivo","description":"","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","meetingProvider":"REALTIMEKIT"}""";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired Environment env;
    @MockitoBean CalendarClock clock;
    final FakeRealtimeKit rtk = FakeRealtimeKit.get();

    TestFixtures.ProvisionedTenant t; TenantApi api; String teacher, student, courseId, sectionId, eventId;
    UUID rootId, meetingId;

    @BeforeEach
    void seed() {
        rtk.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        settings.update(rootId, Map.of(
                SettingKeys.REALTIMEKIT_ACCOUNT_ID, "0123456789abcdef0123456789abcdef",
                SettingKeys.REALTIMEKIT_APP_ID, "11111111-2222-3333-4444-555555555555",
                SettingKeys.REALTIMEKIT_API_TOKEN, "cf-api-token-AAAAAAAA",
                SettingKeys.REALTIMEKIT_INBOX_BUCKET, INBOX,
                SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY, "inbox-access-key",
                SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY, "inbox-secret-key"));
        when(clock.now()).thenReturn(Instant.parse("2026-11-02T15:00:00Z"));
        t = fixtures.provision("rtkflow");
        api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"PIPE1\",\"fullName\":\"Costura 1\"}"), "$.id");
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        UUID studentId = UUID.fromString(api.createUser(admin, "alumna"));
        enrol(admin, teacherId, "teacher");
        enrol(admin, studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        sectionId = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Semana 1\"}"), "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        superuser(j -> j.update("INSERT INTO tenant_quota(tenant_id, meetings_enabled) VALUES (?, true) "
                + "ON CONFLICT (tenant_id) DO UPDATE SET meetings_enabled = true", t.tenantId()));
        eventId = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", MEETING), "$.id");
        meetingId = UUID.randomUUID();
        superuser(j -> j.update("UPDATE event SET meeting_id = ? WHERE id = ?", meetingId, UUID.fromString(eventId)));
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T15:05:00Z"));
    }

    @AfterEach
    void cleanUp() {
        for (String k : SettingKeys.REALTIMEKIT) settings.clear(rootId, k);
        if (t == null) return;
        superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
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

    private Map<String, Object> recording(UUID rtkRecordingId) {
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        superuser(j -> rows.addAll(j.queryForList("SELECT * FROM event_recording WHERE rtk_recording_id = ?", rtkRecordingId)));
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    private String webhook(UUID recording, String status, String extra) {
        return """
                {"event":"recording.statusUpdate","meeting":{"id":"%s","title":"Clase en vivo"},
                 "recording":{"id":"%s","status":"%s"%s}}""".formatted(meetingId, recording, status, extra);
    }

    private void deliver(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        var res = mvc.post().uri("/api/webhooks/realtimekit").header("Host", "api.aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON)
                .content(body).header("rtk-signature", rtk.sign(body)).exchange();
        assertThat(res).hasStatusOk();
    }

    private static void awaitTrue(BooleanSupplier condition, String what) {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("no ocurrió a tiempo: " + what);
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    @Test
    void uploadedWebhookImportsThenTeacherPublishesAHiddenDraft() {
        UUID rtkRecording = UUID.randomUUID();
        String inboxKey = t.tenantId() + "/" + eventId + "/clase_abc.mp4";
        storage.putIn(INBOX, inboxKey, "application/octet-stream", new byte[] {1, 2, 3, 4});

        // 1. el motor de grabación avisa; 2. la cola real importa sola, sin que el test toque la fila
        deliver(webhook(rtkRecording, "RECORDING", ",\"startedTime\":\"2026-11-03T15:00:05Z\""));
        deliver(webhook(rtkRecording, "UPLOADING", ""));
        deliver(webhook(rtkRecording, "UPLOADED", ",\"outputFileName\":\"clase_abc.mp4\",\"fileSize\":4,\"duration\":3599,"
                + "\"startedTime\":\"2026-11-03T15:00:05Z\",\"stoppedTime\":\"2026-11-03T16:00:04Z\""));
        awaitTrue(() -> "READY".equals(recording(rtkRecording).get("status")), "la grabación llega a READY por la cola real");

        Map<String, Object> row = recording(rtkRecording);
        UUID assetId = (UUID) row.get("asset_id");
        assertThat(assetId).isNotNull();
        assertThat(row.get("error")).isNull();
        assertThat(row.get("published_item_id")).isNull();
        // el objeto se movió: ya no está en la bandeja y vive en el almacén principal bajo la clave canónica
        assertThat(storage.existsIn(INBOX, inboxKey)).as("la bandeja queda vacía").isFalse();
        String[] key = new String[1];
        superuser(j -> key[0] = j.queryForObject("SELECT storage_key FROM asset WHERE id = ?", String.class, assetId));
        assertThat(key[0]).matches("t/" + t.tenantId() + "/prv/\\d{4}/" + assetId);
        assertThat(storage.exists(key[0])).isTrue();
        assertThat(storage.bytes(key[0])).containsExactly(1, 2, 3, 4);

        // 3. el docente la publica en el curso (lo único que hace por HTTP tras el webhook)
        UUID recordingId = (UUID) row.get("id");
        var published = api.post(teacher, "/api/tenant/events/" + eventId + "/recordings/" + recordingId + "/publish",
                "{\"sectionId\":\"%s\",\"title\":\"Clase 1\"}".formatted(sectionId));
        assertThat(published).hasStatus(201);
        String itemId = TenantApi.json(published, "$.itemId");
        assertThat(recording(rtkRecording).get("published_item_id")).isEqualTo(UUID.fromString(itemId));

        // 4. el ítem queda en BORRADOR: el docente lo ve, el alumno no (aunque la sección esté publicada)
        String material = "/api/tenant/courses/" + courseId + "/material";
        assertThat(TenantApi.<List<Object>>json(api.get(teacher, material), "$.sections[*].items[?(@.id=='" + itemId + "')].status"))
                .containsExactly("DRAFT");
        assertThat(TenantApi.<List<Object>>json(api.get(student, material + "?view=student"), "$.sections[?(@.id=='" + sectionId + "')].items[*].id"))
                .as("el alumno no ve el vídeo hasta que el docente publica el ítem").isEmpty();
    }

    @Test
    void eventWithUnitPublishesTheRecordingForStudentsBySelf() {
        // un evento de la unidad «Semana 1»: al quedar READY la grabación se publica sola, sin que el docente pulse nada
        String unitEvent = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events",
                MEETING.replace("\"meetingProvider\"", "\"section\":{\"sectionId\":\"" + sectionId + "\"},\"meetingProvider\"")), "$.id");
        meetingId = UUID.randomUUID();
        superuser(j -> j.update("UPDATE event SET meeting_id = ? WHERE id = ?", meetingId, UUID.fromString(unitEvent)));
        UUID rtkRecording = UUID.randomUUID();
        storage.putIn(INBOX, t.tenantId() + "/" + unitEvent + "/auto.mp4", "application/octet-stream", new byte[] {5, 6, 7});

        deliver(webhook(rtkRecording, "UPLOADED", ",\"outputFileName\":\"auto.mp4\",\"fileSize\":3,\"duration\":90,"
                + "\"startedTime\":\"2026-11-03T15:00:05Z\",\"stoppedTime\":\"2026-11-03T15:01:35Z\""));
        awaitTrue(() -> recording(rtkRecording).get("published_item_id") != null, "la grabación se publica sola");

        UUID itemId = (UUID) recording(rtkRecording).get("published_item_id");
        assertThat(recording(rtkRecording).get("status")).isEqualTo("READY");
        String material = "/api/tenant/courses/" + courseId + "/material";
        assertThat(TenantApi.<List<Object>>json(api.get(student, material + "?view=student"), "$.sections[?(@.id=='" + sectionId + "')].items[*].id"))
                .as("el alumno ve el vídeo en la unidad").contains(itemId.toString());
    }
}
