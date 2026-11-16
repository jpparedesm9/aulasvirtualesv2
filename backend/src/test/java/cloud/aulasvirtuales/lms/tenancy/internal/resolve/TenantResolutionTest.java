package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.DbStats;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import jakarta.persistence.EntityManagerFactory;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

class TenantResolutionTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TenantRepository tenants;
    @Autowired TenantDomainRepository domains;
    @Autowired TransactionTemplate tx;
    @Autowired TenantResolver resolver;
    @Autowired EntityManagerFactory emf;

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
                .hasStatus(404)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson().extractingPath("$.code").isEqualTo("TENANT_NOT_FOUND");
    }

    @Test
    void suspendedTenantHostIs404Problem() {
        tx.executeWithoutResult(s -> {
            Tenant t = tenants.findById(tenantId).orElseThrow();
            t.setStatus(TenantStatus.SUSPENDED);
            tenants.save(t);
        });
        resolver.evict(tenantId);

        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", slug + ".aulasvirtuales.cloud"))
                .hasStatus(404)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson().extractingPath("$.code").isEqualTo("TENANT_NOT_FOUND");
    }

    @Test
    void pendingTenantHostIs404UntilActivated() {
        tx.executeWithoutResult(s -> {
            Tenant t = tenants.findById(tenantId).orElseThrow();
            t.setStatus(TenantStatus.PENDING);
            tenants.save(t);
        });
        resolver.evict(tenantId);
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", slug + ".aulasvirtuales.cloud"))
                .hasStatus(404).bodyJson().extractingPath("$.code").isEqualTo("TENANT_NOT_FOUND");

        tx.executeWithoutResult(s -> tenants.findById(tenantId).orElseThrow().setStatus(TenantStatus.ACTIVE));
        resolver.evict(tenantId);
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", slug + ".aulasvirtuales.cloud"))
                .hasStatusOk().hasBodyTextEqualTo(tenantId.toString());
    }

    @Test
    void negativeCacheIsClearedByEvict() {
        String lateHost = "late-" + slug + ".aulasvirtuales.cloud";
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", lateHost)).hasStatus(404);

        tx.executeWithoutResult(s -> {
            TenantDomain d = TenantDomain.subdomain(tenants.findById(tenantId).orElseThrow(), lateHost);
            d.setPrimary(false);
            domains.save(d);
        });
        // El negativo sigue cacheado hasta que se expulsa.
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", lateHost)).hasStatus(404);

        resolver.evict(tenantId);
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", lateHost))
                .hasStatusOk().hasBodyTextEqualTo(tenantId.toString());
    }

    /** El filtro resuelve el host en cada petición: con la caché caliente no puede costar una conexión del pool. */
    @Test
    void aCachedHostIsResolvedWithoutTakingAConnection() {
        String host = slug + ".aulasvirtuales.cloud";
        assertThat(resolver.resolveHost(host)).contains(tenantId);
        assertThat(resolver.resolveHostForVerification(host)).contains(tenantId);
        DbStats db = DbStats.start(emf);
        for (int i = 0; i < 20; i++) {
            assertThat(resolver.resolveHost(host)).contains(tenantId);
            assertThat(resolver.resolveHostForVerification(host)).contains(tenantId);
        }
        assertThat(db.connections()).isZero();
    }

    @Test
    void aCachedUnknownHostIsRejectedWithoutTakingAConnection() {
        String host = "nadie-" + slug + ".aulasvirtuales.cloud";
        assertThat(resolver.resolveHost(host)).isEmpty();
        DbStats db = DbStats.start(emf);
        for (int i = 0; i < 20; i++) assertThat(resolver.resolveHost(host)).isEmpty();
        assertThat(db.connections()).isZero();
    }

    @Test
    void cachedTenantInfoIsReadWithoutTakingAConnection() {
        assertThat(resolver.byId(tenantId)).map(TenantInfo::slug).contains(slug);
        DbStats db = DbStats.start(emf);
        for (int i = 0; i < 20; i++) assertThat(resolver.byId(tenantId)).map(TenantInfo::slug).contains(slug);
        assertThat(db.connections()).isZero();
    }

    @Test
    void actuatorIsReachableWithoutTenant() {
        assertThat(mvc.get().uri("/actuator/health/liveness").header("Host", "10.0.0.5")).hasStatusOk();
    }
}
