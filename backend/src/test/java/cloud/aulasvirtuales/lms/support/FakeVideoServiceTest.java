package cloud.aulasvirtuales.lms.support;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.internal.videoservice.CreateUploadRequest;
import cloud.aulasvirtuales.lms.media.internal.videoservice.UploadGrantView;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfig;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceHttpClient;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceProperties;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceSignatures;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

/** Humo del fake: lo recorre el cliente real (Task 3) y las constantes pasan los validadores de ajustes (Task 2). */
class FakeVideoServiceTest extends AbstractIntegrationTest {

    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;

    final FakeVideoService fake = FakeVideoService.get();
    VideoServiceHttpClient client;
    VideoServiceConfig config;
    UUID rootId;

    @BeforeEach
    void setUp() {
        fake.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        client = new VideoServiceHttpClient(new VideoServiceProperties("https://api.example.test", Duration.ofSeconds(2), Duration.ofSeconds(5),
                Duration.ofHours(2), Duration.ofMinutes(2), Duration.ofMinutes(10), null, null), JsonMapper.builder().build());
        config = new VideoServiceConfig(fake.baseUrl(), fake.baseUrl() + "/delivery", FakeVideoService.PROJECT_ID, FakeVideoService.API_KEY,
                FakeVideoService.PLAYBACK_SECRET, FakeVideoService.WEBHOOK_SECRET, "", "", "");
    }

    @AfterEach
    void tearDown() { VideoServiceTestSettings.clear(settings, rootId); }

