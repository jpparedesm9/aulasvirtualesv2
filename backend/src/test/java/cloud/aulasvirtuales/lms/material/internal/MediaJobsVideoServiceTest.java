package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.internal.MediaJobs;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** Sondeo de respaldo y limpieza de subidas abandonadas para VIDEO_SERVICE (spec §3.4). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class MediaJobsVideoServiceTest extends VideoServiceFlowSupport {

    @Autowired MediaJobs jobs;
    @Autowired MaterialJobs materialJobs;

    @BeforeEach
    void emptyQueue() { new JdbcTemplate(dataSource).update("DELETE FROM media_remote_deletion"); }

    int poll() { return TenantContext.runAs(t.tenantId(), () -> jobs.pollPending()); }

    MaterialService.CleanupResult cleanup() { return TenantContext.runAs(t.tenantId(), () -> materialJobs.cleanup()); }

    void quietFor(String vid, String interval) {
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET updated_at = now() - ?::interval WHERE external_id = ?", interval, vid));
    }

    void createdAgo(String vid, String interval) {
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET created_at = now() - ?::interval WHERE external_id = ?", interval, vid));
    }

    String column(String vid, String column) {
        AtomicReference<String> out = new AtomicReference<>();
        tenantSql(jdbc -> out.set(jdbc.queryForObject("SELECT " + column + "::text FROM media_video WHERE external_id = ?", String.class, vid)));
        return out.get();
    }

    boolean queued(String vid) {
        return new JdbcTemplate(dataSource).queryForObject(
                "SELECT count(*) FROM media_remote_deletion WHERE provider = 'VIDEO_SERVICE' AND external_id = ?", Integer.class, vid) == 1;
    }

    @Test
    void pollPendingRefreshesVideoServiceRows() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "processing", null, null);
        assertThat(poll()).isZero();                                    // recién creado: aún no
        quietFor(vid, "4 minutes");
        assertThat(poll()).isEqualTo(1);
        assertThat(videoStatusOf(item)).isEqualTo("PROCESSING");
        assertThat(poll()).isZero();                                    // el reclamo renovó updated_at
        service.setStatus(vid, "ready", 30.0, 3_000L);
        service.setAnalysis(vid, null, null);                           // sin análisis (el fake lo deja «queued» al crear)
        quietFor(vid, "4 minutes");
        assertThat(poll()).isEqualTo(1);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(column(vid, "analysis_status")).isEqualTo("none");
        quietFor(vid, "4 minutes");
        assertThat(poll()).isZero();                                    // READY sin análisis en curso: ya no se sondea
    }

    @Test
    void pollsReadyVideosWithRunningAnalysis() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.setStatus(vid, "ready", 30.0, 3_000L);
        service.setAnalysis(vid, "running", 1);
        quietFor(vid, "4 minutes");
        assertThat(poll()).isEqualTo(1);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(column(vid, "analysis_status")).isEqualTo("running");
        assertThat(poll()).isZero();                                    // reclamado: no antes de poll-min-age

        service.setAnalysis(vid, "ready", 1);
        quietFor(vid, "4 minutes");
        assertThat(poll()).isEqualTo(1);
        assertThat(column(vid, "analysis_status")).isEqualTo("ready");
        assertThat(column(vid, "analysis_arev")).isEqualTo("1");
        quietFor(vid, "4 minutes");
        assertThat(poll()).isZero();                                    // análisis terminado: fuera del sondeo
    }

    @Test
    void cleanupRemovesAbandonedVideoServiceUploads() {
        String s = section("Vídeos");
        String expired = serviceVideoItem(s, "caducada.mp4", 10);       // la reserva caducó: GET dice failed
        String gone = serviceVideoItem(s, "perdida.mp4", 10);           // el servicio ya no la conoce (404)
        String alreadyFailed = serviceVideoItem(s, "fallida.mp4", 10);  // el sondeo ya la dejó FAILED (UPLOAD_EXPIRED)
        String finished = serviceVideoItem(s, "terminada.mp4", 10);     // subida que terminó sin aviso
        String recent = serviceVideoItem(s, "reciente.mp4", 10);
        String vExpired = serviceIdOf(expired);
        String vGone = serviceIdOf(gone);
        String vAlready = serviceIdOf(alreadyFailed);
        String vFinished = serviceIdOf(finished);
        String vRecent = serviceIdOf(recent);
        service.setStatus(vExpired, "failed", null, null);
        service.setError(vExpired, "UPLOAD_EXPIRED");
        service.setStatus(vAlready, "failed", null, null);
        service.setError(vAlready, "UPLOAD_EXPIRED");
        quietFor(vAlready, "4 minutes");
        assertThat(poll()).isEqualTo(1);
        assertThat(videoStatusOf(alreadyFailed)).isEqualTo("FAILED");
        service.setStatus(vFinished, "processing", null, null);
        for (String v : new String[] {vExpired, vGone, vAlready, vFinished}) createdAgo(v, "49 hours");
        failGone(vGone);

        MaterialService.CleanupResult r = cleanup();
        assertThat(r.staleVideos()).isEqualTo(3);
        assertThat(itemTitles(teacher, s)).containsExactly("terminada", "reciente");
        assertThat(videoStatusOf(finished)).isEqualTo("PROCESSING");
        assertThat(queued(vExpired)).isTrue();
        assertThat(queued(vGone)).isTrue();
        assertThat(queued(vAlready)).isTrue();
        assertThat(queued(vFinished)).isFalse();
        assertThat(queued(vRecent)).isFalse();
        assertThat(service.count("GET", "/v1/videos/" + vRecent)).isZero();
    }

    @Test
    void nothingIsRemovedWhenTheServiceCannotBeRead() {
        String s = section("Vídeos");
        String item = serviceVideoItem(s, "callada.mp4", 10);
        String vid = serviceIdOf(item);
        createdAgo(vid, "49 hours");
        service.failWith("GET", "/v1/videos/*", 500, "INTERNAL");
        assertThat(cleanup().staleVideos()).isZero();
        assertThat(itemTitles(teacher, s)).containsExactly("callada");
        assertThat(queued(vid)).isFalse();
    }

    /** Un 200 con JSON roto en un vídeo no tumba el sondeo: ese se queda como estaba y los demás se releen. */
    @Test
    void aMalformedReadOfOneVideoDoesNotStopThePoll() {
        String s = section("Vídeos");
        String broken = serviceVideoItem(s, "rota.mp4", 10);
        String fine = serviceVideoItem(s, "buena.mp4", 10);
        String vBroken = serviceIdOf(broken);
        String vFine = serviceIdOf(fine);
        service.setStatus(vBroken, "processing", null, null);
        service.setStatus(vFine, "processing", null, null);
        service.respondRaw("GET", "/v1/videos/" + vBroken, 200, "{\"id\": no es json");
        quietFor(vBroken, "4 minutes");
        quietFor(vFine, "4 minutes");
        poll();
        assertThat(service.count("GET", "/v1/videos/" + vBroken)).isEqualTo(1);
        assertThat(videoStatusOf(broken)).isEqualTo("CREATED");
        assertThat(videoStatusOf(fine)).isEqualTo("PROCESSING");
    }

    /** El servicio responde 404 a ese vídeo (como si lo hubieran borrado fuera de AV). */
    private void failGone(String vid) { service.failWith("GET", "/v1/videos/" + vid, 404, "NOT_FOUND"); }
}
