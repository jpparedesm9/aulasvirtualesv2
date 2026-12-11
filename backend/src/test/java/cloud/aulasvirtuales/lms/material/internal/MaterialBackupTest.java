package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialBackupTest extends MaterialFlowSupport {

    @Test
    void restoringABackupWithFilesBringsTheMaterialBack() {
        String s = section("Unidad 1");
        String l = link(s, "Bibliografía", "https://example.org/libro");
        String v = youtube(s, "https://youtu.be/dQw4w9WgXcQ");
        String f = uploadFile(s, "guia.pdf", "application/pdf", new byte[]{1, 2, 3, 4});
        publishSection(s);
        for (String item : List.of(l, v, f)) publishItem(item);
        String assetId = TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[2].file.assetId");
        setQuota(1_000_000L, 500_000L);

        var job = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":true}");
        assertThat(job).hasStatus(202).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        String backupId = TenantApi.json(job, "$.id");
        var detail = api.get(admin, "/api/tenant/backups/" + backupId);
        assertThat(detail).hasStatusOk().bodyJson().extractingPath("$.stats.course_item").isEqualTo(3);
        assertThat(detail).bodyJson().extractingPath("$.stats.media_video").isEqualTo(1);

        assertThat(api.delete(teacher, "/api/tenant/sections/" + s)).hasStatus(204);       // borra también el PDF de R2
        assertThat(storage.exists(key(assetId))).isFalse();
        setQuota(2_000_000L, 700_000L);                                                       // cambio posterior al respaldo

        assertThat(api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()))).hasStatus(202);
        String teacherAgain = api.login("profe", "ClaveUser123");
        assertThat(itemTitles(teacherAgain, s)).containsExactly("Bibliografía", "Vídeo de YouTube", "guia");
        assertThat(storage.exists(key(assetId))).isTrue();
        String studentAgain = api.login("alumna", "ClaveUser123");
        assertThat(api.get(studentAgain, "/api/tenant/items/" + f + "/file?disposition=inline")).hasStatusOk();

        // mismos ids, integridad referencial y tenant_quota fuera del respaldo (sigue con el valor posterior al respaldo)
        tenantSql(jdbc -> {
            assertThat(jdbc.queryForList("SELECT id::text FROM course_item ORDER BY position", String.class)).containsExactly(l, v, f);
            assertThat(jdbc.queryForObject("SELECT asset_id::text FROM course_item WHERE id = ?::uuid", String.class, f)).isEqualTo(assetId);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM course_item i LEFT JOIN asset a ON a.id = i.asset_id "
                    + "WHERE i.kind = 'FILE' AND a.id IS NULL", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM course_item i LEFT JOIN media_video m ON m.id = i.video_id "
                    + "WHERE i.kind = 'VIDEO' AND m.id IS NULL", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM course_item i LEFT JOIN course_section c ON c.id = i.section_id "
                    + "WHERE c.id IS NULL", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT file_bytes_limit FROM tenant_quota", Long.class)).isEqualTo(2_000_000L);
        });
    }

    @Test
    void restoringABackupBringsBackS3VideosWithTheirObjectButNotTheAssignedProvider() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[]{1, 2, 3, 4, 5});
        String assetId = (String) itemVideo(item, "externalId");
        setVideoProvider(MediaProvider.VIDEO_SERVICE);                                                 // tenant_quota is not part of the backup

        var job = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":true}");
        assertThat(job).hasStatus(202).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        String backupId = TenantApi.json(job, "$.id");
        assertThat(api.get(admin, "/api/tenant/backups/" + backupId)).bodyJson().extractingPath("$.stats.media_video").isEqualTo(1);

        assertThat(api.delete(teacher, "/api/tenant/sections/" + s)).hasStatus(204);
        assertThat(storage.exists(key(assetId))).isFalse();
        setVideoProvider(null);

        assertThat(api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()))).hasStatus(202);
        String teacherAgain = api.login("profe", "ClaveUser123");
        assertThat(itemTitles(teacherAgain, s)).containsExactly("clase");
        assertThat(storage.exists(key(assetId))).isTrue();
        assertThat(api.get(teacherAgain, "/api/tenant/items/" + item + "/playback")).hasStatusOk().bodyJson().extractingPath("$.type").isEqualTo("file");
        tenantSql(jdbc -> {
            assertThat(jdbc.queryForObject("SELECT asset_id::text FROM media_video WHERE provider = 'S3'", String.class)).isEqualTo(assetId);
            assertThat(jdbc.queryForObject("SELECT video_provider FROM tenant_quota", String.class)).isNull();
        });
    }

    @Test
    void restoringABackupMadeWithoutFilesWarnsAboutObjectsThatAreGone() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[]{1, 2, 3});
        String assetId = (String) itemVideo(item, "externalId");
        var backup = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
        assertThat(backup).hasStatus(202).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        String backupId = TenantApi.json(backup, "$.id");

        assertThat(api.delete(teacher, "/api/tenant/sections/" + s)).hasStatus(204);       // borra también el objeto de R2
        assertThat(storage.exists(key(assetId))).isFalse();

        var restore = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(restore).hasStatus(202);
        var detail = api.get(admin, "/api/tenant/backups/" + TenantApi.json(restore, "$.id"));
        assertThat(detail).hasStatusOk().bodyJson().extractingPath("$.stats.filesMissing").isEqualTo(1);
        assertThat(detail).bodyJson().extractingPath("$.stats.warnings").asList().anyMatch(w -> w.toString().contains("not in storage"));
    }
}
