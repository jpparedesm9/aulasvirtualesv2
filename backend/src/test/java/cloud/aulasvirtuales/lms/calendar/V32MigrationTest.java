package cloud.aulasvirtuales.lms.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class V32MigrationTest extends AbstractIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;

    @Test
    void eventTableHasForcedRlsAndManagerGetsEventManage() {
        var t = fixtures.provision("cal");
        Boolean forced = jdbc.queryForObject("SELECT relforcerowsecurity FROM pg_class WHERE relname = 'event'", Boolean.class);
        assertThat(forced).isTrue();
        Integer policies = jdbc.queryForObject("SELECT count(*) FROM pg_policies WHERE tablename = 'event' AND policyname = 'tenant_isolation'", Integer.class);
        assertThat(policies).isEqualTo(1);
        // La institución recién creada recibe event:manage en su rol MANAGER (Capabilities.ALL → DefaultRoles); las existentes, por la migración.
        // Una sola conexión del dueño con app.tenant_id fijado: la RLS forzada se cumple también para él.
        Integer granted;
        try (var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true)) {
            var owner = new JdbcTemplate(ds);
            owner.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, t.tenantId().toString());
            granted = owner.queryForObject("""
                    SELECT count(*) FROM role_capability rc JOIN role r ON r.id = rc.role_id
                     WHERE rc.tenant_id = ? AND r.archetype = 'MANAGER' AND rc.capability_code = 'event:manage'""", Integer.class, t.tenantId());
        }
        assertThat(granted).isEqualTo(1);
        Integer purposes = jdbc.queryForObject("SELECT count(*) FROM pg_constraint WHERE conname = 'asset_purpose_check' AND pg_get_constraintdef(oid) LIKE '%EVENT_COVER%'", Integer.class);
        assertThat(purposes).isEqualTo(1);
    }
}
