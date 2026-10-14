package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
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
class EntitlementServiceTest extends BillingTestSupport {

    @Autowired Entitlements entitlements;
    @Autowired SubscriptionStore subs;
    @Autowired BillingPlanStore plans;
    @Autowired ApplicationEventPublisher events;
    @Autowired EntitlementService service;

    static SubscriptionStore.Sub sub(BillingPlanStore plans, UUID tenant, String plan, SubscriptionStatus status, Instant from, Instant end, boolean cancel) {
        return sub(plans, tenant, plan, SubscriptionSource.MANUAL, status, from, end, cancel, null, null);
    }

    static SubscriptionStore.Sub sub(BillingPlanStore plans, UUID tenant, String plan, SubscriptionSource source, SubscriptionStatus status,
                                     Instant from, Instant end, boolean cancel, String paypalId, UUID couponId) {
        return new SubscriptionStore.Sub(UUID.randomUUID(), tenant, plans.byCode(plan).orElseThrow().id(), SubscriptionPeriod.MONTHLY,
                source, status, paypalId, from, from, end, cancel, couponId, null, null, null, null, Instant.now(), Instant.now());
    }

    static SubscriptionStore.Sub paypal(BillingPlanStore plans, UUID tenant, String plan, SubscriptionStatus status, Instant from, Instant end, boolean cancel) {
        return sub(plans, tenant, plan, SubscriptionSource.PAYPAL, status, from, end, cancel, "I-" + UUID.randomUUID(), null);
    }

    private String planAfter(TestFixtures.ProvisionedTenant t, SubscriptionStore.Sub s) {
        subs.insert(s);
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        return entitlements.current(t.tenantId()).planCode();
    }

