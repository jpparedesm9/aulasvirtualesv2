package cloud.aulasvirtuales.lms.support;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfig;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConnectionTester;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceProperties;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import com.kiwikoders.video.VideoServiceClient;
import com.kiwikoders.video.VideoServiceException;
import com.kiwikoders.video.Webhooks;
import com.kiwikoders.video.model.CreateUploadRequest;
import com.kiwikoders.video.model.CreateUploadResult;
import com.kiwikoders.video.model.StorageProfile;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Humo del fake: lo recorre el cliente del SDK (el mismo que usa el backend) y las constantes pasan los validadores de ajustes. */
class FakeVideoServiceTest extends AbstractIntegrationTest {

    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired Videos videos;
    @Autowired VideoServiceConnectionTester tester;

    final FakeVideoService fake = FakeVideoService.get();
    VideoServiceClients clients;
    VideoServiceClient client;
    VideoServiceConfig config;
    UUID rootId;

    @BeforeEach
    void setUp() {
        fake.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        clients = new VideoServiceClients(new VideoServiceProperties("https://api.example.test", Duration.ofSeconds(2), Duration.ofSeconds(5),
                Duration.ofHours(2), null, null, null));
        config = new VideoServiceConfig(fake.baseUrl(), fake.baseUrl() + "/delivery", FakeVideoService.PROJECT_ID, FakeVideoService.API_KEY,
                FakeVideoService.PLAYBACK_SECRET, FakeVideoService.WEBHOOK_SECRET, "", "", "");
        client = clients.forConfig(config);
    }

    @AfterEach
    void tearDown() {
        VideoServiceTestSettings.clear(settings, rootId);
        clients.close();
    }

