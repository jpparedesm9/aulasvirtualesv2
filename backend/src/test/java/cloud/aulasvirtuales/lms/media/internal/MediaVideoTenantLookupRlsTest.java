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
 * La función media_video_tenant debe resolver la institución de un vídeo de Bunny en producción, donde el dueño de las tablas
 * NO es superusuario y FORCE ROW LEVEL SECURITY también le aplica. Se reproduce con una base propia migrada por un dueño
 * NOSUPERUSER NOBYPASSRLS y consultada con el rol de runtime aulas_app.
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

    /** El dueño también está sujeto a la RLS: inserta con su institución fijada en la transacción. */
    void bunnyVideo(UUID tenant, String guid) {
        JdbcTemplate o = new JdbcTemplate(owner);
        new TransactionTemplate(new JdbcTransactionManager(owner)).executeWithoutResult(s -> {
            o.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.toString());
            o.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status) VALUES (?, ?, 'BUNNY', ?, 'V', 'PROCESSING')",
                    UUID.randomUUID(), tenant, guid);
        });
    }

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

    @Test
    void theRuntimeRoleResolvesTheInstitutionWithoutSeeingOtherRows() {
        UUID a = tenant("rls-a");
        UUID b = tenant("rls-b");
        String guidA = UUID.randomUUID().toString();
        String guidB = UUID.randomUUID().toString();
        bunnyVideo(a, guidA);
        bunnyVideo(b, guidB);

        JdbcTemplate runtime = new JdbcTemplate(app);
        assertThat(runtime.queryForObject("SELECT media_video_tenant(?)", UUID.class, guidA)).isEqualTo(a);
        assertThat(runtime.queryForObject("SELECT media_video_tenant(?)", UUID.class, guidB)).isEqualTo(b);
        assertThat(runtime.queryForObject("SELECT media_video_tenant(?)", UUID.class, UUID.randomUUID().toString())).isNull();

        assertThat(countAs(null)).isZero();                 // sin institución, aulas_app no ve nada
        assertThat(countAs(a)).isEqualTo(1);                // con la suya, solo lo suyo
        assertThat(countAs(b)).isEqualTo(1);
    }

    @Test
    void withoutTheDefinerPolicyASecurityDefinerAloneSeesNothing() {
        UUID a = tenant("rls-c");
        String guid = UUID.randomUUID().toString();
        bunnyVideo(a, guid);
        new JdbcTemplate(owner).execute("DROP POLICY definer_lookup ON media_video");
        assertThat(new JdbcTemplate(app).queryForObject("SELECT media_video_tenant(?)", UUID.class, guid)).isNull();
    }

    @Test
    void byProviderFindsVideoServiceRowWithoutTenantContext() {
        UUID a = tenant("rls-d");
        String vid = "vid_01HZX3K9M2Q4R5S6T7V8W9XYZ0";
        videoServiceVideo(a, vid);

        JdbcTemplate runtime = new JdbcTemplate(app);
        assertThat(runtime.queryForObject("SELECT media_video_tenant_by_provider('VIDEO_SERVICE', ?)", UUID.class, vid)).isEqualTo(a);
        assertThat(runtime.queryForObject("SELECT media_video_tenant_by_provider('BUNNY', ?)", UUID.class, vid)).isNull();
        assertThat(runtime.queryForObject("SELECT media_video_tenant_by_provider('VIDEO_SERVICE', ?)", UUID.class, "vid_00000000000000000000000000")).isNull();
        assertThat(countAs(null)).isZero();                 // la función no abre la tabla al rol de runtime
    }
}
