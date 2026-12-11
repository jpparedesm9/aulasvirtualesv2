package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Invariantes de V13: un vídeo S3 apunta a un único asset (y solo los S3 lo hacen); ese asset no se puede borrar mientras exista. */
class VideoS3SchemaTest extends AbstractIntegrationTest {

    @Autowired Environment env;
    @Autowired TestFixtures fixtures;

    JdbcTemplate owner;
    UUID tenant;

    @BeforeEach
    void seed() {
        owner = new JdbcTemplate(new DriverManagerDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password")));
        tenant = fixtures.provision("vs3").tenantId();
    }

    private UUID asset(String purpose) {
        UUID id = UUID.randomUUID();
        owner.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'video/mp4', 10, 'clase.mp4', 'PRIVATE', 'PENDING', ?)""",
                id, tenant, "t/" + tenant + "/prv/2026/" + id, purpose);
        return id;
    }

    /** The video service console refuses to change project while any institution has its videos: leave none behind. */
    @AfterEach
    void deleteServiceVideos() {
        owner.update("DELETE FROM media_video WHERE provider = 'VIDEO_SERVICE'");
    }

    private void video(String provider, String externalId, UUID assetId) {
        owner.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, asset_id) VALUES (?, ?, ?, ?, 'Vídeo', 'CREATED', ?)",
                UUID.randomUUID(), tenant, provider, externalId, assetId);
    }

    @Test
    void courseVideoIsAValidAssetPurpose() {
        asset("COURSE_VIDEO");
        assertThatThrownBy(() -> asset("OTRO")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void anS3VideoNeedsExactlyOneAssetAndOnlyS3VideosHaveOne() {
        UUID a = asset("COURSE_VIDEO");
        video("S3", a.toString(), a);
        assertThatThrownBy(() -> video("S3", UUID.randomUUID().toString(), null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> video("S3", UUID.randomUUID().toString(), a)).isInstanceOf(DataIntegrityViolationException.class);
        UUID b = asset("COURSE_VIDEO");
        assertThatThrownBy(() -> video("VIDEO_SERVICE", UUID.randomUUID().toString(), b)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> video("VIMEO", "x", null)).isInstanceOf(DataIntegrityViolationException.class);
        video("VIDEO_SERVICE", UUID.randomUUID().toString(), null);             // the video service and YouTube have no asset
        video("YOUTUBE", "dQw4w9WgXcQ", null);
    }

    @Test
    void aVideoAssetCannotBeDeletedWhileItsVideoExists() {
        UUID a = asset("COURSE_VIDEO");
        video("S3", a.toString(), a);
        assertThatThrownBy(() -> owner.update("DELETE FROM asset WHERE id = ?", a)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void noVideoProviderIsAssignedByDefault() {
        owner.update("INSERT INTO tenant_quota(tenant_id) VALUES (?) ON CONFLICT (tenant_id) DO NOTHING", tenant);
        assertThat(owner.queryForObject("SELECT video_provider FROM tenant_quota WHERE tenant_id = ?", String.class, tenant)).isNull();
    }
}