    @Test
    void theConstantsPassThePlatformSettingValidators() {
        VideoServiceTestSettings.configure(settings, rootId, fake.baseUrl());
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.VIDEO_SERVICE_PROJECT_ID, FakeVideoService.PROJECT_ID)
                .containsEntry(SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL, fake.baseUrl() + "/delivery")
                .containsEntry(SettingKeys.VIDEO_SERVICE_API_KEY, FakeVideoService.API_KEY);
        VideoServiceTestSettings.clear(settings, rootId);
        assertThat(settings.fresh().values()).doesNotContainKey(SettingKeys.VIDEO_SERVICE_API_KEY);
    }

    @Test
    void createGetCompleteAndReadyThroughTheRealClient() throws Exception {
        String external = UUID.randomUUID().toString();
        String tenant = UUID.randomUUID().toString();
        UploadGrantView grant = client.createUpload(config, new CreateUploadRequest(external, tenant, "Clase 1", "clase.mp4", 1, "video/mp4",
                null, 90.5, tenant, UUID.randomUUID().toString(), false, null));
        assertThat(grant.videoId()).matches("^vid_[0-9A-HJKMNP-TV-Z]{26}$");
        assertThat(grant.headers()).containsEntry("content-type", "video/mp4");
        assertThat(grant.maxBytes()).isEqualTo(1);
        assertThat(fake.lastCreateBody().orElseThrow().path("durationSec").asDouble()).isEqualTo(90.5);

        var created = client.getVideo(config, grant.videoId()).orElseThrow();
        assertThat(created.status()).isEqualTo("awaiting_upload");
        assertThat(created.externalId()).isEqualTo(external);

        HttpResponse<Void> put = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(grant.url()))
                .header("Content-Type", "video/mp4").PUT(HttpRequest.BodyPublishers.ofString("x")).build(), HttpResponse.BodyHandlers.discarding());
        assertThat(put.statusCode()).isEqualTo(200);
        assertThat(fake.requests().stream().filter(r -> r.path().startsWith("/bucket/")).allMatch(r -> r.body().equals("(1 bytes)"))).isTrue();
        assertThat(fake.video(grant.videoId()).orElseThrow().uploaded).isTrue();

        assertThat(client.completeUpload(config, grant.videoId(), null).status()).isEqualTo("processing");   // tras el PUT del tamaño declarado
        fake.setStatus(grant.videoId(), "ready", 90.5, 1234L);
        var ready = client.getVideo(config, grant.videoId()).orElseThrow();
        assertThat(ready.status()).isEqualTo("ready");
        assertThat(ready.durationSec()).isEqualTo(90.5);
        assertThat(client.completeUpload(config, grant.videoId(), null).status()).isEqualTo("ready");   // idempotente

        client.putAllowedOrigins(config, List.of("https://*.aulas.test", "https://aulas.test"));
        assertThat(client.getAllowedOrigins(config)).containsExactly("https://*.aulas.test", "https://aulas.test");
        assertThat(client.listStorageProfiles(config)).containsExactly("r2-test");

        client.deleteVideo(config, grant.videoId());
        assertThat(fake.video(grant.videoId())).isEmpty();
        assertThat(fake.count("DELETE", "/v1/videos/" + grant.videoId())).isEqualTo(1);
        assertThat(fake.requests().stream().anyMatch(r -> "deleteFiles=true".equals(r.query()))).isTrue();
    }

    @Test
    void completeNeedsTheObjectWithTheDeclaredSize() throws Exception {
        String t = UUID.randomUUID().toString();
        UploadGrantView g = client.createUpload(config, new CreateUploadRequest(UUID.randomUUID().toString(), t, "C", "c.mp4", 4, "video/mp4",
                null, null, t, UUID.randomUUID().toString(), false, null));
        var e = org.junit.jupiter.api.Assertions.assertThrows(cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceException.class,
                () -> client.completeUpload(config, g.videoId(), null));
        assertThat(e.status()).isEqualTo(409);
        assertThat(e.code()).isEqualTo("UPLOAD_NOT_FOUND");
        assertThat(fake.video(g.videoId()).orElseThrow().status).isEqualTo("awaiting_upload");   // sin cambios: se puede reintentar

        HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(g.url())).header("Content-Type", "video/mp4")
                .PUT(HttpRequest.BodyPublishers.ofString("xx")).build(), HttpResponse.BodyHandlers.discarding());   // 2 bytes ≠ 4
        e = org.junit.jupiter.api.Assertions.assertThrows(cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceException.class,
                () -> client.completeUpload(config, g.videoId(), null));
        assertThat(e.status()).isEqualTo(422);
        assertThat(e.code()).isEqualTo("UPLOAD_SIZE_MISMATCH");
        var v = client.getVideo(config, g.videoId()).orElseThrow();
        assertThat(v.status()).isEqualTo("failed");
        assertThat(v.errorCode()).isEqualTo("UPLOAD_SIZE_MISMATCH");
    }

    @Test
    void failWithComesBeforeTheKeyAndWebhookSignaturesVerify() {
        fake.failWith("POST", "/v1/videos", 429, "RATE_LIMITED");
        VideoServiceConfig wrongKey = new VideoServiceConfig(fake.baseUrl(), fake.baseUrl(), FakeVideoService.PROJECT_ID, "vp_otra_clave_AAAAAAAAAAAAAAAAAAAAAAAA",
                "", "", "", "", "");
        var e = org.junit.jupiter.api.Assertions.assertThrows(cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceException.class,
                () -> client.createUpload(wrongKey, new CreateUploadRequest(UUID.randomUUID().toString(), "t", "T", "a.mp4", 1, "video/mp4", null, null,
                        "t", "i", false, null)));
        assertThat(e.status()).isEqualTo(429);
        assertThat(e.code()).isEqualTo("RATE_LIMITED");

        String body = fake.webhookBody("vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W", "video.upload_completed");
        long ts = System.currentTimeMillis() / 1000;
        assertThat(VideoServiceSignatures.verifyWebhook(FakeVideoService.WEBHOOK_SECRET, Long.toString(ts), body.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                FakeVideoService.sign(FakeVideoService.WEBHOOK_SECRET, ts, body), ts, 300)).isTrue();
    }
}
