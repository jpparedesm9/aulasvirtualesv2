package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.TestPropertySource;

/** Con {@code enforce-plan=true}: las pruebas de cobros ejercen el límite real (el perfil de test lo desactiva por defecto). */
@TestPropertySource(properties = "app.billing.enforce-plan=true")
class EntitlementServiceTest extends AbstractIntegrationTest {

    @Autowired TestFixtures fixtures;
    @Autowired Entitlements entitlements;
    @Autowired SubscriptionStore subs;
    @Autowired BillingPlanStore plans;
    @Autowired ApplicationEventPublisher events;

    static SubscriptionStore.Sub sub(BillingPlanStore plans, UUID tenant, String plan, SubscriptionStatus status, Instant from, Instant end, boolean cancel) {
        return new SubscriptionStore.Sub(UUID.randomUUID(), tenant, plans.byCode(plan).orElseThrow().id(), SubscriptionPeriod.MONTHLY,
                SubscriptionSource.MANUAL, status, null, from, from, end, cancel, null, null, null, null, null, Instant.now(), Instant.now());
    }

    @Test
    void tenantWithoutSubscriptionIsFreeWithFivePlacesAndNoAi() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("ent");
        Entitlement e = entitlements.current(t.tenantId());
        assertThat(e.planCode()).isEqualTo("FREE");
        assertThat(e.kind()).isEqualTo(PlanKind.FREE);
        assertThat(e.maxUsers()).isEqualTo(5);
        assertThat(e.usedUsers()).isEqualTo(1);          // el admin
        assertThat(e.aiEnabled()).isFalse();
        assertThat(e.sellingEnabled()).isFalse();
        assertThat(e.status()).isNull();
    }

    @Test
    void activeManualSubscriptionGrantsThePlanAndAi() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("ent");
        Instant now = Instant.now();
        subs.insert(sub(plans, t.tenantId(), "STANDARD", SubscriptionStatus.ACTIVE, now.minusSeconds(60), now.plus(Duration.ofDays(30)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        Entitlement e = entitlements.current(t.tenantId());
        assertThat(e.planCode()).isEqualTo("STANDARD");
        assertThat(e.maxUsers()).isEqualTo(50);
        assertThat(e.aiEnabled()).isTrue();
        assertThat(e.periodEnd()).isAfter(now);
    }

    @Test
    void scheduledSubscriptionDoesNotApplyYetAndCommunityIsUnlimited() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("ent");
        Instant now = Instant.now();
        subs.insert(sub(plans, t.tenantId(), "BASIC", SubscriptionStatus.ACTIVE, now.minusSeconds(60), now.plus(Duration.ofDays(10)), true));
        subs.insert(sub(plans, t.tenantId(), "COMMUNITY", SubscriptionStatus.ACTIVE, now.plus(Duration.ofDays(10)), now.plus(Duration.ofDays(40)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        Entitlement e = entitlements.current(t.tenantId());
        assertThat(e.planCode()).isEqualTo("BASIC");
        assertThat(e.cancelAtPeriodEnd()).isTrue();

        subs.insert(sub(plans, t.tenantId(), "COMMUNITY", SubscriptionStatus.ACTIVE, now.minusSeconds(1), now.plus(Duration.ofDays(30)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        e = entitlements.current(t.tenantId());
        assertThat(e.kind()).isEqualTo(PlanKind.COMMUNITY);
        assertThat(e.maxUsers()).isNull();
        assertThat(e.sellingEnabled()).isTrue();
    }

    @Test
    void pastDueKeepsTheRightWithinGraceAndExpiredDoesNotCount() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("ent");
        Instant now = Instant.now();
        subs.insert(sub(plans, t.tenantId(), "PRO", SubscriptionStatus.PAST_DUE, now.minusSeconds(60), now.minus(Duration.ofDays(2)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("PRO");   // gracia de 7 días por defecto

        subs.insert(sub(plans, t.tenantId(), "BASIC", SubscriptionStatus.EXPIRED, now.minusSeconds(30), now.minus(Duration.ofDays(1)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("PRO");   // la EXPIRED no cuenta
    }

    @Test
    void pastDueBeyondGraceFallsToFree() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("ent");
        Instant now = Instant.now();
        subs.insert(sub(plans, t.tenantId(), "PRO", SubscriptionStatus.PAST_DUE, now.minusSeconds(60), now.minus(Duration.ofDays(9)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("FREE");
    }
}
