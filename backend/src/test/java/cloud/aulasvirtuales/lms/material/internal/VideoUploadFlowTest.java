package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoUploadFlowTest extends VideoFlowSupport {

    @Test
    void withoutBunnyConfiguredVideosFallBackToS3AndNothingGoesToBunny() {
        BunnyTestSettings.clear(settings, rootId);
        String s = section("Vídeos");
        assertThat(requestVideoUpload(teacher, s, "clase.mp4", 1_000)).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(bunny.count("POST", "/videos")).isZero();
    }

    @Test
    void createsADraftVideoItemReservesQuotaAndSignsTheTusUpload() throws Exception {
        String s = section("Vídeos");
        var r = requestVideoUpload(teacher, s, "Clase_1.mp4", 1_000);
        assertThat(r).hasStatus(201);
        assertThat(r).bodyJson().extractingPath("$.provider").isEqualTo("BUNNY");
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(r.getResponse().getContentAsString()).doesNotContain(FakeBunny.API_KEY);
        String itemId = TenantApi.json(r, "$.itemId");
        String videoId = TenantApi.json(r, "$.videoId");
        long expire = ((Number) TenantApi.json(r, "$.expire")).longValue();
        assertThat(bunny.video(videoId)).hasValueSatisfying(v -> assertThat(v.title()).isEqualTo("Clase 1"));
        assertThat((String) TenantApi.json(r, "$.libraryId")).isEqualTo(FakeBunny.LIBRARY_ID);
        assertThat((String) TenantApi.json(r, "$.endpoint")).isEqualTo("https://video.bunnycdn.com/tusupload");
        assertThat((String) TenantApi.json(r, "$.collectionId")).isEqualTo(bunny.video(videoId).orElseThrow().collectionId());
        long now = Instant.now().getEpochSecond();
        assertThat(expire).isBetween(now + 86_400 - 60, now + 86_400 + 60);
        assertThat((String) TenantApi.json(r, "$.signature")).isEqualTo(sha256(FakeBunny.LIBRARY_ID + FakeBunny.API_KEY + expire + videoId));

        assertThat(itemTitles(teacher, s)).containsExactly("Clase 1");
        assertThat(guidOf(itemId)).isEqualTo(videoId);
        assertThat(videoStatusOf(itemId)).isEqualTo("CREATED");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("DRAFT");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].video.provider").isEqualTo("BUNNY");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].video.embedUrl").isNull();
        assertThat(videoBytesUsed()).isEqualTo(1_000);
    }

    @Test
    void onlyEditorsOnlySectionsOfThatCourseAndOnlyVideos() {
        String s = section("Vídeos");
        assertThat(requestVideoUpload(student, s, "clase.mp4", 10)).hasStatus(403);
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"OTV\",\"fullName\":\"Otro\"}"), "$.id");
        String foreign = TenantApi.json(api.post(admin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"Ajena\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"a.mp4\",\"sizeBytes\":10,\"contentType\":\"video/mp4\"}".formatted(foreign))).hasStatus(404);
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"a.pdf\",\"sizeBytes\":10,\"contentType\":\"application/pdf\"}".formatted(s))).hasStatus(422);
        assertThat(bunny.count("POST", "/videos")).isZero();
    }

    @Test
    void tooLargeAndOverQuotaAreRejectedBeforeCallingBunny() {
        setVideoQuota(1_000L, 600L);
        String s = section("Vídeos");
        var big = requestVideoUpload(teacher, s, "grande.mp4", 601);
        assertThat(big).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("UPLOAD_TOO_LARGE");
        assertThat(big).bodyJson().extractingPath("$.maxBytes").isEqualTo(600);
        assertThat(big).bodyJson().extractingPath("$.quota").isEqualTo("video");
        assertThat(requestVideoUpload(teacher, s, "uno.mp4", 600)).hasStatus(201);
        var over = requestVideoUpload(teacher, s, "dos.mp4", 500);
        assertThat(over).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(over).bodyJson().extractingPath("$.availableBytes").isEqualTo(400);
        assertThat(bunny.count("POST", "/videos")).isEqualTo(1);
        // M-7: el mensaje habla de vídeo, no de archivos
        assertThat(big).bodyJson().extractingPath("$.detail").asString().contains("vídeo").doesNotContain("archivo");
        assertThat(over).bodyJson().extractingPath("$.detail").asString().contains("vídeo").doesNotContain("archivos");
    }

    @Test
    void concurrentReservationsNeverExceedTheVideoQuota() throws Exception {
        setVideoQuota(1_000L, null);
        String s = section("Vídeos");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<Integer>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                int n = i;
                results.add(pool.submit(() -> requestVideoUpload(teacher, s, "v" + n + ".mp4", 600).getResponse().getStatus()));
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : results) statuses.add(f.get(60, TimeUnit.SECONDS));
            assertThat(statuses).filteredOn(st -> st == 201).hasSize(1);
            assertThat(statuses).filteredOn(st -> st == 409).hasSize(3);
        } finally {
            pool.shutdownNow();
        }
        assertThat(videoBytesUsed()).isEqualTo(600);
        // Cada vídeo creado en Bunny por una petición perdedora queda en la cola de borrados.
        long losersInBunny = bunny.count("POST", "/videos") - 1;
        long queued = new JdbcTemplate(dataSource).queryForObject(
                "SELECT count(*) FROM media_remote_deletion WHERE created_at > now() - interval '1 minute'", Long.class);
        assertThat(queued).isGreaterThanOrEqualTo(losersInBunny);
    }

    @Test
    void providerErrorsLeaveNothingBehind() {
        bunny.failWith("POST", "/videos", 500);
        String s = section("Vídeos");
        assertThat(requestVideoUpload(teacher, s, "clase.mp4", 10)).hasStatus(502).bodyJson().extractingPath("$.code").isEqualTo("MEDIA_PROVIDER_ERROR");
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(videoBytesUsed()).isZero();
    }

    @Test
    void aFreshSignatureCanBeRequestedForAPendingUpload() {
        String s = section("Vídeos");
        var first = requestVideoUpload(teacher, s, "clase.mp4", 10);
        String itemId = TenantApi.json(first, "$.itemId");
        String videoId = TenantApi.json(first, "$.videoId");
        var renewed = api.post(teacher, "/api/tenant/items/" + itemId + "/video-upload/renew", "{}");
        assertThat(renewed).hasStatusOk();
        assertThat(renewed.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat((String) TenantApi.json(renewed, "$.videoId")).isEqualTo(videoId);
        long expire = ((Number) TenantApi.json(renewed, "$.expire")).longValue();
        assertThat((String) TenantApi.json(renewed, "$.signature")).isEqualTo(sha256(FakeBunny.LIBRARY_ID + FakeBunny.API_KEY + expire + videoId));
        assertThat(api.post(student, "/api/tenant/items/" + itemId + "/video-upload/renew", "{}")).hasStatus(403);

        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET status = 'READY' WHERE external_id = ?", videoId));
        assertThat(api.post(teacher, "/api/tenant/items/" + itemId + "/video-upload/renew", "{}")).hasStatus(409);
        String yt = youtube(s, "https://youtu.be/dQw4w9WgXcQ");
        assertThat(api.post(teacher, "/api/tenant/items/" + yt + "/video-upload/renew", "{}")).hasStatus(404);
    }

    /** I-2: la limpieza borra las subidas sin terminar a las 48 h; desde la hora 47 ya no se firma (409) y nunca más allá del corte. */
    @Test
    void noSignatureIsIssuedPastTheUploadWindow() {
        String s = section("Vídeos");
        String itemId = videoItem(s, "clase.mp4", 10);
        String guid = guidOf(itemId);
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET created_at = now() - interval '30 hours' WHERE external_id = ?", guid));
        var renewed = api.post(teacher, "/api/tenant/items/" + itemId + "/video-upload/renew", "{}");
        assertThat(renewed).hasStatusOk();
        long expire = ((Number) TenantApi.json(renewed, "$.expire")).longValue();
        long cutoff = Instant.now().plusSeconds(18 * 3600).getEpochSecond();              // created_at + 48 h
        assertThat(expire).isBetween(cutoff - 60, cutoff + 60);                             // no now + 24 h

        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET created_at = now() - interval '47 hours 1 minute' WHERE external_id = ?", guid));
        var late = api.post(teacher, "/api/tenant/items/" + itemId + "/video-upload/renew", "{}");
        assertThat(late).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
        assertThat(late).bodyJson().extractingPath("$.detail").asString().contains("48 horas");
    }

    /** M-4: con Bunny desconfigurado, el borrado se encola en la biblioteca de la colección de la institución (media_collection). */
    @Test
    void deletingWithBunnyUnconfiguredQueuesTheDeletionInTheCollectionLibrary() {
        String s = section("Vídeos");
        String itemId = videoItem(s, "clase.mp4", 800);
        String guid = guidOf(itemId);
        BunnyTestSettings.clear(settings, rootId);
        assertThat(api.delete(teacher, "/api/tenant/items/" + itemId)).hasStatus(204);
        assertThat(new JdbcTemplate(dataSource).queryForList("SELECT library_id FROM media_remote_deletion WHERE external_id = ?", String.class, guid))
                .containsExactly(FakeBunny.LIBRARY_ID);
    }

    @Test
    void deletingAPendingVideoItemQueuesTheRemoteDeletionAndReleasesQuota() {
        String s = section("Vídeos");
        String itemId = videoItem(s, "clase.mp4", 800);
        String guid = guidOf(itemId);
        assertThat(api.delete(teacher, "/api/tenant/items/" + itemId)).hasStatus(204);
        assertThat(deletionQueued(guid)).isTrue();
        assertThat(videoBytesUsed()).isZero();
    }
}
