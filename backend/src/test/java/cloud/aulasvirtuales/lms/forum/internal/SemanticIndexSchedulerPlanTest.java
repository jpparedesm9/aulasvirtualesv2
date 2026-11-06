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

    @org.junit.jupiter.api.AfterEach
    void dropNoAiPlan() {
        superuser("DELETE FROM tenant_subscription WHERE plan_id IN (SELECT id FROM billing_plan WHERE code = 'NOAI_SEM')", "DELETE FROM billing_plan WHERE code = 'NOAI_SEM'");
    }

    /** v2 (ADR-0101): el gratuito incluye IA, así que se indexa; un plan con cupo 0 de IA se salta. */
    @Test
    void indexesOnlyTheInstitutionsWhosePlanIncludesAi() {
        TestFixtures.ProvisionedTenant noAi = provision("semp");
        superuser("INSERT INTO billing_plan (id, code, name, kind, max_users, monthly_price_cents, active, sort_order, ai_calls_month) VALUES ('00000000-0000-0000-0000-00000000b0a6', 'NOAI_SEM', 'Sin IA', 'TIERED', 50, 500, true, 91, 0) ON CONFLICT (code) DO NOTHING");
        subscriptions.grantManual(noAi.tenantId(), rootId, "NOAI_SEM", SubscriptionPeriod.MONTHLY, Instant.now().plus(Duration.ofDays(30)), "sin IA");
        TenantLookup lookup = mock(TenantLookup.class);
        when(lookup.activeTenantIds()).thenReturn(List.of(t.tenantId(), noAi.tenantId()));   // t: institución en FREE (con IA)
        SemanticIndexJobs jobs = mock(SemanticIndexJobs.class);
        List<UUID> indexed = new CopyOnWriteArrayList<>();
        doAnswer(inv -> indexed.add(TenantContext.current().orElseThrow())).when(jobs).tick();
        new SemanticIndexScheduler(lookup, jobs, props, entitlements).tick();
        assertThat(indexed).containsExactly(t.tenantId());
    }
}