    @Test
    void tenantWithoutSubscriptionIsFreeWithFivePlacesAndNoAi() {
        TestFixtures.ProvisionedTenant t = provision("ent");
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
        TestFixtures.ProvisionedTenant t = provision("ent");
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
        TestFixtures.ProvisionedTenant t = provision("ent");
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
        TestFixtures.ProvisionedTenant t = provision("ent");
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
        TestFixtures.ProvisionedTenant t = provision("ent");
        Instant now = Instant.now();
        subs.insert(sub(plans, t.tenantId(), "PRO", SubscriptionStatus.PAST_DUE, now.minusSeconds(60), now.minus(Duration.ofDays(9)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("FREE");
    }

    // ---- vigencia por origen (R9)

    @Test
    void activeManualPastItsEndGrantsNothing() {
        TestFixtures.ProvisionedTenant t = provision("ent");
        Instant now = Instant.now();
        assertThat(planAfter(t, sub(plans, t.tenantId(), "PRO", SubscriptionStatus.ACTIVE, now.minus(Duration.ofDays(31)), now.minusSeconds(60), false)))
                .isEqualTo("FREE");
    }

    @Test
    void activeCouponPastItsEndGrantsNothingAndBeforeItDoes() {
        TestFixtures.ProvisionedTenant t = provision("ent");
        Instant now = Instant.now();
        UUID coupon = coupon(plans.byCode("PRO").orElseThrow().id());
        assertThat(planAfter(t, sub(plans, t.tenantId(), "PRO", SubscriptionSource.COUPON, SubscriptionStatus.ACTIVE,
                now.minus(Duration.ofDays(31)), now.minusSeconds(60), false, null, coupon))).isEqualTo("FREE");

        TestFixtures.ProvisionedTenant t2 = provision("ent");
        assertThat(planAfter(t2, sub(plans, t2.tenantId(), "PRO", SubscriptionSource.COUPON, SubscriptionStatus.ACTIVE,
                now.minusSeconds(60), now.plus(Duration.ofDays(30)), false, null, coupon))).isEqualTo("PRO");
    }

    @Test
    void activePayPalPastItsEndStaysWithinGraceAndFallsToFreeBeyondIt() {
        Instant now = Instant.now();
        TestFixtures.ProvisionedTenant within = provision("ent");
        assertThat(planAfter(within, paypal(plans, within.tenantId(), "PRO", SubscriptionStatus.ACTIVE, now.minus(Duration.ofDays(32)),
                now.minus(Duration.ofDays(2)), false))).isEqualTo("PRO");

        TestFixtures.ProvisionedTenant beyond = provision("ent");
        assertThat(planAfter(beyond, paypal(plans, beyond.tenantId(), "PRO", SubscriptionStatus.ACTIVE, now.minus(Duration.ofDays(40)),
                now.minus(Duration.ofDays(8)), false))).isEqualTo("FREE");
    }

    @Test
    void activePayPalMarkedToCancelPastItsEndGrantsNothing() {
        TestFixtures.ProvisionedTenant t = provision("ent");
        Instant now = Instant.now();
        assertThat(planAfter(t, paypal(plans, t.tenantId(), "PRO", SubscriptionStatus.ACTIVE, now.minus(Duration.ofDays(31)),
                now.minusSeconds(60), true))).isEqualTo("FREE");
    }

    @Test
    void activeWithoutKnownEndGrants() {
        TestFixtures.ProvisionedTenant t = provision("ent");
        assertThat(planAfter(t, sub(plans, t.tenantId(), "BASIC", SubscriptionStatus.ACTIVE, Instant.now().minusSeconds(60), null, false)))
                .isEqualTo("BASIC");
    }

    @Test
    void cancelledAndPendingNeverGrant() {
        Instant now = Instant.now();
        TestFixtures.ProvisionedTenant cancelled = provision("ent");
        assertThat(planAfter(cancelled, sub(plans, cancelled.tenantId(), "PRO", SubscriptionStatus.CANCELLED, now.minusSeconds(60),
                now.plus(Duration.ofDays(20)), false))).isEqualTo("FREE");

        TestFixtures.ProvisionedTenant pending = provision("ent");
        assertThat(planAfter(pending, paypal(plans, pending.tenantId(), "PRO", SubscriptionStatus.PENDING, now.minusSeconds(60),
                now.plus(Duration.ofDays(20)), false))).isEqualTo("FREE");
    }

    // ---- puerta de IA

    @Test
    void requireAiThrowsOnFreeAndPassesOnAPaidPlan() {
        TestFixtures.ProvisionedTenant free = provision("ent");
        assertThatThrownBy(() -> TenantContext.runAs(free.tenantId(), entitlements::requireAi))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.AI_NOT_IN_PLAN));

        TestFixtures.ProvisionedTenant paid = provision("ent");
        Instant now = Instant.now();
        planAfter(paid, sub(plans, paid.tenantId(), "BASIC", SubscriptionStatus.ACTIVE, now.minusSeconds(60), now.plus(Duration.ofDays(30)), false));
        assertThatCode(() -> TenantContext.runAs(paid.tenantId(), entitlements::requireAi)).doesNotThrowAnyException();
    }

    // ---- caché de 30 s

    @Test
    void secondReadIsServedFromCacheAndOnlyTheEventMakesTheChangeVisible() {
        TestFixtures.ProvisionedTenant t = provision("ent");
        Instant now = Instant.now();
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("FREE");   // llena la caché

        subs.insert(sub(plans, t.tenantId(), "PRO", SubscriptionStatus.ACTIVE, now.minusSeconds(60), now.plus(Duration.ofDays(30)), false));
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("FREE");   // sin evento: sigue obsoleto

        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("PRO");    // el oyente la invalidó
    }

    @Test
    void invalidateDropsTheCachedEntitlement() {
        TestFixtures.ProvisionedTenant t = provision("ent");
        Instant now = Instant.now();
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("FREE");
        subs.insert(sub(plans, t.tenantId(), "BASIC", SubscriptionStatus.ACTIVE, now.minusSeconds(60), now.plus(Duration.ofDays(30)), false));
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("FREE");

        service.invalidate(t.tenantId());
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("BASIC");
    }
}
