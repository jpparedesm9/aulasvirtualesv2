package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.internal.MediaJobs;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** Borrado remoto de vídeos del servicio (spec VIDEO_SERVICE §3.6): cola con proveedor, DELETE con archivos y reintento de cortesía. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoServiceDeletionFlowTest extends VideoServiceFlowSupport {

    @Autowired MediaJobs jobs;

    JdbcTemplate global() { return new JdbcTemplate(dataSource); }

    /** La cola es global y la llenan otras clases. */
    @BeforeEach
    void emptyQueue() { global().update("DELETE FROM media_remote_deletion"); }

    Map<String, Object> queued(String vid) {
        return global().queryForMap("SELECT provider, library_id, attempts, last_error, extract(epoch FROM next_attempt_at - now()) / 60 AS wait"
                + " FROM media_remote_deletion WHERE external_id = ?", vid);
    }

    boolean isQueued(String vid) {
        return global().queryForObject("SELECT count(*) FROM media_remote_deletion WHERE external_id = ?", Integer.class, vid) == 1;
    }

    void enqueue(String provider, String library, String externalId) {
        global().update("INSERT INTO media_remote_deletion(id, provider, library_id, external_id) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), provider, library, externalId);
    }

    long deletes(String vid) { return service.count("DELETE", "/v1/videos/" + vid); }

    String deletedItem() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        assertThat(api.delete(teacher, "/api/tenant/items/" + item)).hasStatus(204);
        return vid;
    }

    @Test
    void removeItemEnqueuesProviderDeletion() {
        String vid = deletedItem();
        Map<String, Object> row = queued(vid);
        assertThat(row.get("provider")).isEqualTo("VIDEO_SERVICE");
        assertThat(row.get("library_id")).isEqualTo(FakeVideoService.PROJECT_ID);
        assertThat(deletes(vid)).isZero();                                     // nunca se espera al servicio al borrar
        tenantSql(jdbc -> assertThat(jdbc.queryForObject("SELECT count(*) FROM media_video WHERE external_id = ?", Integer.class, vid)).isZero());
    }

    /** Carry-forward T7: el rechazo por cuota al completar quita ítem y vídeo y también encola el borrado remoto. */
    @Test
    void quotaRejectionAtCompleteEnqueuesRemoteDeletion() {
        String s = section("Vídeos");
        setVideoQuota(1_000L, null);
        String item = serviceVideoItem(s, "a.mp4", 600);
        String vid = serviceIdOf(item);
        setVideoQuota(500L, null);
        assertThat(completeServiceVideo(item)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(queued(vid).get("provider")).isEqualTo("VIDEO_SERVICE");
    }

    /** Ruling R6 (spec §3.7): un vídeo que ya está READY al completar nunca se borra por exceso de cuota. */
    @Test
    void readyCompleteNearLimitKeepsVideo() {
        String s = section("Vídeos");
        setVideoQuota(1_000L, null);
        String item = serviceVideoItem(s, "a.mp4", 600);
        String vid = serviceIdOf(item);
        service.simulateUpload(vid);
        service.setStatus(vid, "ready", 10.0, 900L);                            // READY: declarado + HLS = 1500 > 1000
        var done = completeServiceVideoWithoutUpload(item, null);
        assertThat(done).hasStatusOk().bodyJson().extractingPath("$.video.status").isEqualTo("READY");
        assertThat(itemTitles(teacher, s)).containsExactly("a");
        assertThat(isQueued(vid)).isFalse();
        assertThat(((Number) quota("videoBytesUsed")).longValue()).isEqualTo(1_500L);
        // el siguiente vídeo sí topa con la cuota
        assertThat(requestServiceVideo(teacher, s, "b.mp4", 10)).hasStatus(409);
        assertThat(TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[0].video.status").toString()).isEqualTo("READY");
    }

    @Test
    void processDeletionsCallsDeleteFilesTrue() {
        String vid = deletedItem();
        assertThat(jobs.processDeletions()).isZero();                           // primer 200: aún no está hecho (cortesía)
        assertThat(service.requests()).filteredOn(r -> r.method().equals("DELETE") && r.path().equals("/v1/videos/" + vid))
                .singleElement().satisfies(r -> assertThat(r.query()).isEqualTo("deleteFiles=true"));
        assertThat(service.video(vid)).isEmpty();
    }

    @Test
    void notFoundCountsAsDone() {
        String vid = "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W";                          // el servicio no lo conoce
        enqueue("VIDEO_SERVICE", FakeVideoService.PROJECT_ID, vid);
        assertThat(jobs.processDeletions()).isEqualTo(1);
        assertThat(isQueued(vid)).isFalse();
        assertThat(deletes(vid)).isEqualTo(1);
    }

    /** Un 200 con JSON roto falla esa fila (código fijo, sin cuerpo) y el resto del lote sigue. */
    @Test
    void aMalformedDeleteResponseFailsOnlyThatRow() {
        String broken = "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2A";
        String fine = "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2B";                      // el servicio no lo conoce: 404 = hecho
        enqueue("VIDEO_SERVICE", FakeVideoService.PROJECT_ID, broken);
        enqueue("VIDEO_SERVICE", FakeVideoService.PROJECT_ID, fine);
        service.respondRaw("DELETE", "/v1/videos/" + broken, 200, "<html>no es json</html>");
        assertThat(jobs.processDeletions()).isEqualTo(1);
        assertThat(isQueued(fine)).isFalse();
        assertThat(isQueued(broken)).isTrue();
        assertThat((String) queued(broken).get("last_error")).isEqualTo("0 INVALID_RESPONSE");
        assertThat(deletes(broken)).isEqualTo(1);
    }

    @Test
    void courtesyRetryAfterFirstOk() {
        String vid = deletedItem();
        assertThat(jobs.processDeletions()).isZero();
        Map<String, Object> row = queued(vid);
        assertThat(((Number) row.get("wait")).doubleValue()).isBetween(59.0, 60.5);   // un reintento de cortesía a +1 h
        assertThat(jobs.processDeletions()).isZero();                           // aún no toca
        assertThat(deletes(vid)).isEqualTo(1);

        global().update("UPDATE media_remote_deletion SET next_attempt_at = now() WHERE external_id = ?", vid);
        assertThat(jobs.processDeletions()).isEqualTo(1);                       // segundo intento (404 = hecho)
        assertThat(deletes(vid)).isEqualTo(2);
        assertThat(isQueued(vid)).isFalse();
    }

    @Test
    void courtesyRetrySurvivesAFailureAndEndsAtTheNextOk() {
        String vid = deletedItem();
        assertThat(jobs.processDeletions()).isZero();                           // primer 200
        service.failWith("DELETE", "/v1/videos/*", 500, "INTERNAL");
        global().update("UPDATE media_remote_deletion SET next_attempt_at = now() WHERE external_id = ?", vid);
        assertThat(jobs.processDeletions()).isZero();
        assertThat(isQueued(vid)).isTrue();
        service.clearFailures();
        global().update("UPDATE media_remote_deletion SET next_attempt_at = now() WHERE external_id = ?", vid);
        assertThat(jobs.processDeletions()).isEqualTo(1);
        assertThat(isQueued(vid)).isFalse();
        assertThat(deletes(vid)).isEqualTo(3);
    }

    @Test
    void serviceErrorsRetryWithBackoff() {
        String vid = deletedItem();
        service.failWith("DELETE", "/v1/videos/*", 500, "INTERNAL");
        assertThat(jobs.processDeletions()).isZero();
        Map<String, Object> row = queued(vid);
        assertThat(row.get("attempts")).isEqualTo(1);
        assertThat((String) row.get("last_error")).isNotBlank().doesNotContain(FakeVideoService.API_KEY);
        assertThat(((Number) row.get("wait")).doubleValue()).isBetween(0.9, 1.1);
        assertThat(jobs.processDeletions()).isZero();                           // espera exponencial
        assertThat(deletes(vid)).isEqualTo(1);
    }

    @Test
    void anotherProjectIsNeverDeletedHere() {
        String vid = "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2X";
        enqueue("VIDEO_SERVICE", "prj_01J9ZX4Y7Q8R2K5M3N6P0T1V2X", vid);
        assertThat(jobs.processDeletions()).isZero();
        assertThat(deletes(vid)).isZero();
        assertThat((String) queued(vid).get("last_error")).contains("prj_01J9ZX4Y7Q8R2K5M3N6P0T1V2X");
    }

    /** Carry-forward T1: el reclamo no gasta intentos de filas de un proveedor sin configurar (aquí Bunny). */
    @Test
    void claimSkipsProvidersThatAreNotConfigured() {
        String guid = UUID.randomUUID().toString();
        enqueue("BUNNY", "12345", guid);
        String vid = "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W";
        enqueue("VIDEO_SERVICE", FakeVideoService.PROJECT_ID, vid);
        assertThat(jobs.processDeletions()).isEqualTo(1);
        assertThat(queued(guid).get("attempts")).isEqualTo(0);
        assertThat(((Number) queued(guid).get("wait")).doubleValue()).isLessThanOrEqualTo(0.0);
    }
}
