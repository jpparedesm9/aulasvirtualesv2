package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionService;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * El salto de instituciones sin IA del indexado semántico con el plan aplicado de verdad ({@code enforce-plan=true} de
 * {@link BillingTestSupport} y la puerta real {@link Entitlements}); {@code SemanticIndexJobsTest} corre con el perfil de test, que no lo aplica.
 */
class SemanticIndexSchedulerPlanTest extends BillingTestSupport {

    @Autowired Entitlements entitlements;
    @Autowired SemanticProperties props;
    @Autowired SubscriptionService subscriptions;

    @Test
    void indexesOnlyTheInstitutionsWhosePlanIncludesAi() {
        TestFixtures.ProvisionedTenant paid = provision("semp");
        subscriptions.grantManual(paid.tenantId(), rootId, "BASIC", SubscriptionPeriod.MONTHLY, Instant.now().plus(Duration.ofDays(30)), "prueba IA");
        TenantLookup lookup = mock(TenantLookup.class);
        when(lookup.activeTenantIds()).thenReturn(List.of(t.tenantId(), paid.tenantId()));   // t: institución en FREE
        SemanticIndexJobs jobs = mock(SemanticIndexJobs.class);
        List<UUID> indexed = new CopyOnWriteArrayList<>();
        doAnswer(inv -> indexed.add(TenantContext.current().orElseThrow())).when(jobs).tick();

        new SemanticIndexScheduler(lookup, jobs, props, entitlements).tick();

        assertThat(indexed).containsExactly(paid.tenantId());
    }
}
