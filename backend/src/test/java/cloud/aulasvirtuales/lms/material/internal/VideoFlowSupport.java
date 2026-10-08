package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** MaterialFlowSupport + Bunny configurado contra FakeBunny. Cada subclase lleva @Import(MaterialFlowSupport.MemoryStorage.class). */
abstract class VideoFlowSupport extends MaterialFlowSupport {

    @Autowired PlatformSettings settings;

    final FakeBunny bunny = FakeBunny.get();
    UUID rootId;

    @BeforeEach
    void configureBunny() {
        bunny.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        BunnyTestSettings.configure(settings, rootId);
    }

    @AfterEach
    void clearBunny() { BunnyTestSettings.clear(settings, rootId); }

    MvcTestResult requestVideoUpload(String token, String sectionId, String filename, long size) {
        return api.post(token, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"%s\",\"sizeBytes\":%d,\"contentType\":\"video/mp4\"}".formatted(sectionId, filename, size));
    }

    /** Pide la subida como lo hace el navegador y devuelve el id del ítem creado. */
    String videoItem(String sectionId, String filename, long size) {
        var r = requestVideoUpload(teacher, sectionId, filename, size);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.itemId");
    }

    String guidOf(String itemId) { return videoField(itemId, "externalId"); }

    String videoIdOf(String itemId) { return videoField(itemId, "videoId"); }

    String videoStatusOf(String itemId) { return videoField(itemId, "status"); }

    private String videoField(String itemId, String field) {
        List<Object> values = TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + itemId + "')].video." + field);
        return values.get(0).toString();
    }

    long videoBytesUsed() {
        return ((Number) TenantApi.json(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota"), "$.videoBytesUsed")).longValue();
    }

    void setVideoQuota(Long limit, Long max) {
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO tenant_quota(tenant_id, video_bytes_limit, max_video_bytes) VALUES (?, ?, ?)
                ON CONFLICT (tenant_id) DO UPDATE SET video_bytes_limit = EXCLUDED.video_bytes_limit, max_video_bytes = EXCLUDED.max_video_bytes""",
                t.tenantId(), limit, max));
    }

    boolean deletionQueued(String guid) {
        return new JdbcTemplate(dataSource).queryForObject("SELECT count(*) FROM media_remote_deletion WHERE external_id = ?", Integer.class, guid) == 1;
    }

    /** Implementación propia del test (no la del servicio). */
    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
