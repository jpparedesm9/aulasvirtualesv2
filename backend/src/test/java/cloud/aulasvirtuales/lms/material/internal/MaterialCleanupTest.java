package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.doAnswer;

import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import java.time.Year;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialCleanupTest extends VideoServiceFlowSupport {

    @Autowired MaterialJobs jobs;
    @Autowired Assets assets;
    @MockitoSpyBean Videos videos;

    MaterialService.CleanupResult cleanup() { return TenantContext.runAs(t.tenantId(), () -> jobs.cleanup()); }

    void age(String sql, Object id) { tenantSql(jdbc -> jdbc.update(sql, id)); }

    UUID readyMaterialWithoutItem(String name) {
        UploadTicket ticket = TenantContext.runAs(t.tenantId(), () -> assets.requestUpload(
                new UploadRequest(name, "application/pdf", 4, UploadRequest.Visibility.PRIVATE, AssetPurpose.COURSE_MATERIAL), t.adminUserId()));
        storage.put(key(ticket.assetId().toString()), "application/pdf", new byte[4]);
        TenantContext.runAs(t.tenantId(), () -> assets.complete(ticket.assetId()));
        return ticket.assetId();
    }

    /** The reservation expired in the service: it reports the upload as failed. */
    void expireInService(String vid) {
        service.setStatus(vid, "failed", null, null);
        service.setError(vid, "UPLOAD_EXPIRED");
    }

    void createdAgo(String vid, String interval) {
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET created_at = now() - ?::interval WHERE external_id = ?", interval, vid));
    }

    @Test
    void abandonedVideoUploadsAreRemovedAfter48Hours() {
        String s = section("Vídeos");
        String old = serviceVideoItem(s, "vieja.mp4", 100);
        String recent = serviceVideoItem(s, "nueva.mp4", 100);
        String oldId = serviceIdOf(old);
        String recentId = serviceIdOf(recent);
        createdAgo(oldId, "49 hours");
        expireInService(oldId);

        MaterialService.CleanupResult r = cleanup();
        assertThat(r.staleVideos()).isEqualTo(1);
        assertThat(itemTitles(teacher, s)).containsExactly("nueva");
        assertThat((java.util.List<Object>) cloud.aulasvirtuales.lms.support.TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[*].position"))
                .containsExactly(0);                                // dense positions after removing the item
        assertThat(deletionQueued(oldId)).isTrue();
        assertThat(deletionQueued(recentId)).isFalse();
        assertThat(videoBytesUsed()).isEqualTo(100);
    }

    @Test
    void videosThatFinishedUploadingAreNeverCleanedAsAbandoned() {
        String s = section("Vídeos");
        String vid = serviceIdOf(serviceVideoItem(s, "procesando.mp4", 100));
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET status = 'PROCESSING', created_at = now() - interval '72 hours' WHERE external_id = ?", vid));
        assertThat(cleanup().staleVideos()).isZero();
        assertThat(itemTitles(teacher, s)).containsExactly("procesando");
    }

    /** If the upload finishes between the re-read in the service and the course lock, the video and its item are kept. */
    @Test
    void anUploadThatFinishesWhileWaitingForTheCourseLockIsKept() {
        String s = section("Vídeos");
        String vid = serviceIdOf(serviceVideoItem(s, "tardia.mp4", 100));
        createdAgo(vid, "49 hours");
        expireInService(vid);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(inv -> {
            Object confirmed = inv.callRealMethod();
            // the service reported it as expired, but meanwhile the webhook left the video in PROCESSING
            calls.incrementAndGet();
            age("UPDATE media_video SET status = 'PROCESSING', error = NULL WHERE external_id = ?", vid);
            return confirmed;
        }).when(videos).confirmAbandoned(anyCollection());

        assertThat(cleanup().staleVideos()).isZero();
        assertThat(calls).hasValue(1);
        assertThat(itemTitles(teacher, s)).containsExactly("tardia");
        assertThat(deletionQueued(vid)).isFalse();
    }

    /** I-2: a restored backup brings the CREATED row from days ago, but the video finished in the service: it is re-read and kept. */
    @Test
    void anOldCreatedRowWhoseVideoIsReadyInTheServiceIsKept() {
        String s = section("Vídeos");
        String item = serviceVideoItem(s, "restaurada.mp4", 100);
        String vid = serviceIdOf(item);
        createdAgo(vid, "10 days");
        service.setStatus(vid, "ready", 60.0, 500L);

        assertThat(cleanup().staleVideos()).isZero();
        assertThat(itemTitles(teacher, s)).containsExactly("restaurada");
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(deletionQueued(vid)).isFalse();
        assertThat(service.count("GET", "/v1/videos/" + vid)).isEqualTo(1);
    }

    /** I-2: if the service no longer knows the video (404), the abandoned upload is cleaned up. */
    @Test
    void anAbandonedUploadThatTheServiceNoLongerKnowsIsRemoved() {
        String s = section("Vídeos");
        String vid = serviceIdOf(serviceVideoItem(s, "perdida.mp4", 100));
        createdAgo(vid, "49 hours");
        service.failWith("GET", "/v1/videos/" + vid, 404, "NOT_FOUND");

        assertThat(cleanup().staleVideos()).isEqualTo(1);
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(videoBytesUsed()).isZero();
        tenantSql(jdbc -> assertThat(jdbc.queryForObject("SELECT count(*) FROM media_video WHERE external_id = ?", Integer.class, vid)).isZero());
    }

    /** I-2: if the service does not respond nothing is decided (retried on the next pass). */
    @Test
    void nothingIsRemovedWhenTheServiceCannotBeRead() {
        String s = section("Vídeos");
        String vid = serviceIdOf(serviceVideoItem(s, "callada.mp4", 100));
        createdAgo(vid, "49 hours");
        service.failWith("GET", "/v1/videos/*", 500, "INTERNAL");

        assertThat(cleanup().staleVideos()).isZero();
        assertThat(itemTitles(teacher, s)).containsExactly("callada");
        assertThat(deletionQueued(vid)).isFalse();
    }

    /** M-4: without the video service configured the video phase is skipped entirely; the rest of the cleanup goes on. */
    @Test
    void withoutTheVideoServiceTheVideoPhaseIsSkipped() {
        String s = section("Vídeos");
        String vid = serviceIdOf(serviceVideoItem(s, "huerfana.mp4", 100));
        createdAgo(vid, "49 hours");
        String pending = ticket(teacher, "nunca-subido.pdf", "application/pdf", 4);
        age("UPDATE asset SET created_at = now() - interval '25 hours' WHERE id = ?::uuid", pending);
        VideoServiceTestSettings.clear(settings, rootId);

        MaterialService.CleanupResult r = cleanup();
        assertThat(r.staleVideos()).isZero();
        assertThat(r.pendingAssets()).isEqualTo(1);
        assertThat(itemTitles(teacher, s)).containsExactly("huerfana");
        assertThat(service.count("GET", "/v1/videos/*")).isZero();
        assertThat(deletionQueued(vid)).isFalse();
    }

    @Test
    void pendingAndOrphanedFilesAreDeletedAfter24HoursButReferencedOnesStay() {
        String s = section("Archivos");
        String pending = ticket(teacher, "nunca-subido.pdf", "application/pdf", 4);
        age("UPDATE asset SET created_at = now() - interval '25 hours' WHERE id = ?::uuid", pending);
        String freshPending = ticket(teacher, "subiendo.pdf", "application/pdf", 4);

        UUID orphan = readyMaterialWithoutItem("huerfano.pdf");
        age("UPDATE asset SET completed_at = now() - interval '25 hours' WHERE id = ?", orphan);
        UUID freshOrphan = readyMaterialWithoutItem("recien.pdf");

        String used = uploadFile(s, "usado.pdf", "application/pdf", new byte[]{1, 2, 3, 4});
        tenantSql(jdbc -> jdbc.update("UPDATE asset SET completed_at = now() - interval '25 hours' WHERE purpose = 'COURSE_MATERIAL' AND original_filename = 'usado.pdf'"));

        MaterialService.CleanupResult r = cleanup();
        assertThat(r.pendingAssets()).isEqualTo(1);
        assertThat(r.orphanAssets()).isEqualTo(1);
        assertThat(TenantContext.runAs(t.tenantId(), () -> assets.find(UUID.fromString(pending)))).isEmpty();
        assertThat(TenantContext.runAs(t.tenantId(), () -> assets.find(UUID.fromString(freshPending)))).isPresent();
        assertThat(TenantContext.runAs(t.tenantId(), () -> assets.find(orphan))).isEmpty();
        assertThat(storage.exists(key(orphan.toString()))).isFalse();
        assertThat(TenantContext.runAs(t.tenantId(), () -> assets.find(freshOrphan))).isPresent();
        assertThat(itemTitles(teacher, s)).containsExactly("usado");
        assertThat(api.get(teacher, "/api/tenant/items/" + used + "/file?disposition=attachment")).hasStatusOk();
    }

    /** Seguridad: el barrido de huérfanos solo mira material de curso (no logos) y nunca toca otra institución. */
    @Test
    void readyBrandingAndOtherInstitutionsAreNeverSwept() {
        UploadTicket logo = TenantContext.runAs(t.tenantId(), () -> assets.requestUpload(
                new UploadRequest("logo.png", "image/png", 4, UploadRequest.Visibility.PUBLIC, AssetPurpose.BRANDING), t.adminUserId()));
        String logoKey = "t/" + t.tenantId() + "/pub/" + Year.now() + "/" + logo.assetId();
        storage.put(logoKey, "image/png", new byte[4]);
        TenantContext.runAs(t.tenantId(), () -> assets.complete(logo.assetId()));
        age("UPDATE asset SET completed_at = now() - interval '30 days' WHERE id = ?", logo.assetId());

        TestFixtures.ProvisionedTenant other = fixtures.provision("matx");
        UploadTicket foreign = TenantContext.runAs(other.tenantId(), () -> assets.requestUpload(
                new UploadRequest("ajeno.pdf", "application/pdf", 4, UploadRequest.Visibility.PRIVATE, AssetPurpose.COURSE_MATERIAL),
                other.adminUserId()));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(st -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, other.tenantId().toString());
            jdbc.update("UPDATE asset SET created_at = now() - interval '30 days' WHERE id = ?", foreign.assetId());
        });

        MaterialService.CleanupResult r = cleanup();
        assertThat(r.pendingAssets()).isZero();
        assertThat(r.orphanAssets()).isZero();
        assertThat(TenantContext.runAs(t.tenantId(), () -> assets.find(logo.assetId()))).isPresent();
        assertThat(storage.exists(logoKey)).isTrue();
        assertThat(TenantContext.runAs(other.tenantId(), () -> assets.find(foreign.assetId()))).isPresent();
    }
}
