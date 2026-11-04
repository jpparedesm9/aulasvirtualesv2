package cloud.aulasvirtuales.lms.calendar;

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
 * {@code event_tenant_by_meeting} debe resolver la institución de una reunión de RealtimeKit (vigente en el evento, o anterior y solo
 * presente en {@code event_recording}) en producción, donde el dueño de las tablas NO es superusuario y FORCE ROW LEVEL SECURITY también
 * le aplica. Se reproduce con una base propia migrada por un dueño NOSUPERUSER NOBYPASSRLS y consultada con el rol de runtime aulas_app
 * y sin institución en la sesión (como llega el webhook). Mismo montaje que MediaVideoTenantLookupRlsTest.
 */
class EventTenantByMeetingRlsTest extends AbstractIntegrationTest {

    static final String OWNER = "rtk_owner_nosuper";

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
    void asOwner(UUID tenant, java.util.function.Consumer<JdbcTemplate> work) {
        JdbcTemplate o = new JdbcTemplate(owner);
        new TransactionTemplate(new JdbcTransactionManager(owner)).executeWithoutResult(s -> {
            o.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.toString());
            work.accept(o);
        });
    }

    UUID event(UUID tenant, UUID meetingId) {
        UUID id = UUID.randomUUID();
        asOwner(tenant, o -> o.update("INSERT INTO event(id, tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by, meeting_id) "
                + "VALUES (?, ?, 'Clase en vivo', now(), 60, 'America/Guayaquil', 'ONLINE', 'https://x.test/meet', ?, ?)", id, tenant, UUID.randomUUID(), meetingId));
        return id;
    }

    void recording(UUID tenant, UUID event, UUID rtkMeetingId) {
        asOwner(tenant, o -> o.update("INSERT INTO event_recording(tenant_id, event_id, rtk_recording_id, rtk_meeting_id, status) VALUES (?, ?, ?, ?, 'UPLOADING')",
                tenant, event, UUID.randomUUID(), rtkMeetingId));
    }

    /** Filas que ve el rol de runtime con (o sin, si es null) institución fijada. */
    int countAs(UUID tenant, String table) {
        JdbcTemplate a = new JdbcTemplate(app);
        return new TransactionTemplate(new JdbcTransactionManager(app)).execute(s -> {
            if (tenant != null) a.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.toString());
            return a.queryForObject("SELECT count(*) FROM " + table, Integer.class);
        });
    }

    @Test
    void theOwnerIsReallyNotASuperuser() {
        assertThat(new JdbcTemplate(owner).queryForObject(
                "SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user", Boolean.class)).isFalse();
    }

    @Test
    void theRuntimeRoleResolvesCurrentAndFormerMeetingsWithoutSeeingRows() {
        UUID a = tenant("rtk-a");
        UUID b = tenant("rtk-b");
        UUID current = UUID.randomUUID(), former = UUID.randomUUID();
        event(a, current);
        UUID movedEvent = event(b, null);          // la reunión se descartó: solo queda en la grabación
        recording(b, movedEvent, former);

        JdbcTemplate runtime = new JdbcTemplate(app);
        assertThat(runtime.queryForObject("SELECT event_tenant_by_meeting(?)", UUID.class, current)).isEqualTo(a);
        assertThat(runtime.queryForObject("SELECT event_tenant_by_meeting(?)", UUID.class, former)).isEqualTo(b);
        assertThat(runtime.queryForObject("SELECT event_tenant_by_meeting(?)", UUID.class, UUID.randomUUID())).isNull();

        for (String table : new String[] {"event", "event_recording"}) {
            assertThat(countAs(null, table)).as("sin institución, aulas_app no ve nada de " + table).isZero();
        }
        assertThat(countAs(a, "event")).isEqualTo(1);        // con la suya, solo lo suyo
        assertThat(countAs(b, "event_recording")).isEqualTo(1);
        assertThat(countAs(a, "event_recording")).isZero();
    }

    @Test
    void withoutTheDefinerPoliciesASecurityDefinerAloneSeesNothing() {
        UUID a = tenant("rtk-c");
        UUID current = UUID.randomUUID(), former = UUID.randomUUID();
        UUID e = event(a, current);
        recording(a, e, former);
        JdbcTemplate o = new JdbcTemplate(owner);
        o.execute("DROP POLICY definer_lookup ON event");
        assertThat(new JdbcTemplate(app).queryForObject("SELECT event_tenant_by_meeting(?)", UUID.class, current)).isNull();
        assertThat(new JdbcTemplate(app).queryForObject("SELECT event_tenant_by_meeting(?)", UUID.class, former)).isEqualTo(a);   // la de event_recording sigue
        o.execute("DROP POLICY definer_lookup ON event_recording");
        assertThat(new JdbcTemplate(app).queryForObject("SELECT event_tenant_by_meeting(?)", UUID.class, former)).isNull();
    }
}
