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
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.TestFixtures;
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
class MaterialCleanupTest extends VideoFlowSupport {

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

    @Test
    void abandonedVideoUploadsAreRemovedAfter48Hours() {
        String s = section("Vídeos");
        String old = videoItem(s, "vieja.mp4", 100);
        String recent = videoItem(s, "nueva.mp4", 100);
        String oldGuid = guidOf(old);
        age("UPDATE media_video SET created_at = now() - interval '49 hours' WHERE external_id = ?", oldGuid);

        MaterialService.CleanupResult r = cleanup();
        assertThat(r.staleVideos()).isEqualTo(1);
        assertThat(itemTitles(teacher, s)).containsExactly("nueva");
        assertThat((java.util.List<Object>) cloud.aulasvirtuales.lms.support.TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[*].position"))
                .containsExactly(0);                                // posiciones densas tras quitar el ítem
        assertThat(deletionQueued(oldGuid)).isTrue();
        assertThat(deletionQueued(guidOf(recent))).isFalse();
        assertThat(videoBytesUsed()).isEqualTo(100);
    }

    @Test
    void videosThatFinishedUploadingAreNeverCleanedAsAbandoned() {
        String s = section("Vídeos");
        String item = videoItem(s, "procesando.mp4", 100);
        String guid = guidOf(item);
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET status = 'PROCESSING', created_at = now() - interval '72 hours' WHERE external_id = ?", guid));
        assertThat(cleanup().staleVideos()).isZero();
        assertThat(itemTitles(teacher, s)).containsExactly("procesando");
    }

    /** Si la subida termina entre la relectura en Bunny y el bloqueo del curso, el vídeo y su ítem se conservan. */
    @Test
    void anUploadThatFinishesWhileWaitingForTheCourseLockIsKept() {
        String s = section("Vídeos");
        String item = videoItem(s, "tardia.mp4", 100);
        String guid = guidOf(item);
        age("UPDATE media_video SET created_at = now() - interval '49 hours' WHERE external_id = ?", guid);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(inv -> {
            Object confirmed = inv.callRealMethod();
            // Bunny aún decía «Created», pero entretanto el webhook dejó el vídeo en PROCESSING
            calls.incrementAndGet();
            age("UPDATE media_video SET status = 'PROCESSING' WHERE external_id = ?", guid);
            return confirmed;
        }).when(videos).confirmAbandoned(anyCollection());

        assertThat(cleanup().staleVideos()).isZero();
        assertThat(calls).hasValue(1);
        assertThat(itemTitles(teacher, s)).containsExactly("tardia");
        assertThat(deletionQueued(guid)).isFalse();
    }

    /** I-2: un respaldo restaurado trae la fila CREATED de hace días, pero en Bunny el vídeo terminó: se relee y no se borra. */
    @Test
    void anOldCreatedRowWhoseVideoIsReadyInBunnyIsKept() {
        String s = section("Vídeos");
        String item = videoItem(s, "restaurada.mp4", 100);
        String guid = guidOf(item);
        age("UPDATE media_video SET created_at = now() - interval '10 days' WHERE external_id = ?", guid);
        bunny.setStatus(guid, 4, 60, 500);

        assertThat(cleanup().staleVideos()).isZero();
        assertThat(itemTitles(teacher, s)).containsExactly("restaurada");
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(deletionQueued(guid)).isFalse();
        assertThat(bunny.count("GET", "/videos/" + guid)).isEqualTo(1);
    }

    /** I-2: si Bunny ya no conoce el vídeo (404), la subida abandonada sí se limpia. */
    @Test
    void anAbandonedUploadThatBunnyNoLongerKnowsIsRemoved() {
        String s = section("Vídeos");
        String item = videoItem(s, "perdida.mp4", 100);
        String guid = guidOf(item);
        age("UPDATE media_video SET created_at = now() - interval '49 hours' WHERE external_id = ?", guid);
        bunny.reset();

        assertThat(cleanup().staleVideos()).isEqualTo(1);
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(videoBytesUsed()).isZero();
        tenantSql(jdbc -> assertThat(jdbc.queryForObject("SELECT count(*) FROM media_video WHERE external_id = ?", Integer.class, guid)).isZero());
    }

    /** I-2: si Bunny no responde no se decide nada (se reintenta en la siguiente pasada). */
    @Test
    void nothingIsRemovedWhenBunnyCannotBeRead() {
        String s = section("Vídeos");
        String item = videoItem(s, "callada.mp4", 100);
        String guid = guidOf(item);
        age("UPDATE media_video SET created_at = now() - interval '49 hours' WHERE external_id = ?", guid);
        bunny.failWith("GET", "/videos/", 500);

        assertThat(cleanup().staleVideos()).isZero();
        assertThat(itemTitles(teacher, s)).containsExactly("callada");
        assertThat(deletionQueued(guid)).isFalse();
    }

    /** M-4: sin Bunny configurado la fase de vídeos se salta entera (ni lecturas ni borrados); el resto de la limpieza sigue. */
    @Test
    void withoutBunnyTheVideoPhaseIsSkipped() {
        String s = section("Vídeos");
        String item = videoItem(s, "huerfana.mp4", 100);
        String guid = guidOf(item);
        age("UPDATE media_video SET created_at = now() - interval '49 hours' WHERE external_id = ?", guid);
        String pending = ticket(teacher, "nunca-subido.pdf", "application/pdf", 4);
        age("UPDATE asset SET created_at = now() - interval '25 hours' WHERE id = ?::uuid", pending);
        BunnyTestSettings.clear(settings, rootId);

        MaterialService.CleanupResult r = cleanup();
        assertThat(r.staleVideos()).isZero();
        assertThat(r.pendingAssets()).isEqualTo(1);
        assertThat(itemTitles(teacher, s)).containsExactly("huerfana");
        assertThat(bunny.count("GET", "/videos")).isZero();
        assertThat(deletionQueued(guid)).isFalse();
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
