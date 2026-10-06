package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

class TenantResolutionTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TenantRepository tenants;
    @Autowired TenantDomainRepository domains;
    @Autowired TransactionTemplate tx;

    UUID tenantId;
    String slug;

    @BeforeEach
    void seed() {
        slug = "res-" + System.nanoTime() % 1_000_000;
        tenantId = tx.execute(s -> {
            Tenant t = tenants.save(new Tenant(slug, "Res", "es"));
            domains.save(TenantDomain.subdomain(t, slug + ".aulasvirtuales.cloud"));
            domains.save(TenantDomain.custom(t, slug + ".pending.edu", "tok"));
            return t.getId();
        });
    }

    @Test
    void subdomainResolvesTenantEvenWithPortAndUppercase() {
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", slug.toUpperCase() + ".AulasVirtuales.cloud:8443"))
                .hasStatusOk().hasBodyTextEqualTo(tenantId.toString());
    }

    @Test
    void platformHostIsPlatformContext() {
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", "aulasvirtuales.cloud"))
                .hasStatusOk().hasBodyTextEqualTo(TenantContext.PLATFORM.toString());
    }

    @Test
    void unknownAndUnverifiedHostsAre404Problem() {
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", "nadie.aulasvirtuales.cloud"))
                .hasStatus(404).bodyJson().extractingPath("$.code").isEqualTo("TENANT_NOT_FOUND");
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", slug + ".pending.edu"))
                .hasStatus(404);
    }

    @Test
    void actuatorIsReachableWithoutTenant() {
        assertThat(mvc.get().uri("/actuator/health/liveness").header("Host", "10.0.0.5")).hasStatusOk();
    }
}
