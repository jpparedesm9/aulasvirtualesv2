package cloud.aulasvirtuales.lms.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/** Invariantes de V14: capacidades nuevas, RLS de las tablas del módulo site y propósito SITE_IMAGE. */
class SiteSchemaTest extends AbstractIntegrationTest {

    private static final List<String> NEW_CAPS = List.of(Capabilities.TENANT_SITE_MANAGE,
            Capabilities.TENANT_MAINTENANCE_MANAGE, Capabilities.TENANT_MAINTENANCE_BYPASS);

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired DataSource appDataSource;
    @Autowired Permissions permissions;

    JdbcTemplate owner;
    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() {
        owner = new JdbcTemplate(new DriverManagerDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password")));
        t = fixtures.provision("site");
    }

    @Test
    void capabilityTableHasTheThreeNewCapabilities() {
        var rows = owner.queryForList("SELECT code, risk FROM capability WHERE component = 'site'");
        assertThat(rows).extracting(r -> r.get("code")).containsExactlyInAnyOrder(
                "tenant:site:manage", "tenant:maintenance:manage", "tenant:maintenance:bypass");
        assertThat(rows).extracting(r -> r.get("code") + "=" + r.get("risk")).containsExactlyInAnyOrder(
                "tenant:site:manage=1", "tenant:maintenance:manage=2", "tenant:maintenance:bypass=2");
        assertThat(Capabilities.ALL).containsAll(NEW_CAPS);
    }

    @Test
    void aFreshTenantAdminGetsTheThreeCapabilities() {
        List<String> caps = TenantContext.runAs(t.tenantId(), () -> permissions.capabilitiesOf(t.adminUserId()));
        assertThat(caps).containsAll(NEW_CAPS);
    }

    @Test
    void insertingSiteHomeForAnotherTenantIsRejectedByRls() {
        TestFixtures.ProvisionedTenant other = fixtures.provision("site2");
        JdbcTemplate app = new JdbcTemplate(appDataSource);
        TransactionTemplate tx = new TransactionTemplate(new JdbcTransactionManager(appDataSource));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            app.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            app.update("INSERT INTO site_home(tenant_id, draft) VALUES (?, '{}'::jsonb)", other.tenantId());
        })).isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("row-level security");
        tx.executeWithoutResult(s -> {
            app.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            app.update("INSERT INTO site_home(tenant_id, draft) VALUES (?, '{}'::jsonb)", t.tenantId());
        });
    }

    @Test
    void maintenanceWindowMustEndAfterItStarts() {
        assertThatThrownBy(() -> owner.update(
                "INSERT INTO site_maintenance(tenant_id, enabled, starts_at, ends_at) VALUES (?, true, now(), now() - interval '1 hour')",
                t.tenantId())).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void assetPurposeCheckAcceptsSiteImage() {
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose) VALUES (?,?,?,?,?,?,?,?,?)",
                id, t.tenantId(), "t/" + t.tenantId() + "/prv/x/" + id, "image/png", 1, "a.png", "PRIVATE", "READY", "SITE_IMAGE");
        assertThat(owner.queryForObject("SELECT purpose FROM asset WHERE id = ?", String.class, id)).isEqualTo("SITE_IMAGE");
    }

    @Test
    void genericAssetEndpointRejectsSiteImage() {
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.post(admin, "/api/tenant/assets/uploads",
                "{\"filename\":\"a.png\",\"contentType\":\"image/png\",\"sizeBytes\":10,\"visibility\":\"PRIVATE\",\"purpose\":\"SITE_IMAGE\"}"))
                .hasStatus(422);

        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose) VALUES (?,?,?,?,?,?,?,?,?)",
                id, t.tenantId(), "t/" + t.tenantId() + "/prv/x/" + id, "image/png", 1, "a.png", "PRIVATE", "READY", "SITE_IMAGE");
        assertThat(api.get(admin, "/api/tenant/assets/" + id + "/url")).hasStatus(422);
        assertThat(api.post(admin, "/api/tenant/assets/" + id + "/complete", "{}")).hasStatus(422);
    }
}
