package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialVideoQuotaTest extends MaterialFlowSupport {

    @Autowired PlatformSettings settings;

    String quota() { return "/api/tenant/courses/" + courseId + "/material/quota"; }

    @AfterEach
    void clearDefaults() {
        UUID root = BunnyTestSettings.rootId(dataSource);
        for (String k : SettingKeys.MATERIAL_DEFAULTS) settings.clear(root, k);
    }

    void video(String status, Long sizeBytes, Long declared) {
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, size_bytes, declared_size_bytes)
                VALUES (?, ?, 'BUNNY', ?, 'V', ?, ?, ?)""", UUID.randomUUID(), t.tenantId(), UUID.randomUUID().toString(), status, sizeBytes, declared));
    }

    @Test
    void videoUsageCountsRealSizeOfReadyVideosPlusReservationsOfPendingOnes() {
        var empty = api.get(teacher, quota());
        assertThat(empty).hasStatusOk().bodyJson().extractingPath("$.videoBytesUsed").isEqualTo(0);
        assertThat(empty).bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(21_474_836_480L);
        assertThat(empty).bodyJson().extractingPath("$.maxVideoBytes").isEqualTo(1_073_741_824);
        assertThat(empty).bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");

        video("CREATED", null, 100L);
        video("PROCESSING", null, 200L);
        video("READY", 300L, 999L);       // real, no declarado
        video("READY", 0L, 50L);          // Bunny aún sin tamaño: cuenta lo declarado
        video("FAILED", null, 7_000L);    // no cuenta
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.videoBytesUsed").isEqualTo(650);
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(0);
    }

    @Test
    void institutionVideoQuotaWinsOverPlatformDefaults() {
        settings.update(BunnyTestSettings.rootId(dataSource), Map.of(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, "1000",
                SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES, "400"));
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(1000);
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO tenant_quota(tenant_id, video_bytes_limit, max_video_bytes) VALUES (?, 5000, 900)
                ON CONFLICT (tenant_id) DO UPDATE SET video_bytes_limit = 5000, max_video_bytes = 900""", t.tenantId()));
        var r = api.get(teacher, quota());
        assertThat(r).bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(5000);
        assertThat(r).bodyJson().extractingPath("$.maxVideoBytes").isEqualTo(900);
    }

    void s3Video(String status, long declared, Long size, int hoursAgo) {
        UUID asset = UUID.randomUUID();
        tenantSql(jdbc -> {
            jdbc.update("""
                    INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose, created_at)
                    VALUES (?, ?, ?, 'video/mp4', ?, 'v.mp4', 'PRIVATE', ?, 'COURSE_VIDEO', now() - make_interval(hours => ?))""",
                    asset, t.tenantId(), "t/" + t.tenantId() + "/prv/2026/" + asset, size == null ? declared : size,
                    "READY".equals(status) ? "READY" : "PENDING", hoursAgo);
            jdbc.update("""
                    INSERT INTO media_video(id, tenant_id, provider, external_id, asset_id, title, status, size_bytes, declared_size_bytes, created_at)
                    VALUES (?, ?, 'S3', ?, ?, 'V', ?, ?, ?, now() - make_interval(hours => ?))""",
                    UUID.randomUUID(), t.tenantId(), asset.toString(), asset, status, size, declared, hoursAgo);
        });
    }

    @Test
    void oneVideoQuotaForS3AndBunnyWhileVideoAssetsNeverCountAsFiles() {
        video("READY", 300L, 999L);               // Bunny listo: real
        s3Video("READY", 400, 400L, 0);           // S3 listo: real
        s3Video("CREATED", 100, null, 1);         // S3 subiendo: declarado
        s3Video("CREATED", 5_000, null, 25);      // S3 abandonado (> 24 h): no cuenta
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.videoBytesUsed").isEqualTo(800);
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(0);
    }

    @Test
    void pendingVideoAssetsDoNotBlockFileUploads() {
        setQuota(1_000L, null);
        s3Video("CREATED", 900, null, 0);
        assertThat(requestTicket(teacher, "a.pdf", "application/pdf", 500)).hasStatus(201);
    }

    @Test
    void onS3TheMaxPerVideoIsCappedAtTheTechnicalCeiling() {
        setVideoQuota(null, 5_368_709_120L);
        var r = api.get(teacher, quota());
        assertThat(r).bodyJson().extractingPath("$.maxVideoBytes").isEqualTo(1_073_741_824);
        assertThat(r).bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");
        setBunnyEnabled(true);                    // con permiso pero sin Bunny configurado sigue siendo S3
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");
    }
}
