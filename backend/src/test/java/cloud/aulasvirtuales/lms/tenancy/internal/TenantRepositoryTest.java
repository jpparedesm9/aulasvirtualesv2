package cloud.aulasvirtuales.lms.tenancy.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

class TenantRepositoryTest extends AbstractIntegrationTest {

    @Autowired TenantRepository tenants;
    @Autowired TenantDomainRepository domains;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcClient jdbc;

    @Test
    void persistsTenantWithJsonSettingsAndDomains() {
        String slug = "repo-" + System.nanoTime() % 100000;
        Tenant t = tx.execute(s -> {
            Tenant tenant = new Tenant(slug, "Colegio Demo", "es");
            tenant.setSettings(Map.of("lockout", Map.of("threshold", 3)));
            tenants.save(tenant);
            domains.save(TenantDomain.subdomain(tenant, slug + ".aulasvirtuales.cloud"));
            domains.save(TenantDomain.custom(tenant, slug + ".example.edu", "tok123"));
            return tenant;
        });
        Tenant loaded = tenants.findBySlug(slug).orElseThrow();
        assertThat(loaded.getSettings()).containsKey("lockout");
        assertThat(((Map<?, ?>) loaded.getSettings().get("lockout")).get("threshold")).isEqualTo(3);
        assertThat(loaded.getSupportedLocales()).containsExactly("es", "en");
        assertThat(domains.findByTenantIdOrderByCreatedAt(t.getId())).hasSize(2);
        assertThat(domains.findByTenantIdOrderByCreatedAt(t.getId())).filteredOn(d -> d.getHostname().equals(slug + ".example.edu"))
                .singleElement().matches(d -> !d.isVerified());
    }

    @Test
    void hostnameIsExclusiveOnlyAmongVerifiedDomains() {
        String slug = "claim-" + System.nanoTime() % 100000;
        String host = slug + ".example.edu";
        // dos tenants pueden reclamar el mismo hostname mientras ninguno lo haya verificado...
        UUID[] claims = tx.execute(s -> {
            Tenant a = tenants.save(new Tenant(slug + "-a", "Reclama A", "es"));
            Tenant b = tenants.save(new Tenant(slug + "-b", "Reclama B", "es"));
            TenantDomain da = domains.save(TenantDomain.custom(a, host, "tok-a"));
            TenantDomain db = domains.save(TenantDomain.custom(b, host, "tok-b"));
            return new UUID[] {da.getId(), db.getId(), a.getId()};
        });
        assertThat(domains.findVerifiedByHostname(host)).isEmpty();
        // ...pero solo uno puede quedar VERIFIED
        tx.executeWithoutResult(s -> domains.findById(claims[0]).orElseThrow().markVerified());
        assertThat(domains.findVerifiedByHostname(host)).map(TenantDomain::getId).contains(claims[0]);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            domains.findById(claims[1]).orElseThrow().markVerified();
            domains.flush();
        })).isInstanceOf(DataIntegrityViolationException.class)
                .rootCause()
                .hasMessageContaining("tenant_domain_verified_hostname_key");
        // y un mismo tenant no repite el hostname
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            domains.save(TenantDomain.custom(tenants.findById(claims[2]).orElseThrow(), host, "tok-a2"));
            domains.flush();
        })).isInstanceOf(DataIntegrityViolationException.class)
                .rootCause()
                .hasMessageContaining("tenant_domain_hostname_tenant_key");
    }

    @Test
    void secondPrimaryDomainForSameTenantIsRejectedByDb() {
        String slug = "prim-" + System.nanoTime() % 100000;
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            Tenant tenant = tenants.save(new Tenant(slug, "Dos primarios", "es"));
            domains.save(TenantDomain.subdomain(tenant, slug + ".aulasvirtuales.cloud"));
            domains.save(TenantDomain.subdomain(tenant, slug + "-b.aulasvirtuales.cloud"));
            domains.flush();
        })).isInstanceOf(DataIntegrityViolationException.class)
                .rootCause()
                .hasMessageContaining("tenant_domain_one_primary");
    }

    @Test
    void invalidSlugIsRejectedByDbCheck() {
        assertThatThrownBy(() -> tenants.saveAndFlush(new Tenant("Bad Slug", "Slug inválido", "es")))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause()
                .hasMessageContaining("tenant_slug_format");
    }

    @Test
    void uppercaseHostnameIsRejectedByDbCheck() {
        String slug = "upper-" + System.nanoTime() % 100000;
        Tenant tenant = tenants.saveAndFlush(new Tenant(slug, "Hostname mayúscula", "es"));
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO tenant_domain(id, tenant_id, hostname, kind, is_primary, verification_status)
                VALUES (:id, :tenantId, 'Upper.Example.edu', 'CUSTOM', false, 'PENDING')
                """)
                .param("id", UUID.randomUUID())
                .param("tenantId", tenant.getId())
                .update())
                .rootCause()
                .hasMessageContaining("tenant_domain_lowercase");
    }

    @Test
    void appCurrentTenantReturnsNullWhenUnsetAndTheSetUuidWithinTransaction() {
        UUID id = UUID.randomUUID();
        UUID[] seen = new UUID[2];
        // Fuera de una transacción JPA la conexión no pasa por TenantConnectionProvider: app.tenant_id está sin fijar.
        seen[0] = jdbc.sql("SELECT app_current_tenant()").query(UUID.class).optional().orElse(null);
        tx.executeWithoutResult(s -> {
            jdbc.sql("SELECT set_config('app.tenant_id', :id, true)").param("id", id.toString()).query().singleRow();
            seen[1] = jdbc.sql("SELECT app_current_tenant()").query(UUID.class).single();
        });
        assertThat(seen[0]).isNull();
        assertThat(seen[1]).isEqualTo(id);
    }
}