    /** El cuerpo que envía MediaService (sin perfil ni análisis). */
    private static CreateUploadRequest upload(String external, String tenant, String title, String filename, long size, Double durationSec) {
        var b = CreateUploadRequest.builder(filename, size, "video/mp4").externalId(external).collection(tenant).title(title)
                .metadata(Map.of("tenantId", tenant, "itemId", UUID.randomUUID().toString())).retainOriginal(true).autoProcess(true)
                .uploadTtlSec(86400);
        if (durationSec != null) b.durationSec(durationSec);
        return b.build();
    }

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
    void createGetCompleteRenewAndDeleteThroughTheSdkClient() throws Exception {
        String external = UUID.randomUUID().toString();
        String tenant = UUID.randomUUID().toString();
        CreateUploadResult created = client.createUpload(upload(external, tenant, "Clase 1", "clase.mp4", 1, 90.5));
        assertThat(created.created()).isTrue();
        assertThat(created.statusUrl()).isEqualTo("/v1/videos/" + created.id());
        String id = created.id();
        assertThat(id).matches("^vid_[0-9A-HJKMNP-TV-Z]{26}$");
        var grant = created.upload();
        assertThat(grant.protocol()).isEqualTo("s3-put");
        assertThat(grant.method()).isEqualTo("PUT");
        assertThat(grant.headers()).containsEntry("content-type", "video/mp4");
        assertThat(grant.maxBytes()).isEqualTo(1);
        assertThat(grant.expiresAt()).isNotNull();
        assertThat(grant.toString()).doesNotContain("/bucket/");
        assertThat(fake.lastCreateBody().orElseThrow().path("durationSec").asDouble()).isEqualTo(90.5);

        var awaiting = client.getVideo(id);
        assertThat(awaiting.status()).isEqualTo("awaiting_upload");
        assertThat(awaiting.externalId()).isEqualTo(external);
        assertThat(awaiting.upload().expiresAt()).isNotNull();
        assertThat(awaiting.analysis()).isNull();

        var renewed = client.renewUpload(id);
        assertThat(renewed.url()).isNotBlank();
        assertThat(renewed.maxBytes()).isEqualTo(1);

        HttpResponse<Void> put = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(grant.url()))
                .header("Content-Type", "video/mp4").PUT(HttpRequest.BodyPublishers.ofString("x")).build(), HttpResponse.BodyHandlers.discarding());
        assertThat(put.statusCode()).isEqualTo(200);
        assertThat(fake.requests().stream().filter(r -> r.path().startsWith("/bucket/")).allMatch(r -> r.body().equals("(1 bytes)"))).isTrue();
        assertThat(fake.video(id).orElseThrow().uploaded).isTrue();

        var started = client.completeUpload(id, null);                   // tras el PUT del tamaño declarado
        assertThat(started.started()).isTrue();
        assertThat(started.status()).isEqualTo("processing");
        assertThat(started.video()).isNull();
        fake.setStatus(id, "ready", 90.5, 1234L);
        var ready = client.getVideo(id);
        assertThat(ready.status()).isEqualTo("ready");
        assertThat(ready.durationSec()).isEqualTo(90.5);
        assertThat(ready.bytes()).isEqualTo(1234L);
        var again = client.completeUpload(id, null);                     // idempotente: 200 con la vista
        assertThat(again.started()).isFalse();
        assertThat(again.status()).isEqualTo("ready");

        var origins = client.setAllowedOrigins(List.of("https://*.aulas.test", "https://aulas.test"));
        assertThat(origins.max()).isEqualTo(50);
        assertThat(client.getAllowedOrigins().origins()).containsExactly("https://*.aulas.test", "https://aulas.test");
        assertThat(client.listStorageProfiles()).extracting(StorageProfile::name).containsExactly("r2-test");

        assertThat(client.deleteVideo(id, true).deleted()).isTrue();
        assertThat(fake.video(id)).isEmpty();
        assertThat(fake.count("DELETE", "/v1/videos/" + id)).isEqualTo(1);
        assertThat(fake.requests().stream().anyMatch(r -> "deleteFiles=true".equals(r.query()))).isTrue();
        var gone = org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> client.deleteVideo(id, true));
        assertThat(gone.status()).isEqualTo(404);
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> client.getVideo(id)).status()).isEqualTo(404);
    }

    @Test
    void analysisThroughTheSdkClient() {
        String id = fake.register(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> client.getAnalysis(id, 1)).status()).isEqualTo(404);
        fake.setAnalysis(id, "running", 1);
        var notReady = org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> client.getAnalysis(id, 1));
        assertThat(notReady.status()).isEqualTo(409);
        assertThat(notReady.code()).isEqualTo("ANALYSIS_NOT_READY");
        assertThat(client.getVideo(id).analysis().status()).isEqualTo("running");

        fake.setKnowledge(id, 1, "{}", "", "# md");
        var a = client.getAnalysis(id, 1);
        assertThat(a.status()).isEqualTo("ready");
        assertThat(a.arev()).isEqualTo(1);
        assertThat(a.id()).isNotBlank();
        assertThat(a.artifacts().knowledge()).contains("/artifacts/" + id + "/knowledge.json");
        assertThat(a.artifacts().chunks()).contains("/artifacts/" + id + "/chunks.jsonl");
        assertThat(a.artifacts().markdown()).contains("/artifacts/" + id + "/knowledge.md");
        assertThat(a.toString()).doesNotContain("/artifacts/");
        assertThat(client.getVideo(id).analysis().arev()).isEqualTo(1);
    }

    @Test
    void createUploadReplayWithoutUploadBlockIsAProviderError() {
        VideoServiceTestSettings.configure(settings, rootId, fake.baseUrl());
        UUID videoId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        String id = fake.register(videoId.toString(), tenantId.toString());     // ya avanzó (ready): la repetición no trae «upload»
        assertThat(client.createUpload(upload(videoId.toString(), tenantId.toString(), "Vídeo", "clase.mp4", 1000, null)).upload()).isNull();

        assertThatThrownBy(() -> videos.createRemoteUpload(videoId, tenantId, UUID.randomUUID(), "Vídeo", "clase.mp4", 1000, "video/mp4", null))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.MEDIA_PROVIDER_ERROR));
        assertThat(fake.video(id)).isPresent();
    }

    @Test
    void completeNeedsTheObjectWithTheDeclaredSize() throws Exception {
        String t = UUID.randomUUID().toString();
        CreateUploadResult g = client.createUpload(upload(UUID.randomUUID().toString(), t, "C", "c.mp4", 4, null));
        var e = org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> client.completeUpload(g.id(), null));
        assertThat(e.status()).isEqualTo(409);
        assertThat(e.code()).isEqualTo("UPLOAD_NOT_FOUND");
        assertThat(fake.video(g.id()).orElseThrow().status).isEqualTo("awaiting_upload");   // sin cambios: se puede reintentar

        HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(g.upload().url())).header("Content-Type", "video/mp4")
                .PUT(HttpRequest.BodyPublishers.ofString("xx")).build(), HttpResponse.BodyHandlers.discarding());   // 2 bytes ≠ 4
        e = org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> client.completeUpload(g.id(), null));
        assertThat(e.status()).isEqualTo(422);
        assertThat(e.code()).isEqualTo("UPLOAD_SIZE_MISMATCH");
        var v = client.getVideo(g.id());
        assertThat(v.status()).isEqualTo("failed");
        assertThat(v.error().code()).isEqualTo("UPLOAD_SIZE_MISMATCH");
    }

    @Test
    void invalidUrlOrKeyIsConfigInvalidWithAFixedMessage() {
        String badKey = "vp_secreto_de_prueba_AAAAAAAAAAAA\r\nX-Inyectada: 1";
        VideoServiceConfig withBadKey = new VideoServiceConfig(fake.baseUrl(), fake.baseUrl() + "/delivery", FakeVideoService.PROJECT_ID, badKey,
                FakeVideoService.PLAYBACK_SECRET, "", "", "", "");
        VideoServiceConfig withBadUrl = new VideoServiceConfig("http://host interno.example/api", fake.baseUrl() + "/delivery",
                FakeVideoService.PROJECT_ID, FakeVideoService.API_KEY, FakeVideoService.PLAYBACK_SECRET, "", "", "", "");
        for (VideoServiceConfig bad : List.of(withBadKey, withBadUrl)) {
            var e = org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> clients.forConfig(bad));
            assertThat(e.status()).isZero();
            assertThat(e.code()).isEqualTo("CONFIG_INVALID");
            assertThat(e.getMessage()).doesNotContain("secreto").doesNotContain("interno").doesNotContain(FakeVideoService.API_KEY);
            var r = tester.test(bad);
            assertThat(r.ok()).isFalse();
            assertThat(r.step()).isEqualTo("auth");
            assertThat(r.message()).isEqualTo("La URL o la clave API del servicio de vídeo no son válidas");
        }
        assertThat(fake.requests()).isEmpty();
    }

    @Test
    void noRetriesInTheSdkAndOurUserAgentReachesTheService() {
        fake.failWith("GET", "/v1/allowed-origins", 503, "UNAVAILABLE");
        var e = org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> client.getAllowedOrigins());
        assertThat(e.status()).isEqualTo(503);
        assertThat(fake.count("GET", "/v1/allowed-origins")).isEqualTo(1);           // maxRetries(0): AV reintenta en sus colas
        assertThat(fake.requests()).singleElement().satisfies(r -> assertThat(r.userAgent()).endsWith(" aulasvirtuales-backend")
                .startsWith("kiwikoders-video-sdk-java/"));
    }

    @Test
    void aMalformedSuccessfulResponseIsInvalidResponse() {
        String id = fake.register(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        fake.respondRaw("GET", "/v1/videos/" + id, 200, "{\"id\": roto");
        var e = org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> clients.call(config, c -> c.getVideo(id)));
        assertThat(e.status()).isZero();
        assertThat(e.code()).isEqualTo("INVALID_RESPONSE");
        fake.respondRaw("GET", "/v1/videos/" + id, 200, "null");                  // 2xx sin vista: tampoco vale
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> clients.call(config, c -> c.getVideo(id))).code())
                .isEqualTo("INVALID_RESPONSE");
    }

    @Test
    void errorCodesFromTheBodyAreSanitisedAndContractCodesPassThrough() {
        String id = fake.register(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String path = "/v1/videos/" + id;
        for (String bad : new String[] {"a b<script>", "x".repeat(65), ""}) {
            fake.respondRaw("GET", path, 422, "{\"error\":{\"code\":\"" + bad + "\",\"message\":\"m\"}}");
            var e = org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> clients.call(config, c -> c.getVideo(id)));
            assertThat(e.status()).isEqualTo(422);
            assertThat(e.code()).isEqualTo("HTTP_422");
            assertThat(e.getCause()).isNull();
        }
        fake.respondRaw("GET", path, 409, "{\"error\":{\"code\":\"UPLOAD_NOT_FOUND\",\"message\":\"m\"}}");
        var ok = org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class, () -> clients.call(config, c -> c.getVideo(id)));
        assertThat(ok.status()).isEqualTo(409);
        assertThat(ok.code()).isEqualTo("UPLOAD_NOT_FOUND");
    }

    @Test
    void failWithComesBeforeTheKeyAndWebhookSignaturesVerify() {
        fake.failWith("POST", "/v1/videos", 429, "RATE_LIMITED");
        VideoServiceConfig wrongKey = new VideoServiceConfig(fake.baseUrl(), fake.baseUrl(), FakeVideoService.PROJECT_ID, "vp_otra_clave_AAAAAAAAAAAAAAAAAAAAAAAA",
                "", "", "", "", "");
        var e = org.junit.jupiter.api.Assertions.assertThrows(VideoServiceException.class,
                () -> clients.forConfig(wrongKey).createUpload(upload(UUID.randomUUID().toString(), "t", "T", "a.mp4", 1, null)));
        assertThat(e.status()).isEqualTo(429);
        assertThat(e.code()).isEqualTo("RATE_LIMITED");

        String body = fake.webhookBody("vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W", "video.upload_completed");
        long ts = System.currentTimeMillis() / 1000;
        assertThat(Webhooks.verify(FakeVideoService.WEBHOOK_SECRET, Long.toString(ts), body.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                FakeVideoService.sign(FakeVideoService.WEBHOOK_SECRET, ts, body), ts, 300)).isTrue();
    }
}
