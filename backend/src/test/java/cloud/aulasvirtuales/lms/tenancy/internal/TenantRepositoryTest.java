package cloud.aulasvirtuales.lms.tenancy.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

class TenantRepositoryTest extends AbstractIntegrationTest {

    @Autowired TenantRepository tenants;
    @Autowired TenantDomainRepository domains;
    @Autowired TransactionTemplate tx;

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
        assertThat(loaded.getSupportedLocales()).containsExactly("es", "en");
        assertThat(domains.findByTenantIdOrderByCreatedAt(t.getId())).hasSize(2);
        assertThat(domains.findByHostname(slug + ".example.edu").orElseThrow().isVerified()).isFalse();
    }

    @Test
    void secondPrimaryDomainForSameTenantIsRejectedByDb() {
        String slug = "prim-" + System.nanoTime() % 100000;
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            Tenant tenant = tenants.save(new Tenant(slug, "Dos primarios", "es"));
            domains.save(TenantDomain.subdomain(tenant, slug + ".aulasvirtuales.cloud"));
            domains.save(TenantDomain.subdomain(tenant, slug + "-b.aulasvirtuales.cloud"));
            domains.flush();
        })).isInstanceOf(DataIntegrityViolationException.class);
    }
}
