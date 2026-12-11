package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/** Invariantes de V11 que la aplicación no debe poder romper: un tipo de ítem = sus columnas, posiciones únicas, ids de vídeo. */
class MaterialSchemaTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired DataSource appDataSource;

    DriverManagerDataSource ownerDs;
    JdbcTemplate owner;
    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    UUID courseId;

    @BeforeEach
    void seed() {
        ownerDs = new DriverManagerDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"));
        owner = new JdbcTemplate(ownerDs);
        t = fixtures.provision("msch");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = course("SCH" + (System.nanoTime() % 100_000));
    }

    private UUID course(String code) {
        return UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"%s\",\"fullName\":\"Esquema\"}".formatted(code)), "$.id"));
    }

    private UUID section(UUID course, int position) {
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?,?,?,?,?)",
                id, t.tenantId(), course, "S" + position, position);
        return id;
    }

    private void item(UUID course, UUID section, String kind, int position, String linkUrl) {
        owner.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, link_url) VALUES (?,?,?,?,?,?,?,?)",
                UUID.randomUUID(), t.tenantId(), course, section, kind, "Ítem", position, linkUrl);
    }

    /** The video service console refuses to change project while any institution has its videos: leave none behind. */
    @AfterEach
    void deleteServiceVideos() {
        owner.update("DELETE FROM media_video WHERE provider = 'VIDEO_SERVICE'");
    }

    private void video(UUID tenant, String provider, String externalId) {
        owner.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status) VALUES (?,?,?,?,?,'READY')",
                UUID.randomUUID(), tenant, provider, externalId, "Vídeo");
    }

    @Test
    void eachKindOnlyAcceptsItsOwnColumns() {
        UUID s = section(courseId, 0);
        item(courseId, s, "LINK", 0, "https://example.org");
        assertThatThrownBy(() -> item(courseId, s, "LINK", 1, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> item(courseId, s, "FILE", 1, "https://example.org")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> item(courseId, s, "VIDEO", 1, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> item(courseId, s, "PAGE", 1, null)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void anItemCannotPointToASectionOfAnotherCourse() {
        UUID s = section(courseId, 0);
        UUID other = course("OTRO" + (System.nanoTime() % 100_000));
        assertThatThrownBy(() -> item(other, s, "LINK", 0, "https://example.org")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void positionsAreUniquePerCourseButCanBeSwappedInOneTransaction() {
        UUID a = section(courseId, 0);
        UUID b = section(courseId, 1);
        TransactionTemplate tx = new TransactionTemplate(new JdbcTransactionManager(ownerDs));
        tx.executeWithoutResult(s -> {
            owner.update("UPDATE course_section SET position = 1 WHERE id = ?", a);
            owner.update("UPDATE course_section SET position = 0 WHERE id = ?", b);
        });
        assertThat(owner.queryForObject("SELECT position FROM course_section WHERE id = ?", Integer.class, a)).isEqualTo(1);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> owner.update("UPDATE course_section SET position = 1 WHERE id = ?", b)))
                .hasStackTraceContaining("course_section_position_uq");
    }

    @Test
    void draftsHaveNoPublicationDateAndTheOthersDo() {
        assertThatThrownBy(() -> owner.update("INSERT INTO course_section(id, tenant_id, course_id, title, position, status, publish_at) VALUES (?,?,?,'X',0,'DRAFT',now())",
                UUID.randomUUID(), t.tenantId(), courseId)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> owner.update("INSERT INTO course_section(id, tenant_id, course_id, title, position, status) VALUES (?,?,?,'X',0,'SCHEDULED')",
                UUID.randomUUID(), t.tenantId(), courseId)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void videoServiceIdsAreGloballyUniqueWhileYouTubeIdsMayRepeat() {
        TestFixtures.ProvisionedTenant other = fixtures.provision("msch2");
        video(t.tenantId(), "YOUTUBE", "dQw4w9WgXcQ");
        video(other.tenantId(), "YOUTUBE", "dQw4w9WgXcQ");
        video(t.tenantId(), "YOUTUBE", "dQw4w9WgXcQ");
        String id = "vid_" + UUID.randomUUID();
        video(t.tenantId(), "VIDEO_SERVICE", id);
        assertThatThrownBy(() -> video(other.tenantId(), "VIDEO_SERVICE", id)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> video(t.tenantId(), "YOUTUBE", "corto")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> video(t.tenantId(), "VIMEO", "dQw4w9WgXcQ")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void assetsDefaultToBrandingPurpose() {
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status) VALUES (?,?,?,?,?,?,?,?)",
                id, t.tenantId(), "t/" + t.tenantId() + "/prv/x/" + id, "image/png", 1, "a.png", "PRIVATE", "PENDING");
        assertThat(owner.queryForObject("SELECT purpose FROM asset WHERE id = ?", String.class, id)).isEqualTo("BRANDING");
        assertThatThrownBy(() -> owner.update("UPDATE asset SET purpose = 'OTRO' WHERE id = ?", id)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aReferencedAssetCannotBeDeleted() {
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status) VALUES (?,?,?,?,?,?,?,?)",
                id, t.tenantId(), "t/" + t.tenantId() + "/prv/x/" + id, "image/png", 1, "a.png", "PRIVATE", "READY");
        UUID s = section(courseId, 0);
        owner.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, asset_id) VALUES (?,?,?,?,'FILE','Archivo',0,?)",
                UUID.randomUUID(), t.tenantId(), courseId, s, id);
        assertThatThrownBy(() -> owner.update("DELETE FROM asset WHERE id = ?", id)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rowsAreInvisibleFromAnotherInstitution() {
        section(courseId, 0);
        TestFixtures.ProvisionedTenant other = fixtures.provision("msch3");
        JdbcTemplate app = new JdbcTemplate(appDataSource);
        TransactionTemplate tx = new TransactionTemplate(new JdbcTransactionManager(appDataSource));
        Integer foreign = tx.execute(s -> {
            app.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, other.tenantId().toString());
            return app.queryForObject("SELECT count(*) FROM course_section", Integer.class);
        });
        Integer mine = tx.execute(s -> {
            app.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return app.queryForObject("SELECT count(*) FROM course_section", Integer.class);
        });
        assertThat(foreign).isZero();
        assertThat(mine).isEqualTo(1);
    }
}
