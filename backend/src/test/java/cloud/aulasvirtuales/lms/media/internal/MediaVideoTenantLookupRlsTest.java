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
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * media_video_tenant_by_provider must resolve the institution of a video service video in production, where the table owner is NOT a
 * superuser and FORCE ROW LEVEL SECURITY applies to it too. Reproduced with a database of its own migrated by a NOSUPERUSER NOBYPASSRLS
 * owner and queried with the runtime role aulas_app.
 */
class MediaVideoTenantLookupRlsTest extends AbstractIntegrationTest {

    static final String OWNER = "media_owner_nosuper";

    @Autowired Environment env;

    DriverManagerDataSource admin;
    DriverManagerDataSource owner;
    DriverManagerDataSource app;
    String database;

    @BeforeEach
    void databaseOwnedByANonSuperuser() {
        String url = env.getRequiredProperty("spring.flyway.url");
        admin = new DriverManagerDataSource(url, env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"));
        JdbcTemplate su = new JdbcTemplate(admin);
        su.execute("DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + OWNER + "') THEN "
                + "CREATE ROLE " + OWNER + " LOGIN PASSWORD 'owner' NOSUPERUSER NOBYPASSRLS; END IF; END $$");
        database = "rls_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        su.execute("CREATE DATABASE " + database + " OWNER " + OWNER);
        String dbUrl = url.replaceFirst("(jdbc:postgresql://[^/]+/)[^?]*", "$1" + database);
        owner = new DriverManagerDataSource(dbUrl, OWNER, "owner");
        JdbcTemplate o = new JdbcTemplate(owner);
        o.execute("GRANT USAGE ON SCHEMA public TO aulas_app");
        o.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO aulas_app");
        Flyway.configure().dataSource(owner).locations("classpath:db/migration").load().migrate();
        app = new DriverManagerDataSource(dbUrl, "aulas_app", "aulas_app");
    }

    @AfterEach
    void dropDatabase() {
        new JdbcTemplate(admin).execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
    }

    UUID tenant(String slug) {
        UUID id = UUID.randomUUID();
        new JdbcTemplate(owner).update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, ?, 'ACTIVE')", id, slug, slug);
        return id;
    }

    /** The owner is also subject to RLS: it inserts with its institution set in the transaction. */
    void videoServiceVideo(UUID tenant, String externalId) {
        JdbcTemplate o = new JdbcTemplate(owner);
        new TransactionTemplate(new JdbcTransactionManager(owner)).executeWithoutResult(s -> {
            o.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.toString());
            o.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status) VALUES (?, ?, 'VIDEO_SERVICE', ?, 'V', 'PROCESSING')",
                    UUID.randomUUID(), tenant, externalId);
        });
    }

    Integer countAs(UUID tenant) {
        JdbcTemplate a = new JdbcTemplate(app);
        return new TransactionTemplate(new JdbcTransactionManager(app)).execute(s -> {
            if (tenant != null) a.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.toString());
            return a.queryForObject("SELECT count(*) FROM media_video", Integer.class);
        });
    }

    @Test
    void theOwnerIsReallyNotASuperuser() {
        assertThat(new JdbcTemplate(owner).queryForObject(
                "SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user", Boolean.class)).isFalse();
    }

    static final String BY_PROVIDER = "SELECT media_video_tenant_by_provider('VIDEO_SERVICE', ?)";

    @Test
    void theRuntimeRoleResolvesTheInstitutionWithoutSeeingOtherRows() {
        UUID a = tenant("rls-a");
        UUID b = tenant("rls-b");
        String vidA = "vid_01HZX3K9M2Q4R5S6T7V8W9XYZA";
        String vidB = "vid_01HZX3K9M2Q4R5S6T7V8W9XYZB";
        videoServiceVideo(a, vidA);
        videoServiceVideo(b, vidB);

        JdbcTemplate runtime = new JdbcTemplate(app);
        assertThat(runtime.queryForObject(BY_PROVIDER, UUID.class, vidA)).isEqualTo(a);
        assertThat(runtime.queryForObject(BY_PROVIDER, UUID.class, vidB)).isEqualTo(b);
        assertThat(runtime.queryForObject(BY_PROVIDER, UUID.class, "vid_00000000000000000000000000")).isNull();

        assertThat(countAs(null)).isZero();                 // without an institution aulas_app sees nothing
        assertThat(countAs(a)).isEqualTo(1);                // with its own, only its rows
        assertThat(countAs(b)).isEqualTo(1);
    }

    @Test
    void withoutTheDefinerPolicyASecurityDefinerAloneSeesNothing() {
        UUID a = tenant("rls-c");
        String vid = "vid_01HZX3K9M2Q4R5S6T7V8W9XYZC";
        videoServiceVideo(a, vid);
        new JdbcTemplate(owner).execute("DROP POLICY definer_lookup ON media_video");
        assertThat(new JdbcTemplate(app).queryForObject(BY_PROVIDER, UUID.class, vid)).isNull();
    }

    @Test
    void byProviderFindsVideoServiceRowWithoutTenantContext() {
        UUID a = tenant("rls-d");
        String vid = "vid_01HZX3K9M2Q4R5S6T7V8W9XYZ0";
        videoServiceVideo(a, vid);

        JdbcTemplate runtime = new JdbcTemplate(app);
        assertThat(runtime.queryForObject("SELECT media_video_tenant_by_provider('VIDEO_SERVICE', ?)", UUID.class, vid)).isEqualTo(a);
        assertThat(runtime.queryForObject("SELECT media_video_tenant_by_provider('S3', ?)", UUID.class, vid)).isNull();
        assertThat(runtime.queryForObject("SELECT media_video_tenant_by_provider('VIDEO_SERVICE', ?)", UUID.class, "vid_00000000000000000000000000")).isNull();
        assertThat(countAs(null)).isZero();                 // la función no abre la tabla al rol de runtime
    }
}
