package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/** Subida directa al servicio de vídeo (spec VIDEO_SERVICE §3.3): ticket, PUT al bucket, «completar» y «renovar». */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoServiceUploadFlowTest extends VideoServiceFlowSupport {

    MvcTestResult requestTyped(String token, String sectionId, String filename, String contentType, long size) {
        return api.post(token, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"%s\",\"sizeBytes\":%d,\"contentType\":\"%s\"}".formatted(sectionId, filename, size, contentType));
    }

    MvcTestResult renew(String token, String itemId) { return api.post(token, "/api/tenant/items/" + itemId + "/video-upload/renew", "{}"); }

    String videoColumn(String itemId, String column) {
        String videoId = itemVideo(itemId, "videoId").toString();
        AtomicReference<String> out = new AtomicReference<>();
        tenantSql(jdbc -> out.set(jdbc.queryForObject("SELECT " + column + "::text FROM media_video WHERE id = ?::uuid", String.class, videoId)));
        return out.get();
    }

    @Test
    void ticketCarriesProviderAndNoStore() throws Exception {
        String s = section("Vídeos");
        var r = requestServiceVideo(teacher, s, "Clase_1.mp4", 1_000);
        assertThat(r).hasStatus(201);
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(r).bodyJson().extractingPath("$.provider").isEqualTo("VIDEO_SERVICE");
        String itemId = TenantApi.json(r, "$.itemId");
        String vid = TenantApi.json(r, "$.videoId");
        assertThat(vid).matches("^vid_[0-9A-HJKMNP-TV-Z]{26}$");
        assertThat((String) TenantApi.json(r, "$.uploadUrl")).isEqualTo(service.baseUrl() + "/bucket/" + vid);
        assertThat(r).bodyJson().extractingPath("$.headers['content-type']").isEqualTo("video/mp4");
        assertThat(Instant.parse(TenantApi.json(r, "$.expiresAt"))).isAfter(Instant.now());
        assertThat(r).bodyJson().extractingPath("$.assetId").isNull();
        assertThat(r.getResponse().getContentAsString()).doesNotContain(FakeVideoService.API_KEY);

        assertThat(itemTitles(teacher, s)).containsExactly("Clase 1");
        assertThat(itemVideo(itemId, "provider")).isEqualTo("VIDEO_SERVICE");
        assertThat(serviceIdOf(itemId)).isEqualTo(vid);
        assertThat(videoStatusOf(itemId)).isEqualTo("CREATED");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("DRAFT");
        assertThat(videoBytesUsed()).isEqualTo(1_000);
        Instant reservation = Instant.ofEpochSecond(Long.parseLong(videoColumn(itemId, "extract(epoch FROM upload_expires_at)::bigint")));
        assertThat(reservation).isBetween(Instant.now().plusSeconds(86_400 - 120), Instant.now().plusSeconds(86_400 + 60));
    }

    @Test
    void createSendsExternalIdCollectionTitleAndAnalysis() {
        String s = section("Vídeos");
        var r = requestServiceVideo(teacher, s, "Clase_1.mp4", 1_000, 90);
        assertThat(r).hasStatus(201);
        String itemId = TenantApi.json(r, "$.itemId");
        JsonNode body = service.lastCreateBody().orElseThrow();
        assertThat(body.path("externalId").asString()).isEqualTo(itemVideo(itemId, "videoId").toString());
        assertThat(body.path("collection").asString()).isEqualTo(t.tenantId().toString());
        assertThat(body.path("title").asString()).isEqualTo("Clase 1");
        assertThat(body.path("source").path("upload").path("filename").asString()).isEqualTo("Clase_1.mp4");
        assertThat(body.path("source").path("upload").path("sizeBytes").asLong()).isEqualTo(1_000);
        assertThat(body.path("source").path("upload").path("contentType").asString()).isEqualTo("video/mp4");
        assertThat(body.path("durationSec").asDouble()).isEqualTo(90.0);
        assertThat(body.path("analysis").path("enabled").asBoolean()).isTrue();
        assertThat(body.path("metadata").path("tenantId").asString()).isEqualTo(t.tenantId().toString());
        assertThat(body.path("metadata").path("itemId").asString()).isEqualTo(itemId);
        assertThat(service.video(TenantApi.json(r, "$.videoId"))).isPresent();
    }

    @Test
    void createRetriesWithoutAnalysisOn403() {
        String s = section("Vídeos");
        service.rejectAnalysis(403, "ANALYSIS_NOT_ENABLED");
        assertThat(requestServiceVideo(teacher, s, "a.mp4", 10)).hasStatus(201);
        assertThat(service.count("POST", "/v1/videos")).isEqualTo(2);
        assertThat(service.lastCreateBody().orElseThrow().has("analysis")).isFalse();

        service.rejectAnalysis(501, "ANALYSIS_DISABLED");
        assertThat(requestServiceVideo(teacher, s, "b.mp4", 10)).hasStatus(201);
        assertThat(service.count("POST", "/v1/videos")).isEqualTo(4);
        assertThat(service.lastCreateBody().orElseThrow().has("analysis")).isFalse();
        // auditado como mucho una vez por hora: basta con que exista (pudo escribirlo otra prueba hace menos de una hora)
        assertThat(new JdbcTemplate(dataSource).queryForObject(
                "SELECT count(*) FROM platform_audit WHERE action = 'videoservice.analysis.unavailable'", Long.class)).isPositive();
    }

    @Test
    void contentTypeIsLowercased() {
        String s = section("Vídeos");
        var r = requestTyped(teacher, s, "CLASE.MOV", "Video/QuickTime;codecs=x", 10);
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.headers['content-type']").isEqualTo("video/quicktime");
        assertThat(service.lastCreateBody().orElseThrow().path("source").path("upload").path("contentType").asString()).isEqualTo("video/quicktime");
        assertThat(requestTyped(teacher, s, "c.mp4", "Video/MP4; codecs=avc1", 10)).hasStatus(201)
                .bodyJson().extractingPath("$.headers['content-type']").isEqualTo("video/mp4");
        assertThat(requestTyped(teacher, s, "c.mkv", "video/x-matroska", 10)).hasStatus(201);   // el servicio transcodifica cualquier formato
        assertThat(requestTyped(teacher, s, "c.mp4", "video/mp_4", 10)).hasStatus(422);   // la petición ya filtra el tipo
        assertThat(service.count("POST", "/v1/videos")).isEqualTo(3);
        assertThat(MaterialService.videoContentTypeForService(" VIDEO/X-MS-WMV ; a=b")).isEqualTo("video/x-ms-wmv");
        assertThatThrownBy(() -> MaterialService.videoContentTypeForService("video/mp_4")).isInstanceOfSatisfying(DomainException.class,
                e -> assertThat(e.code()).isEqualTo(ErrorCode.VIDEO_FORMAT_UNSUPPORTED));
        assertThatThrownBy(() -> MaterialService.videoContentTypeForService(null)).isInstanceOf(DomainException.class);
    }

    @Test
    void providerErrorOnCreateLeavesNothingBehind() {
        service.failWith("POST", "/v1/videos", 429, "UPLOAD_LIMIT_REACHED");
        String s = section("Vídeos");
        assertThat(requestServiceVideo(teacher, s, "clase.mp4", 10)).hasStatus(502).bodyJson().extractingPath("$.code").isEqualTo("MEDIA_PROVIDER_ERROR");
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(videoBytesUsed()).isZero();
    }

    /** ComputeHub blocks (suspended, turned off, cap reached) reach the teacher by name, and still leave nothing behind. */
    @Test
    void hubBlocksOnCreateAreReportedAndLeaveNothingBehind() {
        String s = section("Vídeos");
        for (var t : new Object[][] {{402, "TENANT_SUSPENDED", 503, "VIDEO_SERVICE_SUSPENDED"}, {403, "SERVICE_DISABLED", 503, "VIDEO_SERVICE_DISABLED"},
                {429, "BUDGET_EXCEEDED", 429, "VIDEO_SERVICE_BUDGET_EXCEEDED"}}) {
            service.clearFailures();
            service.failWith("POST", "/v1/videos", (Integer) t[0], (String) t[1]);
            assertThat(requestServiceVideo(teacher, s, "clase.mp4", 10)).as("%s", t[1]).hasStatus((Integer) t[2])
                    .bodyJson().extractingPath("$.code").isEqualTo(t[3]);
        }
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(videoBytesUsed()).isZero();
    }

    @Test
    void txFailureAfterCreateDeletesRemote() {
        String s = section("Vídeos");
        // la sección desaparece mientras AV espera al servicio: el registro (2.ª transacción) falla con el vídeo remoto ya creado
        service.afterCreate(() -> tenantSql(jdbc -> jdbc.update("DELETE FROM course_section WHERE id = ?::uuid", s)));
        assertThat(requestServiceVideo(teacher, s, "clase.mp4", 10)).hasStatus(404);
        assertThat(service.count("POST", "/v1/videos")).isEqualTo(1);
        assertThat(service.count("DELETE", "/v1/videos/*")).isEqualTo(1);
        assertThat(service.requests()).filteredOn(q -> q.method().equals("DELETE")).allSatisfy(q -> assertThat(q.query()).isEqualTo("deleteFiles=true"));
        assertThat(service.videoCount()).isZero();
        assertThat(videoBytesUsed()).isZero();
    }

    @Test
    void completeMovesToProcessingAndSendsTheDuration() {
        String itemId = serviceVideoItem(section("Vídeos"), "clase.mp4", 1_000);
        var done = completeServiceVideo(itemId, 754);
        assertThat(done).hasStatusOk().bodyJson().extractingPath("$.video.status").isEqualTo("PROCESSING");
        assertThat(done.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(done).bodyJson().extractingPath("$.status").isEqualTo("DRAFT");
        assertThat(service.requests()).filteredOn(q -> q.path().endsWith("/upload/complete"))
                .singleElement().satisfies(q -> assertThat(q.body()).contains("\"durationSec\":754"));
        assertThat(videoBytesUsed()).isEqualTo(1_000);

        String vid = serviceIdOf(itemId);
        service.setStatus(vid, "ready", 754.4, 3_000L);
        var again = completeServiceVideoWithoutUpload(itemId, null);                 // doble clic: el servicio responde 200 con la vista
        assertThat(again).hasStatusOk().bodyJson().extractingPath("$.video.status").isEqualTo("READY");
        assertThat(itemVideo(itemId, "durationSeconds")).isEqualTo(754);
        assertThat(videoBytesUsed()).isEqualTo(1_000 + 3_000);                      // original conservado + HLS
        long calls = service.count("POST", "/v1/videos/" + vid + "/upload/complete");
        assertThat(completeServiceVideoWithoutUpload(itemId, null)).hasStatusOk();  // READY es terminal: ya no se pregunta
        assertThat(service.count("POST", "/v1/videos/" + vid + "/upload/complete")).isEqualTo(calls);
    }

    @Test
    void completeNotFoundRetriesLater() {
        String itemId = serviceVideoItem(section("Vídeos"), "clase.mp4", 1_000);
        var early = completeServiceVideoWithoutUpload(itemId, null);
        assertThat(early).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_UPLOAD_NOT_VISIBLE");
        assertThat(videoStatusOf(itemId)).isEqualTo("CREATED");
        assertThat(videoColumn(itemId, "error")).isNull();
        assertThat(completeServiceVideo(itemId)).hasStatusOk().bodyJson().extractingPath("$.video.status").isEqualTo("PROCESSING");
    }

    @Test
    void completeSizeMismatchFails() {
        String itemId = serviceVideoItem(section("Vídeos"), "clase.mp4", 1_000);
        service.simulateUpload(serviceIdOf(itemId), 999);
        var r = completeServiceVideoWithoutUpload(itemId, null);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.video.status").isEqualTo("FAILED");
        assertThat(videoColumn(itemId, "error")).isEqualTo("UPLOAD_SIZE_MISMATCH");
        assertThat(videoBytesUsed()).isZero();
        // un fallo de configuración o de capacidad en el servicio no toca el vídeo
        String other = serviceVideoItem(section("Otros"), "b.mp4", 10);
        service.simulateUpload(serviceIdOf(other));
        service.failWith("POST", "/v1/videos/" + serviceIdOf(other) + "/upload/complete", 422, "NO_OUTPUT_PROFILE");
        assertThat(completeServiceVideoWithoutUpload(other, null)).hasStatus(502).bodyJson().extractingPath("$.code").isEqualTo("MEDIA_PROVIDER_ERROR");
        assertThat(videoStatusOf(other)).isEqualTo("CREATED");
    }

    @Test
    void renewGivesAFreshTicket() {
        String itemId = serviceVideoItem(section("Vídeos"), "clase.mp4", 1_000);
        String vid = serviceIdOf(itemId);
        var r = renew(teacher, itemId);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.provider").isEqualTo("VIDEO_SERVICE");
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat((String) TenantApi.json(r, "$.itemId")).isEqualTo(itemId);
        assertThat((String) TenantApi.json(r, "$.videoId")).isEqualTo(vid);
        assertThat((String) TenantApi.json(r, "$.uploadUrl")).isEqualTo(service.baseUrl() + "/bucket/" + vid);
        assertThat(r).bodyJson().extractingPath("$.headers['content-type']").isEqualTo("video/mp4");
        assertThat(service.count("POST", "/v1/videos/" + vid + "/upload/renew")).isEqualTo(1);

        assertThat(completeServiceVideo(itemId)).hasStatusOk();
        var late = renew(teacher, itemId);                                             // ya no espera subida
        assertThat(late).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_UPLOAD_NOT_PENDING");
    }

    @Test
    void renewExpiredFails410() {
        String itemId = serviceVideoItem(section("Vídeos"), "clase.mp4", 1_000);
        service.failWith("POST", "/v1/videos/" + serviceIdOf(itemId) + "/upload/renew", 410, "UPLOAD_EXPIRED");
        var r = renew(teacher, itemId);
        assertThat(r).hasStatus(410).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_UPLOAD_EXPIRED");
        assertThat(videoStatusOf(itemId)).isEqualTo("FAILED");
        assertThat(videoColumn(itemId, "error")).isEqualTo("UPLOAD_EXPIRED");
        assertThat(videoBytesUsed()).isZero();

        String other = serviceVideoItem(section("Otros"), "b.mp4", 10);
        service.failWith("POST", "/v1/videos/" + serviceIdOf(other) + "/upload/renew", 409, "UPLOAD_NOT_PENDING");
        assertThat(renew(teacher, other)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_UPLOAD_NOT_PENDING");
    }

    @Test
    void quotaCheckedAtTicketAndComplete() {
        String s = section("Vídeos");
        var big = requestServiceVideo(teacher, s, "enorme.mp4", 1_073_741_825L);   // por defecto 1 GiB por vídeo
        assertThat(big).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("UPLOAD_TOO_LARGE");
        assertThat(big).bodyJson().extractingPath("$.maxBytes").isEqualTo(1_073_741_824);
        setVideoQuota(10_000_000_000L, 6_000_000_000L);
        var overService = requestServiceVideo(teacher, s, "5gb.mp4", 5_000_000_001L);  // el servicio corta a 5 GB decimales
        assertThat(overService).hasStatus(422).bodyJson().extractingPath("$.maxBytes").isEqualTo(5_000_000_000L);
        assertThat(service.count("POST", "/v1/videos")).isZero();

        setVideoQuota(1_000L, null);
        var first = requestServiceVideo(teacher, s, "a.mp4", 600);
        assertThat(first).hasStatus(201);
        assertThat(requestServiceVideo(teacher, s, "b.mp4", 600)).hasStatus(409).bodyJson().extractingPath("$.quota").isEqualTo("video");
        assertThat(service.count("POST", "/v1/videos")).isEqualTo(1);

        String itemId = TenantApi.json(first, "$.itemId");
        setVideoQuota(500L, null);                                                   // la cuota baja mientras subía
        var done = completeServiceVideo(itemId);
        assertThat(done).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(videoBytesUsed()).isZero();
    }

    @Test
    void onlySectionsOfThatCourseAndOnlyVideos() {
        String s = section("Vídeos");
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"OTV\",\"fullName\":\"Otro\"}"), "$.id");
        String foreign = TenantApi.json(api.post(admin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"Ajena\"}"), "$.id");
        assertThat(requestTyped(admin, foreign, "a.mp4", "video/mp4", 10)).hasStatus(404);
        assertThat(requestTyped(teacher, s, "a.pdf", "application/pdf", 10)).hasStatus(422);
        assertThat(service.count("POST", "/v1/videos")).isZero();
    }

    /** M-7: the quota messages talk about video, not about files. */
    @Test
    void quotaMessagesTalkAboutVideo() {
        setVideoQuota(1_000L, 600L);
        String s = section("Vídeos");
        var big = requestServiceVideo(teacher, s, "grande.mp4", 601);
        assertThat(big).hasStatus(422).bodyJson().extractingPath("$.quota").isEqualTo("video");
        assertThat(big).bodyJson().extractingPath("$.detail").asString().contains("vídeo").doesNotContain("archivo");
        assertThat(requestServiceVideo(teacher, s, "uno.mp4", 600)).hasStatus(201);
        var over = requestServiceVideo(teacher, s, "dos.mp4", 500);
        assertThat(over).hasStatus(409).bodyJson().extractingPath("$.availableBytes").isEqualTo(400);
        assertThat(over).bodyJson().extractingPath("$.detail").asString().contains("vídeo").doesNotContain("archivos");
    }

    @Test
    void deletingAPendingVideoItemQueuesTheRemoteDeletionAndReleasesQuota() {
        String itemId = serviceVideoItem(section("Vídeos"), "clase.mp4", 800);
        String vid = serviceIdOf(itemId);
        assertThat(api.delete(teacher, "/api/tenant/items/" + itemId)).hasStatus(204);
        assertThat(deletionQueued(vid)).isTrue();
        assertThat(videoBytesUsed()).isZero();
    }

    @Test
    void aYouTubeVideoHasNoUploadToRenew() {
        String yt = youtube(section("Vídeos"), "https://youtu.be/dQw4w9WgXcQ");
        assertThat(renew(teacher, yt)).hasStatus(404);
    }

    @Test
    void onlyEditors() {
        String s = section("Vídeos");
        assertThat(requestServiceVideo(student, s, "clase.mp4", 10)).hasStatus(403);
        assertThat(service.count("POST", "/v1/videos")).isZero();
        String itemId = serviceVideoItem(s, "clase.mp4", 10);
        service.simulateUpload(serviceIdOf(itemId));
        assertThat(api.post(student, "/api/tenant/items/" + itemId + "/video-upload/complete", "{}")).hasStatus(403);
        assertThat(renew(student, itemId)).hasStatus(403);
        assertThat(service.count("POST", "/v1/videos/" + serviceIdOf(itemId) + "/upload/*")).isZero();
        assertThat(videoStatusOf(itemId)).isEqualTo("CREATED");
    }

    @Test
    void crossTenant404() {
        String itemId = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        service.simulateUpload(serviceIdOf(itemId));
        TestFixtures.ProvisionedTenant other = fixtures.provision("vsx");
        serviceTenants.add(other.tenantId());
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/items/" + itemId + "/video-upload/complete", "{}")).hasStatus(404);
        assertThat(otherApi.post(otherAdmin, "/api/tenant/items/" + itemId + "/video-upload/renew", "{}")).hasStatus(404);
        assertThat(service.count("POST", "/v1/videos/" + serviceIdOf(itemId) + "/upload/*")).isZero();
        assertThat(videoStatusOf(itemId)).isEqualTo("CREATED");
    }

    @Test
    void concurrentTicketsRespectQuota() throws Exception {
        setVideoQuota(1_000L, null);
        String s = section("Vídeos");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<Integer>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                int n = i;
                results.add(pool.submit(() -> requestServiceVideo(teacher, s, "v" + n + ".mp4", 600).getResponse().getStatus()));
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : results) statuses.add(f.get(60, TimeUnit.SECONDS));
            assertThat(statuses).filteredOn(st -> st == 201).hasSize(1);
            assertThat(statuses).filteredOn(st -> st == 409).hasSize(3);
        } finally {
            pool.shutdownNow();
        }
        assertThat(videoBytesUsed()).isEqualTo(600);
        // cada vídeo remoto creado por una petición perdedora se borra en el servicio (mejor esfuerzo, en la misma petición)
        assertThat(service.count("DELETE", "/v1/videos/*")).isEqualTo(service.count("POST", "/v1/videos") - 1);
        assertThat(service.videoCount()).isEqualTo(1);
    }
}
