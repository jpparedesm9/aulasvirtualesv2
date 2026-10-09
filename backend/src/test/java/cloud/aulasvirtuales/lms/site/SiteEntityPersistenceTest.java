package cloud.aulasvirtuales.lms.site;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.site.internal.domain.SiteHomeEntity;
import cloud.aulasvirtuales.lms.site.internal.domain.SiteHomeRevision;
import cloud.aulasvirtuales.lms.site.internal.domain.SiteMaintenanceEntity;
import cloud.aulasvirtuales.lms.site.internal.repo.SiteHomeRepository;
import cloud.aulasvirtuales.lms.site.internal.repo.SiteHomeRevisionRepository;
import cloud.aulasvirtuales.lms.site.internal.repo.SiteMaintenanceRepository;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Ida y vuelta JPA de las entidades del módulo site (con RLS) y aislamiento entre instituciones. */
class SiteEntityPersistenceTest extends AbstractIntegrationTest {

    @Autowired TestFixtures fixtures;
    @Autowired PlatformTransactionManager txManager;
    @Autowired SiteHomeRepository homes;
    @Autowired SiteHomeRevisionRepository revisions;
    @Autowired SiteMaintenanceRepository maintenance;

    @Test
    void entitiesRoundTripAndAreInvisibleToAnotherTenant() {
        TestFixtures.ProvisionedTenant a = fixtures.provision("sitep");
        TestFixtures.ProvisionedTenant b = fixtures.provision("sitep2");
        TransactionTemplate tx = new TransactionTemplate(txManager);

        TenantContext.runAs(a.tenantId(), () -> tx.executeWithoutResult(s -> {
            homes.saveAndFlush(new SiteHomeEntity(a.tenantId(), "{\"blocks\":[]}"));
            maintenance.saveAndFlush(new SiteMaintenanceEntity(a.tenantId()));
            revisions.saveAndFlush(new SiteHomeRevision(1, "{\"blocks\":[]}", "primera", a.adminUserId()));
        }));

        TenantContext.runAs(a.tenantId(), () -> tx.executeWithoutResult(s -> {
            SiteHomeEntity h = homes.findById(a.tenantId()).orElseThrow();
            assertThat(h.getDraft()).contains("blocks");
            assertThat(h.getDraftVersion()).isEqualTo(1);
            h.publish("{\"blocks\":[]}", true, a.adminUserId());
            SiteMaintenanceEntity m = maintenance.findById(a.tenantId()).orElseThrow();
            m.update(true, "{\"es\":\"t\"}", "{\"es\":\"m\"}", Instant.now(), null, false, a.adminUserId());
            assertThat(revisions.findByOrderByVersionDesc()).singleElement().satisfies(r -> {
                assertThat(r.getNote()).isEqualTo("primera");
                assertThat(r.getVersion()).isEqualTo(1);
            });
        }));

        TenantContext.runAs(a.tenantId(), () -> tx.executeWithoutResult(s -> {
            assertThat(homes.findById(a.tenantId()).orElseThrow().getPublishedVersion()).isEqualTo(1);
            assertThat(maintenance.findById(a.tenantId()).orElseThrow().isEnabled()).isTrue();
        }));

        TenantContext.runAs(b.tenantId(), () -> tx.executeWithoutResult(s -> {
            assertThat(homes.findById(a.tenantId())).isEmpty();
            assertThat(maintenance.findById(a.tenantId())).isEmpty();
            assertThat(homes.findAll()).isEmpty();
            assertThat(revisions.findByOrderByVersionDesc()).isEmpty();
        }));
    }
}
