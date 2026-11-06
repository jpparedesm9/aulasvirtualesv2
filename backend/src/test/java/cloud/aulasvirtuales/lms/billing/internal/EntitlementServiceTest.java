package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.CreditKind;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.UsageMeter;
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

/** Con {@code enforce-plan=true} (lo fuerza {@link BillingTestSupport}): las pruebas ejercen el límite real. */
class EntitlementServiceTest extends BillingTestSupport {

    @Autowired Entitlements entitlements;
    @Autowired ApplicationEventPublisher events;
    @Autowired EntitlementService service;
    @Autowired ExemptionStore exemptions;
    @Autowired CreditStore credits;
    @Autowired UsageMeter meter;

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
    void tenantWithoutSubscriptionIsFreeWithThirtyActiveUsersAiQuotaAndSelling() {
        TestFixtures.ProvisionedTenant t = provision("ent");
        Entitlement e = entitlements.current(t.tenantId());
        assertThat(e.planCode()).isEqualTo("FREE");
        assertThat(e.kind()).isEqualTo(PlanKind.FREE);
        assertThat(e.maxUsers()).isEqualTo(30);
        assertThat(e.usedUsers()).isEqualTo(1);          // el admin (creado hace un instante: cuenta como activo)
        assertThat(e.aiEnabled()).isTrue();              // v2: el gratuito incluye 100 consultas
        assertThat(e.sellingEnabled()).isTrue();         // v2: vender está en todos los planes
        assertThat(e.exempt()).isFalse();
        assertThat(e.quotas().aiCalls().limit()).isEqualTo(100);
        assertThat(e.quotas().meetingMinutes().limit()).isEqualTo(300);
        assertThat(e.quotas().recordingMinutes().limit()).isZero();
        assertThat(e.videoBytesLimit()).isEqualTo(2L * 1024 * 1024 * 1024);
        assertThat(e.commissionPct()).isEqualTo(10);
        assertThat(e.status()).isNull();
    }

    @Test
    void exemptTenantHasEverythingUnlimitedWithoutASubscription() {
        TestFixtures.ProvisionedTenant t = provision("ent");
        exemptions.set(t.tenantId(), "on-premise", rootId);
        service.invalidate(t.tenantId());
        Entitlement e = entitlements.current(t.tenantId());
        assertThat(e.exempt()).isTrue();
        assertThat(e.maxUsers()).isNull();
        assertThat(e.aiEnabled()).isTrue();
        assertThat(e.sellingEnabled()).isTrue();
        assertThat(e.quotas().aiCalls().unlimited()).isTrue();
        assertThat(e.quotas().meetingMinutes().unlimited()).isTrue();
        assertThat(e.videoBytesLimit()).isNull();
        assertThat(e.commissionPct()).isZero();
        exemptions.clear(t.tenantId());
        service.invalidate(t.tenantId());
        assertThat(entitlements.current(t.tenantId()).exempt()).isFalse();
    }

    @Test
    void usageAndCreditsFillTheQuotasAndOverflowGoesToCredits() {
        TestFixtures.ProvisionedTenant t = provision("ent");
        meter.addAiCalls(t.tenantId(), 95);
        Entitlement e = entitlements.current(t.tenantId());
        assertThat(e.quotas().aiCalls().used()).isEqualTo(95);
        assertThat(e.quotas().aiCalls().remaining()).isEqualTo(5);
        assertThat(e.quotas().aiCalls().exhausted()).isFalse();
        credits.insert(new CreditStore.Credit(UUID.randomUUID(), t.tenantId(), CreditKind.AI, 50, "MANUAL", null, "regalo", rootId, Instant.now()));
        service.invalidate(t.tenantId());
        meter.addAiCalls(t.tenantId(), 10);   // 5 del plan y 5 de los créditos
        e = entitlements.current(t.tenantId());
        assertThat(e.quotas().aiCalls().used()).isEqualTo(105);
        assertThat(e.quotas().aiCalls().fromCredits()).isEqualTo(5);
        assertThat(e.quotas().aiCalls().credits()).isEqualTo(45);
        assertThat(e.quotas().aiCalls().remaining()).isEqualTo(45);
        meter.addTranscriptionSeconds(t.tenantId(), 150);
        meter.addMeetingMinutes(t.tenantId(), 400);   // por encima del cupo de 300 sin créditos: se registra igual
        e = entitlements.current(t.tenantId());
        assertThat(e.quotas().transcriptionMinutes().used()).isEqualTo(3);
        assertThat(e.quotas().meetingMinutes().used()).isEqualTo(400);
        assertThat(e.quotas().meetingMinutes().exhausted()).isTrue();
        assertThat(e.aiEnabled()).isTrue();   // los cupos no se imponen en esta configuración (enforce-quotas=false)
    }

    @Test
    void activeUsersAreThoseWhoLoggedInOrWereCreatedInTheLastThirtyDays() {
        TestFixtures.ProvisionedTenant t = provision("ent");
        assertThat(entitlements.current(t.tenantId()).usedUsers()).isEqualTo(1);
        superuser("UPDATE app_user SET created_at = now() - interval '40 days', last_login_at = NULL WHERE tenant_id = '" + t.tenantId() + "'");
        service.invalidate(t.tenantId());
        assertThat(entitlements.current(t.tenantId()).usedUsers()).isZero();
        superuser("UPDATE app_user SET last_login_at = now() - interval '10 days' WHERE tenant_id = '" + t.tenantId() + "'");
        service.invalidate(t.tenantId());
        assertThat(entitlements.current(t.tenantId()).usedUsers()).isEqualTo(1);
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
    void requireAiThrowsOnlyOnAPlanWithoutAiQuota() {
        TestFixtures.ProvisionedTenant free = provision("ent");
        assertThatCode(() -> TenantContext.runAs(free.tenantId(), entitlements::requireAi)).doesNotThrowAnyException();   // v2: FREE incluye IA

        TestFixtures.ProvisionedTenant noAi = provision("ent");
        BillingPlanStore.Plan plan = new BillingPlanStore.Plan(UUID.randomUUID(), "NOAI_ENT", "Sin IA", PlanKind.TIERED, 50, 1000, true, false, 99, null, null, null,
                new BillingPlanStore.Quotas(0, null, null, null, null, null, false));
        plans.insert(plan);
        try {
            Instant now = Instant.now();
            planAfter(noAi, sub(plans, noAi.tenantId(), "NOAI_ENT", SubscriptionStatus.ACTIVE, now.minusSeconds(60), now.plus(Duration.ofDays(30)), false));
            assertThatThrownBy(() -> TenantContext.runAs(noAi.tenantId(), entitlements::requireAi))
                    .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.AI_NOT_IN_PLAN));
        } finally {
            superuser("DELETE FROM tenant_subscription WHERE plan_id = '" + plan.id() + "'", "DELETE FROM billing_plan WHERE id = '" + plan.id() + "'");
        }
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
