package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.PlatformRoot;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** MaterialFlowSupport + VIDEO_SERVICE configurado contra FakeVideoService. Cada subclase lleva @Import(MaterialFlowSupport.MemoryStorage.class). */
abstract class VideoServiceFlowSupport extends MaterialFlowSupport {

    static final String WEBHOOK_URI = "/api/webhooks/video-service";
    static final String API_HOST = "api.aulasvirtuales.cloud";

    @Autowired PlatformSettings settings;

    final FakeVideoService service = FakeVideoService.get();
    UUID rootId;

    @BeforeEach
    void configureVideoService() {
        service.reset();
        rootId = PlatformRoot.rootId(dataSource);
        VideoServiceTestSettings.configure(settings, rootId, service.baseUrl());
        setVideoProvider(MediaProvider.VIDEO_SERVICE);   // las pruebas de VIDEO_SERVICE dan por hecho que la institución lo tiene asignado
    }

    @AfterEach
    void clearVideoService() { VideoServiceTestSettings.clear(settings, rootId); }

    /** Instituciones cuyos vídeos VIDEO_SERVICE se borran al terminar (la de la prueba siempre; añadir las que cree cada test). */
    final List<UUID> serviceTenants = new ArrayList<>();

    /**
     * Borra los ítems y vídeos VIDEO_SERVICE que dejó la prueba: la guarda «project-in-use» de la consola recorre todas las instituciones
     * y, si quedaran, PlatformVideoServiceControllerTest dependería del orden de ejecución.
     */
    @AfterEach
    void deleteServiceVideos() {
        if (t != null) serviceTenants.add(t.tenantId());
        for (UUID tenant : serviceTenants) {
            tenantSql(tenant, jdbc -> {
                jdbc.update("DELETE FROM course_item WHERE video_id IN (SELECT id FROM media_video WHERE provider = 'VIDEO_SERVICE')");
                jdbc.update("DELETE FROM media_video WHERE provider = 'VIDEO_SERVICE'");
            });
        }
        serviceTenants.clear();
    }

    MvcTestResult requestServiceVideo(String token, String sectionId, String filename, long size) {
        return requestServiceVideo(token, sectionId, filename, size, null);
    }

    MvcTestResult requestServiceVideo(String token, String sectionId, String filename, long size, Integer durationSeconds) {
        String duration = durationSeconds == null ? "" : ",\"durationSeconds\":" + durationSeconds;
        return api.post(token, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"%s\",\"sizeBytes\":%d,\"contentType\":\"video/mp4\"%s}".formatted(sectionId, filename, size, duration));
    }

    /** Pide la subida como lo hace el navegador y devuelve el id del ítem creado. */
    String serviceVideoItem(String sectionId, String filename, long size) {
        var r = requestServiceVideo(teacher, sectionId, filename, size);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.itemId");
    }

    /** PUT al bucket del fake (tamaño declarado) y {@code POST …/video-upload/complete} del docente. */
    MvcTestResult completeServiceVideo(String itemId) { return completeServiceVideo(itemId, null); }

    MvcTestResult completeServiceVideo(String itemId, Integer durationSeconds) {
        service.simulateUpload(serviceIdOf(itemId));
        return completeServiceVideoWithoutUpload(itemId, durationSeconds);
    }

    /** {@code complete} sin PUT previo (el fake responde 409 UPLOAD_NOT_FOUND); con {@code service.simulateUpload(id, bytes)} se fija otro tamaño. */
    MvcTestResult completeServiceVideoWithoutUpload(String itemId, Integer durationSeconds) {
        return api.post(teacher, "/api/tenant/items/" + itemId + "/video-upload/complete",
                durationSeconds == null ? "{}" : "{\"durationSeconds\":" + durationSeconds + "}");
    }

    /** Id del vídeo en el servicio (vid_…) del ítem. */
    String serviceIdOf(String itemId) { return videoField(itemId, "externalId"); }

    String videoStatusOf(String itemId) { return videoField(itemId, "status"); }

    /** Our own id of the item's video. */
    String ownVideoIdOf(String itemId) { return videoField(itemId, "videoId"); }

    long videoBytesUsed() { return ((Number) quota("videoBytesUsed")).longValue(); }

    boolean deletionQueued(String serviceId) {
        return new JdbcTemplate(dataSource).queryForObject("SELECT count(*) FROM media_remote_deletion WHERE external_id = ?", Integer.class,
                serviceId) == 1;
    }

    private String videoField(String itemId, String field) {
        List<Object> values = TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + itemId + "')].video." + field);
        return values.get(0).toString();
    }

    /** POST firmado al webhook como lo haría el servicio; {@code bodyMutator} altera el cuerpo ANTES de firmarlo (null = tal cual). */
    MvcTestResult postWebhook(String event, String videoId, UnaryOperator<String> bodyMutator) {
        String body = service.webhookBody(videoId, event);
        if (bodyMutator != null) body = bodyMutator.apply(body);
        long ts = Instant.now().getEpochSecond();
        return postWebhookRaw(body, Long.toString(ts), FakeVideoService.sign(FakeVideoService.WEBHOOK_SECRET, ts, body), event);
    }

    /** POST al webhook con cabeceras a mano (null = cabecera ausente). */
    MvcTestResult postWebhookRaw(String body, String timestamp, String signature) { return postWebhookRaw(body, timestamp, signature, null); }

    MvcTestResult postWebhookRaw(String body, String timestamp, String signature, String event) {
        var req = mvc.post().uri(URI.create(WEBHOOK_URI)).header("Host", API_HOST).contentType(MediaType.APPLICATION_JSON)
                .content(body.getBytes(StandardCharsets.UTF_8));
        if (event != null) req = req.header("X-Video-Event", event);
        if (timestamp != null) req = req.header("X-Video-Timestamp", timestamp);
        if (signature != null) req = req.header("X-Video-Signature", signature);
        return req.exchange();
    }
}
