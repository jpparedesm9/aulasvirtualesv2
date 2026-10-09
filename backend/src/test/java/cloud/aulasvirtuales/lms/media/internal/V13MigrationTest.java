package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** V13 sobre una base con datos de V12 (como producción): los vídeos, assets y cuotas existentes sobreviven con los valores por defecto. */
class V13MigrationTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    DriverManagerDataSource admin;
    DriverManagerDataSource db;
    String database;

    @BeforeEach
    void databaseAtV12() {
        String url = env.getRequiredProperty("spring.flyway.url");
        String user = env.getRequiredProperty("spring.flyway.user");
        String password = env.getRequiredProperty("spring.flyway.password");
        admin = new DriverManagerDataSource(url, user, password);
        database = "v13_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        new JdbcTemplate(admin).execute("CREATE DATABASE " + database);
        db = new DriverManagerDataSource(url.replaceFirst("(jdbc:postgresql://[^/]+/)[^?]*", "$1" + database), user, password);
        Flyway.configure().dataSource(db).locations("classpath:db/migration").target("12").load().migrate();
    }

    @AfterEach
    void dropDatabase() {
        new JdbcTemplate(admin).execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
    }

    @Test
    void existingVideosAssetsAndQuotasSurviveV13() {
        JdbcTemplate j = new JdbcTemplate(db);
        UUID tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, 'v13', 'V13', 'ACTIVE')", tenant);
        j.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, size_bytes) VALUES (?, ?, 'BUNNY', ?, 'B', 'READY', 500)",
                UUID.randomUUID(), tenant, UUID.randomUUID().toString());
        j.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status) VALUES (?, ?, 'YOUTUBE', 'dQw4w9WgXcQ', 'Y', 'READY')",
                UUID.randomUUID(), tenant);
        j.update("INSERT INTO tenant_quota(tenant_id, video_bytes_limit) VALUES (?, 1000)", tenant);
        j.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'application/pdf', 4, 'g.pdf', 'PRIVATE', 'READY', 'COURSE_MATERIAL')""",
                UUID.randomUUID(), tenant, "t/" + tenant + "/prv/2026/g");

        Flyway.configure().dataSource(db).locations("classpath:db/migration").target("13").load().migrate();

        assertThat(j.queryForObject("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1", String.class))
                .isEqualTo("13");
        assertThat(j.queryForList("SELECT provider FROM media_video ORDER BY provider", String.class)).containsExactly("BUNNY", "YOUTUBE");
        assertThat(j.queryForObject("SELECT count(*) FROM media_video WHERE asset_id IS NOT NULL", Integer.class)).isZero();
        assertThat(j.queryForObject("SELECT bunny_enabled FROM tenant_quota WHERE tenant_id = ?", Boolean.class, tenant)).isFalse();
        assertThat(j.queryForObject("SELECT video_bytes_limit FROM tenant_quota WHERE tenant_id = ?", Long.class, tenant)).isEqualTo(1000L);
        assertThat(j.queryForObject("SELECT purpose FROM asset", String.class)).isEqualTo("COURSE_MATERIAL");
    }
}
