package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/** Borrado y limpieza de vídeos S3: nada queda en R2 ni en la cuota, y el barrido de huérfanos nunca toca un vídeo (ADR-0028). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class S3VideoCleanupTest extends MaterialFlowSupport {

    @Autowired MaterialJobs jobs;

    MaterialService.CleanupResult cleanup() { return TenantContext.runAs(t.tenantId(), () -> jobs.cleanup()); }

    void age(String sql, Object id) { tenantSql(jdbc -> jdbc.update(sql, id)); }

    int rows(String sql, Object id) {
        int[] n = {0};
        tenantSql(jdbc -> n[0] = jdbc.queryForObject(sql, Integer.class, id));
        return n[0];
    }

    @Test
    void abandonedS3UploadsAreRemovedAfter24HoursWithTheirItemAssetAndObject() {
        String s = section("Vídeos");
        var old = requestS3Video(teacher, s, "abandonado.mp4", "video/mp4", 10);
        String asset = TenantApi.json(old, "$.assetId");
        storage.put(key(asset), "video/mp4", new byte[10]);                   // el PUT llegó, «completar» nunca
        requestS3Video(teacher, s, "reciente.mp4", "video/mp4", 10);
        age("UPDATE media_video SET created_at = now() - interval '25 hours' WHERE asset_id = ?::uuid", asset);
        age("UPDATE asset SET created_at = now() - interval '25 hours' WHERE id = ?::uuid", asset);

        MaterialService.CleanupResult r = cleanup();
        assertThat(r.staleS3Videos()).isEqualTo(1);
        assertThat(r.pendingAssets()).isZero();                               // el asset del vídeo lo borra su propia fase
        assertThat(itemTitles(teacher, s)).containsExactly("reciente");
        assertThat(storage.exists(key(asset))).isFalse();
        assertThat(rows("SELECT count(*) FROM asset WHERE id = ?::uuid", asset)).isZero();
        assertThat(rows("SELECT count(*) FROM media_video WHERE asset_id = ?::uuid", asset)).isZero();
        assertThat(quota("videoBytesUsed")).isEqualTo(10);
    }

    @Test
    void stalePendingSweepSkipsVideoAssetsSoTheForeignKeyNeverBreaksTheCleanup() {
        String s = section("Vídeos");
        var r = requestS3Video(teacher, s, "carrera.mp4", "video/mp4", 10);
        String asset = TenantApi.json(r, "$.assetId");
        age("UPDATE asset SET created_at = now() - interval '25 hours' WHERE id = ?::uuid", asset);   // asset viejo, vídeo aún no
        MaterialService.CleanupResult res = cleanup();
        assertThat(res.pendingAssets()).isZero();
        assertThat(res.staleS3Videos()).isZero();
        assertThat(itemTitles(teacher, s)).containsExactly("carrera");
    }

    @Test
    void completedS3VideosAreNeverSweptAsOrphansOrAbandoned() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[10]);
        String asset = (String) itemVideo(item, "externalId");
        age("UPDATE asset SET completed_at = now() - interval '30 days', created_at = now() - interval '30 days' WHERE id = ?::uuid", asset);
        age("UPDATE media_video SET created_at = now() - interval '30 days' WHERE asset_id = ?::uuid", asset);
        MaterialService.CleanupResult r = cleanup();
        assertThat(r.orphanAssets()).isZero();
        assertThat(r.staleS3Videos()).isZero();
        assertThat(storage.exists(key(asset))).isTrue();
        assertThat(api.get(teacher, "/api/tenant/items/" + item + "/playback")).hasStatusOk();
    }

    @Test
    void deletingAnS3VideoItemOrItsSectionDeletesTheVideoTheAssetAndTheObject() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[10]);
        String asset = (String) itemVideo(item, "externalId");
        assertThat(api.delete(teacher, "/api/tenant/items/" + item)).hasStatus(204);
        assertThat(storage.exists(key(asset))).isFalse();
        assertThat(rows("SELECT count(*) FROM asset WHERE id = ?::uuid", asset)).isZero();
        assertThat(rows("SELECT count(*) FROM media_video WHERE asset_id = ?::uuid", asset)).isZero();
        assertThat(quota("videoBytesUsed")).isEqualTo(0);

        String other = section("Otra");
        String inSection = s3VideoItem(other, "otra.mp4", new byte[5]);
        String otherAsset = (String) itemVideo(inSection, "externalId");
        assertThat(api.delete(teacher, "/api/tenant/sections/" + other)).hasStatus(204);
        assertThat(storage.exists(key(otherAsset))).isFalse();
    }
}
