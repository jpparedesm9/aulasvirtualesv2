package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatusChanged;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Webhook del servicio de vídeo (spec VIDEO_SERVICE §2.7/§3.4): HMAC sobre bytes crudos y solo como aviso para releer por API. */
@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class VideoServiceWebhookFlowTest extends VideoServiceFlowSupport {

    @Autowired ApplicationEvents events;

    long readyEvents() { return events.stream(VideoStatusChanged.class).filter(e -> e.status().name().equals("READY")).count(); }

    long reads(String vid) { return service.count("GET", "/v1/videos/" + vid); }

    String column(String vid, String column) {
        AtomicReference<String> out = new AtomicReference<>();
        tenantSql(jdbc -> out.set(jdbc.queryForObject("SELECT " + column + "::text FROM media_video WHERE external_id = ?", String.class, vid)));
        return out.get();
    }

    /** Firma con el primer hex SIEMPRE distinto del válido. */
    static String tampered(String signature) {
        char c = signature.charAt(7);
        return signature.substring(0, 7) + (c == '0' ? '1' : '0') + signature.substring(8);
    }

    MvcTestResult signed(String body, long ts) {
        return postWebhookRaw(body, Long.toString(ts), FakeVideoService.sign(FakeVideoService.WEBHOOK_SECRET, ts, body), "video.ready");
    }

    static void assertEmpty401(MvcTestResult r) throws Exception {
        assertThat(r).hasStatus(401);
        assertThat(r.getResponse().getContentAsString()).isEmpty();
    }

    @Test
    void missingHeaders401() throws Exception {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "ready", 10.0, 100L);
        String body = service.webhookBody(vid, "video.ready");
        long ts = Instant.now().getEpochSecond();
        String sig = FakeVideoService.sign(FakeVideoService.WEBHOOK_SECRET, ts, body);
        assertEmpty401(postWebhookRaw(body, null, sig));
        assertEmpty401(postWebhookRaw(body, Long.toString(ts), null));
        assertEmpty401(postWebhookRaw(body, null, null));
        assertThat(reads(vid)).isZero();
        assertThat(videoStatusOf(item)).isEqualTo("CREATED");
    }

    @Test
    void badSignature401() throws Exception {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "ready", 10.0, 100L);
        String body = service.webhookBody(vid, "video.ready");
        long ts = Instant.now().getEpochSecond();
        String sig = FakeVideoService.sign(FakeVideoService.WEBHOOK_SECRET, ts, body);
        assertEmpty401(postWebhookRaw(body, Long.toString(ts), tampered(sig)));
        assertEmpty401(postWebhookRaw(body.replace(":", ": "), Long.toString(ts), sig));            // cuerpo reserializado
        assertEmpty401(postWebhookRaw(body, Long.toString(ts), FakeVideoService.sign("otro-secreto", ts, body)));
        settings.clear(rootId, SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET);                             // sin secreto no se acepta nada
        assertEmpty401(postWebhookRaw(body, Long.toString(ts), sig));
        assertThat(reads(vid)).isZero();
        assertThat(videoStatusOf(item)).isEqualTo("CREATED");
    }

    @Test
    void staleTimestamp401() throws Exception {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "ready", 10.0, 100L);
        String body = service.webhookBody(vid, "video.ready");
        assertEmpty401(signed(body, Instant.now().getEpochSecond() - 301));
        assertEmpty401(signed(body, Instant.now().getEpochSecond() + 301));
        assertThat(reads(vid)).isZero();
        assertThat(signed(body, Instant.now().getEpochSecond() - 200)).hasStatusOk();                  // dentro de la ventana
        assertThat(videoStatusOf(item)).isEqualTo("READY");
    }

    @Test
    void bodyOver64Kb401() throws Exception {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "ready", 10.0, 100L);
        String base = service.webhookBody(vid, "video.ready");
        String head = base.substring(0, base.length() - 1) + ",\"x\":\"";
        String big = head + "a".repeat(64 * 1024 + 1 - head.length() - 2) + "\"}";
        assertThat(big.getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSize(64 * 1024 + 1);
        assertEmpty401(signed(big, Instant.now().getEpochSecond()));
        assertThat(reads(vid)).isZero();
        String fits = head + "a".repeat(64 * 1024 - head.length() - 2) + "\"}";                       // exactamente 64 KB: pasa
        assertThat(signed(fits, Instant.now().getEpochSecond())).hasStatusOk();
        assertThat(videoStatusOf(item)).isEqualTo("READY");
    }

    @Test
    void unknownVideo200WithoutFetch() {
        assertThat(postWebhook("video.ready", "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W", null)).hasStatusOk();   // válido pero de nadie
        assertThat(postWebhook("video.ready", "../../x", null)).hasStatusOk();                         // id con forma inválida
        String notJson = "esto no es json";
        long ts = Instant.now().getEpochSecond();
        assertThat(postWebhookRaw(notJson, Long.toString(ts), FakeVideoService.sign(FakeVideoService.WEBHOOK_SECRET, ts, notJson))).hasStatusOk();
        assertThat(service.count("GET", "/v1/videos/*")).isZero();
    }

    @Test
    void readyPublishesEventOnce() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "ready", 12.6, 5_000L);
        for (int i = 0; i < 3; i++) assertThat(postWebhook("video.ready", vid, null)).hasStatusOk();
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(column(vid, "duration_seconds")).isEqualTo("13");
        assertThat(column(vid, "size_bytes")).isEqualTo("5000");
        assertThat(readyEvents()).isEqualTo(1);
        assertThat(reads(vid)).isEqualTo(1);                                       // READY: los avisos repetidos no releen
    }

    @Test
    void readyThenUploadCompletedOutOfOrderKeepsReady() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "ready", 12.0, 5_000L);
        assertThat(postWebhook("video.ready", vid, null)).hasStatusOk();
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        service.setStatus(vid, "processing", null, null);                          // aviso viejo y una API que diría «processing»
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET updated_at = now() - interval '1 hour' WHERE external_id = ?", vid));
        assertThat(postWebhook("video.upload_completed", vid, null)).hasStatusOk();
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(readyEvents()).isEqualTo(1);
    }

    @Test
    void uploadFailedSetsErrorCode() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "failed", null, null);
        service.setError(vid, "UPLOAD_EXPIRED");
        assertThat(postWebhook("video.upload_failed", vid, null)).hasStatusOk();
        assertThat(videoStatusOf(item)).isEqualTo("FAILED");
        assertThat(column(vid, "error")).isEqualTo("UPLOAD_EXPIRED");
    }

    @Test
    void analysisReadyStoresArev() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "ready", 12.0, 5_000L);
        service.setAnalysis(vid, "running", 2);
        assertThat(postWebhook("video.ready", vid, null)).hasStatusOk();
        assertThat(column(vid, "analysis_status")).isEqualTo("running");
        service.setAnalysis(vid, "ready", 2);
        assertThat(postWebhook("video.analysis_ready", vid, null)).hasStatusOk();   // READY no frena los avisos de análisis
        assertThat(column(vid, "analysis_status")).isEqualTo("ready");
        assertThat(column(vid, "analysis_arev")).isEqualTo("2");
        assertThat(reads(vid)).isEqualTo(2);
        assertThat(postWebhook("video.analysis_ready", vid, null)).hasStatusOk();   // ya ready con ese arev: no se relee
        assertThat(reads(vid)).isEqualTo(2);
        service.setAnalysis(vid, "ready", 3);
        assertThat(postWebhook("video.analysis_ready", vid, null)).hasStatusOk();   // arev nuevo: sí
        assertThat(column(vid, "analysis_arev")).isEqualTo("3");
        assertThat(reads(vid)).isEqualTo(3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void tenantIsolation() {
        String mine = serviceVideoItem(section("Vídeos"), "mio.mp4", 10);
        TestFixtures.ProvisionedTenant other = fixtures.provision("vsw");
        serviceTenants.add(other.tenantId());
        setVideoProvider(other.tenantId(), MediaProvider.VIDEO_SERVICE);
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        String otherCourse = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses", "{\"shortName\":\"VSW\",\"fullName\":\"Otro\"}"), "$.id");
        String otherSection = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"S\"}"), "$.id");
        String otherItem = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses/" + otherCourse + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"suyo.mp4\",\"sizeBytes\":10,\"contentType\":\"video/mp4\"}".formatted(otherSection)), "$.itemId");
        String otherVid = ((List<Object>) TenantApi.json(otherApi.get(otherAdmin, "/api/tenant/courses/" + otherCourse + "/material"),
                "$.sections[*].items[?(@.id=='" + otherItem + "')].video.externalId")).get(0).toString();

        service.setStatus(otherVid, "ready", 10.0, 100L);
        service.setStatus(serviceIdOf(mine), "ready", 10.0, 100L);
        assertThat(postWebhook("video.ready", otherVid, null)).hasStatusOk();
        assertThat(videoStatusOf(mine)).isEqualTo("CREATED");
        assertThat(((List<Object>) TenantApi.json(otherApi.get(otherAdmin, "/api/tenant/courses/" + otherCourse + "/material"),
                "$.sections[*].items[?(@.id=='" + otherItem + "')].video.status")).get(0)).isEqualTo("READY");
    }

    @Test
    void noRereadWithin10s() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "processing", null, null);
        assertThat(postWebhook("video.upload_completed", vid, null)).hasStatusOk();   // aún CREATED: se relee
        assertThat(videoStatusOf(item)).isEqualTo("PROCESSING");
        assertThat(reads(vid)).isEqualTo(1);
        for (int i = 0; i < 3; i++) assertThat(postWebhook("video.upload_completed", vid, null)).hasStatusOk();
        assertThat(reads(vid)).isEqualTo(1);                                           // releído hace < 10 s

        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET updated_at = now() - interval '11 seconds' WHERE external_id = ?", vid));
        service.setStatus(vid, "ready", 9.0, 900L);
        assertThat(postWebhook("video.ready", vid, null)).hasStatusOk();
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(reads(vid)).isEqualTo(2);
    }

    @Test
    void bodyStatusIsIgnored() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "processing", null, null);
        assertThat(postWebhook("video.ready", vid, b -> b.replace("\"status\":\"processing\"", "\"status\":\"ready\""))).hasStatusOk();
        assertThat(videoStatusOf(item)).isEqualTo("PROCESSING");
        assertThat(readyEvents()).isZero();
    }
}
