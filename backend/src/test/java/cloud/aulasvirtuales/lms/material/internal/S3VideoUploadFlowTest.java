package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** Sin permiso de Bunny (por defecto) los vídeos van directos a S3: ticket, PUT del navegador y «completar» con HEAD (ADR-0028). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class S3VideoUploadFlowTest extends MaterialFlowSupport {

    @Test
    void withoutPermissionAVideoGoesStraightToS3AndIsReadyWhenCompleted() {
        String s = section("Vídeos");
        var r = requestS3Video(teacher, s, "Clase_1.mp4", "video/mp4", 10);
        assertThat(r).hasStatus(201);
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(r).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(r).bodyJson().extractingPath("$.videoId").isNull();
        String itemId = TenantApi.json(r, "$.itemId");
        String assetId = TenantApi.json(r, "$.assetId");
        assertThat((String) TenantApi.json(r, "$.uploadUrl")).isEqualTo("memory://put/" + key(assetId));
        assertThat(r).bodyJson().extractingPath("$.headers['Content-Type']").isEqualTo("video/mp4");
        assertThat(r).bodyJson().extractingPath("$.expiresAt").isNotNull();

        assertThat(itemTitles(teacher, s)).containsExactly("Clase 1");
        assertThat(itemVideo(itemId, "provider")).isEqualTo("S3");
        assertThat(itemVideo(itemId, "status")).isEqualTo("CREATED");
        assertThat(quota("videoBytesUsed")).isEqualTo(10);                       // reservado mientras sube

        storage.put(key(assetId), "video/mp4", new byte[10]);
        var done = completeVideo(teacher, itemId);
        assertThat(done).hasStatusOk().bodyJson().extractingPath("$.video.status").isEqualTo("READY");
        assertThat(done).bodyJson().extractingPath("$.status").isEqualTo("DRAFT");
        assertThat(completeVideo(teacher, itemId)).hasStatusOk();               // doble clic: idempotente
        assertThat(quota("videoBytesUsed")).isEqualTo(10);
        assertThat(quota("fileBytesUsed")).isEqualTo(0);
    }

    @Test
    void onlyMp4AndWebmAreAcceptedOnTheS3Path() {
        String s = section("Vídeos");
        var mov = requestS3Video(teacher, s, "clase.mov", "video/quicktime", 10);
        assertThat(mov).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_FORMAT_UNSUPPORTED");
        assertThat(mov).bodyJson().extractingPath("$.detail").asString().contains("video/quicktime").contains("MP4");
        assertThat(requestS3Video(teacher, s, "clase.mkv", "video/x-matroska", 10)).hasStatus(422);
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(requestS3Video(teacher, s, "clase.webm", "video/webm", 10)).hasStatus(201);
        assertThat(requestS3Video(teacher, s, "CLASE.MP4", "VIDEO/MP4", 10)).hasStatus(201)
                .bodyJson().extractingPath("$.headers['Content-Type']").isEqualTo("video/mp4");
    }

    @Test
    void completingChecksTheRealObject() {
        String s = section("Vídeos");
        var r1 = requestS3Video(teacher, s, "sin-objeto.mp4", "video/mp4", 10);
        String i1 = TenantApi.json(r1, "$.itemId");
        String a1 = TenantApi.json(r1, "$.assetId");
        assertThat(completeVideo(teacher, i1)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
        assertThat(itemVideo(i1, "status")).isEqualTo("CREATED");
        storage.put(key(a1), "video/mp4", new byte[10]);
        assertThat(completeVideo(teacher, i1)).hasStatusOk();                   // reintento con el objeto ya subido

        var r2 = requestS3Video(teacher, s, "corto.mp4", "video/mp4", 10);
        String a2 = TenantApi.json(r2, "$.assetId");
        storage.put(key(a2), "video/mp4", new byte[7]);
        assertThat(completeVideo(teacher, TenantApi.json(r2, "$.itemId"))).hasStatus(422);
        assertThat(storage.exists(key(a2))).isFalse();                           // lo que no encaja se borra

        var r3 = requestS3Video(teacher, s, "tipo.mp4", "video/mp4", 10);
        String a3 = TenantApi.json(r3, "$.assetId");
        storage.put(key(a3), "video/webm", new byte[10]);
        assertThat(completeVideo(teacher, TenantApi.json(r3, "$.itemId"))).hasStatus(422);

        var r4 = requestS3Video(teacher, s, "sin-tipo.mp4", "video/mp4", 10);
        String a4 = TenantApi.json(r4, "$.assetId");
        storage.put(key(a4), null, new byte[10]);
        assertThat(completeVideo(teacher, TenantApi.json(r4, "$.itemId"))).hasStatus(422);
    }

    @Test
    void onlyEditorsCompleteAndOnlyS3VideoItemsOfTheirInstitution() {
        String s = section("Vídeos");
        var r = requestS3Video(teacher, s, "clase.mp4", "video/mp4", 10);
        String itemId = TenantApi.json(r, "$.itemId");
        storage.put(key(TenantApi.json(r, "$.assetId")), "video/mp4", new byte[10]);
        assertThat(completeVideo(student, itemId)).hasStatus(403);
        assertThat(completeVideo(teacher, link(s, "Enlace", "https://example.org"))).hasStatus(404);
        assertThat(completeVideo(teacher, youtube(s, "https://youtu.be/dQw4w9WgXcQ"))).hasStatus(404);
        TestFixtures.ProvisionedTenant other = fixtures.provision("s3x");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/items/" + itemId + "/video-upload/complete", "{}")).hasStatus(404);
        assertThat(itemVideo(itemId, "status")).isEqualTo("CREATED");
    }

    @Test
    void sizeAndQuotaAreCheckedAtTheTicketAndAgainOnComplete() {
        String s = section("Vídeos");
        var big = requestS3Video(teacher, s, "enorme.mp4", "video/mp4", 1_073_741_825L);
        assertThat(big).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("UPLOAD_TOO_LARGE");
        assertThat(big).bodyJson().extractingPath("$.maxBytes").isEqualTo(1_073_741_824);
        assertThat(big).bodyJson().extractingPath("$.quota").isEqualTo("video");

        setVideoQuota(1_000L, null);
        var first = requestS3Video(teacher, s, "a.mp4", "video/mp4", 600);
        assertThat(first).hasStatus(201);
        var second = requestS3Video(teacher, s, "b.mp4", "video/mp4", 600);
        assertThat(second).hasStatus(409).bodyJson().extractingPath("$.quota").isEqualTo("video");

        String itemId = TenantApi.json(first, "$.itemId");
        String assetId = TenantApi.json(first, "$.assetId");
        storage.put(key(assetId), "video/mp4", new byte[600]);
        setVideoQuota(500L, null);                                               // la cuota baja mientras subía
        assertThat(completeVideo(teacher, itemId)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(storage.exists(key(assetId))).isFalse();
        assertThat(quota("videoBytesUsed")).isEqualTo(0);
    }

    @Test
    void concurrentS3TicketsNeverExceedTheVideoQuota() throws Exception {
        setVideoQuota(1_000L, null);
        String s = section("Vídeos");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<Integer>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                int n = i;
                results.add(pool.submit(() -> requestS3Video(teacher, s, "v" + n + ".mp4", "video/mp4", 600).getResponse().getStatus()));
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : results) statuses.add(f.get(60, TimeUnit.SECONDS));
            assertThat(statuses).filteredOn(st -> st == 201).hasSize(1);
            assertThat(statuses).filteredOn(st -> st == 409).hasSize(3);
        } finally {
            pool.shutdownNow();
        }
        assertThat(quota("videoBytesUsed")).isEqualTo(600);
    }

    @Test
    void renewingAnS3VideoIsAlwaysNotFoundNeverANotConfiguredConflict() {
        String itemId = TenantApi.json(requestS3Video(teacher, section("Vídeos"), "clase.mp4", "video/mp4", 10), "$.itemId");
        assertThat(api.post(teacher, "/api/tenant/items/" + itemId + "/video-upload/renew", "{}")).hasStatus(404);
    }

    @Test
    void mimeParametersDoNotChangeTheFormatDecision() {
        String s = section("Vídeos");
        var mp4 = requestS3Video(teacher, s, "clase.mp4", "video/mp4; codecs=avc1.42E01E", 10);
        assertThat(mp4).hasStatus(201).bodyJson().extractingPath("$.headers['Content-Type']").isEqualTo("video/mp4");
        var mov = requestS3Video(teacher, s, "clase.mov", "video/quicktime; codecs=hvc1", 10);
        assertThat(mov).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_FORMAT_UNSUPPORTED");
        assertThat(mov).bodyJson().extractingPath("$.detail").asString().contains("video/quicktime");
    }

    // ------------------------------------------------------------------ duración declarada al completar (preparación en el navegador)

    private String pendingS3Item(String sectionId, String filename, int bytes) {
        var r = requestS3Video(teacher, sectionId, filename, "video/mp4", bytes);
        assertThat(r).hasStatus(201);
        storage.put(key(TenantApi.json(r, "$.assetId")), "video/mp4", new byte[bytes]);
        return TenantApi.json(r, "$.itemId");
    }

    @Test
    void completeStoresTheDeclaredDurationWhenValid() {
        String item = pendingS3Item(section("Vídeos"), "clase.mp4", 10);
        assertThat(api.post(teacher, "/api/tenant/items/" + item + "/video-upload/complete", "{\"durationSeconds\":754}")).hasStatusOk();
        assertThat(itemVideo(item, "status")).isEqualTo("READY");
        assertThat(itemVideo(item, "durationSeconds")).isEqualTo(754);
    }

    @Test
    void completeWithoutBodyOrEmptyBodyLeavesDurationNull() {
        String s = section("Vídeos");
        String noBody = pendingS3Item(s, "a.mp4", 4);
        // Cliente anterior: POST sin cuerpo ni Content-Type.
        assertThat(mvc.post().uri("/api/tenant/items/" + noBody + "/video-upload/complete").header("Host", t.host()).header("Authorization", "Bearer " + teacher).exchange()).hasStatusOk();
        assertThat(itemVideo(noBody, "durationSeconds")).isNull();
        String empty = pendingS3Item(s, "b.mp4", 4);
        assertThat(completeVideo(teacher, empty)).hasStatusOk();
        assertThat(itemVideo(empty, "durationSeconds")).isNull();
    }

    @Test
    void completeRejectsOutOfRangeDuration() {
        String item = pendingS3Item(section("Vídeos"), "clase.mp4", 4);
        assertThat(api.post(teacher, "/api/tenant/items/" + item + "/video-upload/complete", "{\"durationSeconds\":0}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(api.post(teacher, "/api/tenant/items/" + item + "/video-upload/complete", "{\"durationSeconds\":90000}")).hasStatus(422);
        assertThat(itemVideo(item, "status")).isEqualTo("CREATED");
    }
}
