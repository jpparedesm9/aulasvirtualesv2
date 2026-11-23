package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class SubscriptionFlowTest extends BillingTestSupport {

    @Autowired PaymentStore payments;
    @Autowired SubscriptionService service;
    @Autowired BillingReconciler reconciler;

    /** v2 (V42) oculta COMMUNITY y STANDARD; estas pruebas los usan como planes contratables, así que los activan y los dejan como los sembró V42. */
    @org.junit.jupiter.api.BeforeEach
    void offerLegacyPlans() { superuser("UPDATE billing_plan SET active = true WHERE code IN ('COMMUNITY','STANDARD')"); }

    /** El catálogo es global: cada prueba lo deja como lo sembró la migración (sin ids de PayPal; COMMUNITY y STANDARD ocultos desde V42). */
    @AfterEach
    void restoreCatalog() {
        superuser("UPDATE billing_plan SET active = false WHERE code IN ('COMMUNITY','STANDARD')",
                "UPDATE billing_plan SET paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL");
    }

    private String checkout(String plan, String period) {
        MvcTestResult r = api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"" + plan + "\",\"period\":\"" + period + "\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.approveUrl")).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        return TenantApi.json(r, "$.subscriptionId");
    }

    private String paypalIdOf(String subscriptionId) { return subs.byId(UUID.fromString(subscriptionId)).orElseThrow().paypalSubscriptionId(); }

    private void approveAndReturn(String subscriptionId) {
        FakePayPal.get().activate(paypalIdOf(subscriptionId));
        assertThat(api.post(admin, "/api/tenant/billing/return", "{\"subscriptionId\":\"" + subscriptionId + "\"}").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void freeTenantSubscribesToBasicAndBecomesActiveOnReturn() {
        String id = checkout("BASIC", "MONTHLY");
        assertThat(subs.byId(UUID.fromString(id)).orElseThrow().status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("FREE");
        approveAndReturn(id);
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.entitlement.planCode")).isEqualTo("BASIC");
        assertThat(TenantApi.<Boolean>json(o, "$.entitlement.aiEnabled")).isTrue();
        assertThat(TenantApi.<String>json(o, "$.current.status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<String>json(o, "$.current.currentPeriodEnd")).isNotNull();
        MvcTestResult me = api.get(admin, "/api/auth/me");
        assertThat(TenantApi.<String>json(me, "$.entitlement.planCode")).isEqualTo("BASIC");
        assertThat(TenantApi.<Boolean>json(me, "$.entitlement.aiEnabled")).isTrue();
    }

    @Test
    void freeTenantCheckoutIsExposedAsPendingInTheOverviewAndTheReturnActivatesIt() {
        String id = checkout("BASIC", "MONTHLY");
        // sin plan vigente el PENDING rige «desde ahora»: no es current ni scheduled, pero el retorno de PayPal necesita su id (spec §6.2)
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.pending.id")).isEqualTo(id);
        assertThat(TenantApi.<String>json(o, "$.pending.status")).isEqualTo("PENDING");
        assertThat(TenantApi.<String>json(o, "$.pending.planCode")).isEqualTo("BASIC");
        assertThat(TenantApi.<Object>json(o, "$.current")).isNull();
        assertThat(TenantApi.<Object>json(o, "$.scheduled")).isNull();
        FakePayPal.get().activate(paypalIdOf(id));
        MvcTestResult r = api.post(admin, "/api/tenant/billing/return", "{\"subscriptionId\":\"" + id + "\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.current.id")).isEqualTo(id);
        assertThat(TenantApi.<String>json(r, "$.current.status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<Object>json(r, "$.pending")).isNull();
        assertThat(TenantApi.<String>json(r, "$.entitlement.planCode")).isEqualTo("BASIC");
    }

    @Test
    void aPendingDowngradeIsShownAsPendingNotScheduledAndCancelClosesIt() {
        String pro = checkout("PRO", "MONTHLY");
        approveAndReturn(pro);
        String basic = checkout("BASIC", "MONTHLY");   // empieza al fin del periodo de PRO: effective_from futuro, aún sin aprobar
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.pending.id")).isEqualTo(basic);
        assertThat(TenantApi.<Object>json(o, "$.scheduled")).isNull();   // «Cambio programado» es solo lo ya aprobado
        assertThat(TenantApi.<String>json(o, "$.current.id")).isEqualTo(pro);
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(sub(pro).cancelAtPeriodEnd()).isTrue();
        assertThat(TenantApi.<Object>json(api.get(admin, "/api/tenant/billing"), "$.pending")).isNull();
    }

    @Test
    void cancelClosesTheOpenCheckoutOfAFreeTenant() {
        String id = checkout("BASIC", "MONTHLY");
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{}").getResponse().getStatus()).isEqualTo(409);   // ya no queda nada
    }

    @Test
    void cancelDoesNotCloseABlindCheckoutThatPayPalMayAlreadyBeCharging() {
        String id = checkout("BASIC", "MONTHLY");
        FakePayPal.get().activate(paypalIdOf(id));          // la aprobaron y el webhook aún no llegó
        FakePayPal.get().failCancellation(true);            // y PayPal no deja cancelarla ahora
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(sub(id).status().open()).isTrue();      // no se cierra a ciegas: seguiría cobrando
        assertThat(sub(id).cancelAtPeriodEnd()).isTrue();   // queda marcada para que el repaso la dé de baja
        FakePayPal.get().failCancellation(false);
        reconciler.tick();
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(sub(id).status().open()).isFalse();
    }

    @Test
    void upgradeAppliesImmediatelyAndStartsBillingAfterTheCreditDays() {
        String basic = checkout("BASIC", "MONTHLY");
        approveAndReturn(basic);
        String pro = checkout("PRO", "MONTHLY");
        // 30 días de Básico (2 500) = 2 500 de crédito; Pro mensual cuesta 5 900 / 30 por día ⇒ 12 días gratis (no el mes entero)
        FakePayPal.FakeSub created = FakePayPal.get().subscription(paypalIdOf(pro)).orElseThrow();
        assertThat(created.startTime()).isCloseTo(Instant.now().plus(12, ChronoUnit.DAYS), within(1, ChronoUnit.MINUTES));
        approveAndReturn(pro);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("PRO");
        assertThat(subs.byId(UUID.fromString(basic)).orElseThrow().status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void downgradeAppliesAtPeriodEndAndShowsAsScheduled() {
        String pro = checkout("PRO", "MONTHLY");
        approveAndReturn(pro);
        String basic = checkout("BASIC", "ANNUAL");
        approveAndReturn(basic);
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<Object>json(o, "$.pending")).isNull();
        assertThat(TenantApi.<String>json(o, "$.entitlement.planCode")).isEqualTo("PRO");
        assertThat(TenantApi.<Boolean>json(o, "$.current.cancelAtPeriodEnd")).isTrue();
        assertThat(TenantApi.<String>json(o, "$.scheduled.planCode")).isEqualTo("BASIC");
        assertThat(TenantApi.<String>json(o, "$.scheduled.period")).isEqualTo("ANNUAL");
        assertThat(FakePayPal.get().subscription(paypalIdOf(pro)).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void cancelKeepsTheRightUntilPeriodEnd() {
        String basic = checkout("BASIC", "MONTHLY");
        approveAndReturn(basic);
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{}").getResponse().getStatus()).isEqualTo(200);
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.entitlement.planCode")).isEqualTo("BASIC");
        assertThat(TenantApi.<Boolean>json(o, "$.entitlement.cancelAtPeriodEnd")).isTrue();
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{}").getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void checkoutValidatesPlanPeriodAndConfiguration() {
        platformPatch("/api/platform/billing/plans/" + plans.byCode("COMMUNITY").orElseThrow().id(), "{\"active\":false}");
        assertThat(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"COMMUNITY\",\"period\":\"MONTHLY\"}").getResponse().getStatus()).isEqualTo(422);   // inactivo
        assertThat(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"FREE\",\"period\":\"MONTHLY\"}").getResponse().getStatus()).isEqualTo(422);
        platformPatch("/api/platform/billing/plans/" + plans.byCode("COMMUNITY").orElseThrow().id(), "{\"active\":true}");
        assertThat(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"COMMUNITY\",\"period\":\"ANNUAL\"}").getResponse().getStatus()).isEqualTo(422);   // solo mensual
        String first = checkout("BASIC", "MONTHLY");
        assertThat(checkout("BASIC", "MONTHLY")).isEqualTo(first);   // PENDING reciente del mismo plan: se reutiliza
        settings.clear(rootId, SettingKeys.PAYPAL_CLIENT_SECRET);
        assertThat(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"PRO\",\"period\":\"MONTHLY\"}").getResponse().getStatus()).isEqualTo(503);
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/billing"), "$.paypalConfigured")).isFalse();
    }

    @Test
    void returnRejectsSubscriptionsOfOtherTenantsAndStudentsCannotSeeBilling() {
        String id = checkout("BASIC", "MONTHLY");
        TestFixtures.ProvisionedTenant other = provision("bill2");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/billing/return", "{\"subscriptionId\":\"" + id + "\"}").getResponse().getStatus()).isEqualTo(404);
        api.createUser(admin, "alumna");
        String studentToken = api.login("alumna", "ClaveUser123");
        assertThat(api.get(studentToken, "/api/tenant/billing").getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void reconcilingTwiceChangesNothingTheSecondTime() {
        String id = checkout("BASIC", "MONTHLY");
        FakePayPal.get().activate(paypalIdOf(id));
        SubscriptionStore.Sub first = service.reconcile(subs.byId(UUID.fromString(id)).orElseThrow());
        SubscriptionStore.Sub second = service.reconcile(first);
        assertThat(first.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(second.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        // Either side may come from memory (nanoseconds on a Linux JDK) or from the row (Postgres ROUNDS to microseconds, it does not truncate):
        // the same instant can differ by one microsecond, so compare within the column's precision.
        assertThat(second.effectiveFrom()).isCloseTo(first.effectiveFrom(), within(1, ChronoUnit.MICROS));
        assertThat(second.currentPeriodEnd()).isCloseTo(first.currentPeriodEnd(), within(1, ChronoUnit.MICROS));
    }

    @Test
    void remoteCancellationKeepsTheRightUntilPeriodEndAndSuspensionMarksPastDue() {
        String id = checkout("BASIC", "MONTHLY");
        approveAndReturn(id);
        SubscriptionStore.Sub active = subs.byId(UUID.fromString(id)).orElseThrow();
        FakePayPal.get().suspend(active.paypalSubscriptionId());
        assertThat(service.reconcile(active).status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        FakePayPal.get().cancel(active.paypalSubscriptionId());
        SubscriptionStore.Sub cancelled = service.reconcile(subs.byId(active.id()).orElseThrow());
        assertThat(cancelled.status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(cancelled.cancelAtPeriodEnd()).isTrue();
        assertThat(service.expire(cancelled).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("FREE");
    }

    @Test
    void manualGrantReplacesPaidSubscriptionAndRevokeFallsBackToFree() {
        String id = checkout("BASIC", "MONTHLY");
        approveAndReturn(id);
        service.grantManual(t.tenantId(), rootId, "PRO", SubscriptionPeriod.MONTHLY, Instant.now().plus(30, ChronoUnit.DAYS), "cortesía");
        assertThat(subs.byId(UUID.fromString(id)).orElseThrow().status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("PRO");
        service.revokeManual(t.tenantId());
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("FREE");
    }

    @Test
    void paymentStoreIgnoresDuplicateSalesAndPagesByTenantAndDate() {
        String id = checkout("BASIC", "MONTHLY");
        UUID subId = UUID.fromString(id);
        Instant paid = Instant.now();
        PaymentStore.Payment p = new PaymentStore.Payment(UUID.randomUUID(), t.tenantId(), subId, "PLATFORM_PLAN", 2000, "SALE-" + UUID.randomUUID(), "COMPLETED", paid, null);
        assertThat(payments.insertIfAbsent(p)).isTrue();
        assertThat(payments.insertIfAbsent(new PaymentStore.Payment(UUID.randomUUID(), t.tenantId(), subId, "PLATFORM_PLAN", 2000, p.paypalSaleId(), "COMPLETED", paid, null))).isFalse();
        assertThat(payments.ofTenant(t.tenantId(), 10)).hasSize(1);
        assertThat(payments.page(null, null, t.tenantId(), 0, 10)).extracting(PaymentStore.Payment::id).containsExactly(p.id());
        assertThat(payments.page(paid.plusSeconds(60), null, t.tenantId(), 0, 10)).isEmpty();
        assertThat(payments.bySaleId(p.paypalSaleId())).isPresent();
        assertThat(payments.markRefunded(p.id())).isTrue();
        assertThat(payments.markRefunded(p.id())).isFalse();
        assertThat(payments.bySaleId(p.paypalSaleId()).orElseThrow().status()).isEqualTo("REFUNDED");
    }


    private SubscriptionStore.Sub sub(String id) { return subs.byId(UUID.fromString(id)).orElseThrow(); }

    // ------------------------------------------------------------------ subida con crédito en días

    /** Básico anual aprobado al que le quedan {@code days} días hasta el próximo cobro. */
    private String annualBasicWithDaysLeft(int days) {
        String basic = checkout("BASIC", "ANNUAL");
        approveAndReturn(basic);
        superuser("UPDATE tenant_subscription SET current_period_end = now() + interval '" + days + " days' WHERE id = '" + basic + "'");
        return basic;
    }

    private Instant startTimeSentToPayPal(String subscriptionId) {
        return FakePayPal.get().subscription(paypalIdOf(subscriptionId)).orElseThrow().startTime();
    }

    private MvcTestResult preview(String plan, String period) {
        return api.get(admin, "/api/tenant/billing/checkout/preview?planCode=" + plan + "&period=" + period);
    }

    @Test
    void upgradeStartsBillingAfterTheCreditDays() {
        String basic = annualBasicWithDaysLeft(334);
        String campus = checkout("CAMPUS", "ANNUAL");
        // 25 000 × 334 / 365 = 22 877 de crédito; Campus anual = 169 000 / 365 por día ⇒ 49 días
        assertThat(startTimeSentToPayPal(campus)).isCloseTo(Instant.now().plus(49, ChronoUnit.DAYS), within(1, ChronoUnit.MINUTES));
        approveAndReturn(campus);
        // la PayPal empieza a cobrar en 49 días, pero el plan rige ya
        assertThat(sub(campus).effectiveFrom()).isBeforeOrEqualTo(Instant.now());
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("CAMPUS");
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void upgradeFromACouponChargesNow() {
        Instant now = Instant.now();
        UUID basicPlan = plans.byCode("BASIC").orElseThrow().id();
        subs.insert(new SubscriptionStore.Sub(UUID.randomUUID(), t.tenantId(), basicPlan, SubscriptionPeriod.MONTHLY, SubscriptionSource.COUPON,
                SubscriptionStatus.ACTIVE, null, now.minus(1, ChronoUnit.DAYS), now.minus(1, ChronoUnit.DAYS), now.plus(29, ChronoUnit.DAYS), false,
                coupon(basicPlan), null, null, null, null, now, now));
        String pro = checkout("PRO", "MONTHLY");
        // un regalo no se convierte en días pagados: PayPal cobra al aprobar (sin start_time)
        assertThat(startTimeSentToPayPal(pro)).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(sub(pro).effectiveFrom()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void upgradeAfterARefundedLastChargeGivesNoCredit() {
        String basic = annualBasicWithDaysLeft(334);
        PaymentStore.Payment p = new PaymentStore.Payment(UUID.randomUUID(), t.tenantId(), UUID.fromString(basic), "PLATFORM_PLAN", 25_000,
                "SALE-" + UUID.randomUUID(), "COMPLETED", Instant.now().minus(31, ChronoUnit.DAYS), null);
        assertThat(payments.insertIfAbsent(p)).isTrue();
        assertThat(payments.markRefunded(p.id())).isTrue();
        String campus = checkout("CAMPUS", "ANNUAL");
        assertThat(startTimeSentToPayPal(campus)).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void upgradeFromPastDueChargesNow() {
        String basic = annualBasicWithDaysLeft(334);
        FakePayPal.get().suspend(paypalIdOf(basic));
        assertThat(service.reconcile(sub(basic)).status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        String campus = checkout("CAMPUS", "ANNUAL");
        assertThat(startTimeSentToPayPal(campus)).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void secondUpgradeKeepsTheValueOfTheFreeDays() {
        annualBasicWithDaysLeft(334);
        String pro = checkout("PRO", "ANNUAL");
        // 22 877 de crédito / (59 000 / 365) = 141 días de Pro
        Instant proFirstCharge = startTimeSentToPayPal(pro);
        assertThat(proFirstCharge).isCloseTo(Instant.now().plus(141, ChronoUnit.DAYS), within(1, ChronoUnit.MINUTES));
        approveAndReturn(pro);
        // por el camino real: la activación deja el fin del periodo en el primer cobro, sin parchear la fila
        assertThat(sub(pro).currentPeriodEnd()).isCloseTo(proFirstCharge, within(1, ChronoUnit.MINUTES));
        // 141 días × 59 000 / 365 = 22 792 de crédito; Campus anual ⇒ 22 792 × 365 / 169 000 = 49 días
        assertThat(TenantApi.<Integer>json(preview("CAMPUS", "ANNUAL"), "$.creditCents")).isBetween(22_791, 22_792);
        String campus = checkout("CAMPUS", "ANNUAL");
        assertThat(startTimeSentToPayPal(campus)).isCloseTo(Instant.now().plus(49, ChronoUnit.DAYS), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void upgradeWithCreditEndsTheFirstPeriodAtTheFirstChargeAndAppliesNow() {
        annualBasicWithDaysLeft(334);
        String campus = checkout("CAMPUS", "ANNUAL");
        Instant firstCharge = startTimeSentToPayPal(campus);
        approveAndReturn(campus);
        // aún no cobrada: los días gratis terminan en el primer cobro, no un periodo después
        assertThat(sub(campus).currentPeriodEnd()).isCloseTo(firstCharge, within(1, ChronoUnit.MINUTES));
        assertThat(sub(campus).effectiveFrom()).isBeforeOrEqualTo(Instant.now());
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("CAMPUS");
    }

    @Test
    void upgradeWithCreditEndsAtTheFirstChargeEvenIfPayPalOmitsNextBillingTime() {
        annualBasicWithDaysLeft(334);
        String campus = checkout("CAMPUS", "ANNUAL");
        Instant firstCharge = startTimeSentToPayPal(campus);
        FakePayPal.get().omitNextBillingTime(true);
        approveAndReturn(campus);
        assertThat(sub(campus).currentPeriodEnd()).isCloseTo(firstCharge, within(1, ChronoUnit.MINUTES));
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("CAMPUS");
    }

    @Test
    void cancellingRightAfterAnUpgradeKeepsThePlanOnlyUntilTheFirstCharge() {
        annualBasicWithDaysLeft(334);
        String campus = checkout("CAMPUS", "ANNUAL");
        Instant firstCharge = startTimeSentToPayPal(campus);
        FakePayPal.get().omitNextBillingTime(true);   // el peor caso: PayPal no dice cuándo cobra
        approveAndReturn(campus);
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{}").getResponse().getStatus()).isEqualTo(200);
        reconciler.tick();   // PayPal ya la tiene CANCELLED: el repaso no le alarga ni le acorta el derecho
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.entitlement.planCode")).isEqualTo("CAMPUS");
        assertThat(TenantApi.<Boolean>json(o, "$.entitlement.cancelAtPeriodEnd")).isTrue();
        assertThat(Instant.parse(TenantApi.<String>json(o, "$.entitlement.periodEnd"))).isCloseTo(firstCharge, within(1, ChronoUnit.MINUTES));
        SubscriptionStore.Sub cancelled = sub(campus);
        assertThat(cancelled.currentPeriodEnd()).isCloseTo(firstCharge, within(1, ChronoUnit.MINUTES));
        // vence al llegar el primer cobro que ya no ocurrirá, no un periodo después
        assertThat(SubscriptionService.isDue(cancelled, firstCharge.minus(1, ChronoUnit.HOURS), Duration.ZERO)).isFalse();
        assertThat(SubscriptionService.isDue(cancelled, firstCharge.plus(1, ChronoUnit.HOURS), Duration.ZERO)).isTrue();
    }

    @Test
    void downgradeStillStartsAtPeriodEnd() {
        String pro = checkout("PRO", "MONTHLY");
        approveAndReturn(pro);
        Instant proEnd = sub(pro).currentPeriodEnd();
        MvcTestResult p = preview("BASIC", "MONTHLY");
        assertThat(TenantApi.<Boolean>json(p, "$.upgrade")).isFalse();
        assertThat(TenantApi.<Integer>json(p, "$.creditCents")).isZero();
        assertThat(Instant.parse(TenantApi.<String>json(p, "$.firstChargeAt"))).isCloseTo(proEnd, within(2, ChronoUnit.SECONDS));
        String basic = checkout("BASIC", "MONTHLY");
        assertThat(startTimeSentToPayPal(basic)).isCloseTo(proEnd, within(2, ChronoUnit.SECONDS));
    }

    @Test
    void previewMatchesWhatCheckoutSends() {
        annualBasicWithDaysLeft(334);
        MvcTestResult p = preview("CAMPUS", "ANNUAL");
        assertThat(p.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Boolean>json(p, "$.upgrade")).isTrue();
        assertThat(TenantApi.<Integer>json(p, "$.creditCents")).isEqualTo(22_877);
        Instant firstCharge = Instant.parse(TenantApi.json(p, "$.firstChargeAt"));
        String campus = checkout("CAMPUS", "ANNUAL");
        assertThat(startTimeSentToPayPal(campus)).isCloseTo(firstCharge, within(1, ChronoUnit.MINUTES));
        // sin crédito (subida desde el plan gratuito no aplica: no hay vigente) el primer cobro es ahora
        TestFixtures.ProvisionedTenant other = provision("bill4");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        MvcTestResult free = otherApi.get(otherAdmin, "/api/tenant/billing/checkout/preview?planCode=BASIC&period=MONTHLY");
        assertThat(TenantApi.<Integer>json(free, "$.creditCents")).isZero();
        assertThat(Instant.parse(TenantApi.<String>json(free, "$.firstChargeAt"))).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        // mismo permiso que el checkout: un alumno no puede consultarla
        api.createUser(admin, "alumno");
        assertThat(api.get(api.login("alumno", "ClaveUser123"), "/api/tenant/billing/checkout/preview?planCode=CAMPUS&period=ANNUAL").getResponse().getStatus()).isEqualTo(403);
    }

    private int checkoutStatus(String plan, String period) {
        return api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"" + plan + "\",\"period\":\"" + period + "\"}").getResponse().getStatus();
    }

    @Test
    void checkoutIsRejectedWhileAnApprovedScheduledChangeExistsAndAllowedAfterCancellingIt() {
        approveAndReturn(checkout("PRO", "MONTHLY"));
        String basic = checkout("BASIC", "ANNUAL");
        approveAndReturn(basic);
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(checkoutStatus("STANDARD", "MONTHLY")).isEqualTo(409);
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(checkoutStatus("STANDARD", "MONTHLY")).isEqualTo(200);
    }

    @Test
    void approvingASecondCheckoutAfterTheFirstWasRetiredCancelsItAtPayPalAndLeavesOnlyOneLiveSubscription() {
        String first = checkout("BASIC", "MONTHLY");
        String second = checkout("PRO", "MONTHLY");
        approveAndReturn(first);   // al activarse retira la otra PENDING (PayPal la cancela y queda CANCELLED)
        assertThat(sub(second).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        // la persona aprueba igualmente el enlace de la segunda en PayPal y vuelve: PayPal la tiene ACTIVE y aquí es terminal
        approveAndReturn(second);
        assertThat(sub(second).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(second)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(sub(first).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(FakePayPal.get().subscription(paypalIdOf(first)).orElseThrow().status()).isEqualTo("ACTIVE");
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("BASIC");
    }

    @Test
    void anotherOpenSubscriptionIsRetiredAndCancelledAtPayPalWhenTheNewOneActivates() {
        approveAndReturn(checkout("PRO", "MONTHLY"));
        String scheduled = checkout("BASIC", "MONTHLY");
        String other = checkout("STANDARD", "MONTHLY");
        approveAndReturn(scheduled);   // cancela la otra PENDING en PayPal y la deja CANCELLED
        // la otra vuelve a quedar PENDING (p. ej. PayPal rechazó su baja): al activarse debe retirar la programada viva
        superuser("UPDATE tenant_subscription SET status = 'PENDING', cancel_at_period_end = false WHERE id = '" + other + "'");
        assertThat(sub(scheduled).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        approveAndReturn(other);
        assertThat(sub(other).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(sub(scheduled).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(scheduled)).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void leftoverPendingIsClosedLocallyWithoutAPayPalCancelAndIsCancelledThereWhenItIsLaterApproved() {
        String first = checkout("BASIC", "MONTHLY");
        String second = checkout("PRO", "MONTHLY");
        FakePayPal.get().failCancellation(true);   // ni siquiera hace falta: PayPal no admite cancelar una APPROVAL_PENDING
        approveAndReturn(first);
        assertThat(sub(second).status()).isEqualTo(SubscriptionStatus.CANCELLED);   // sin aprobar no cobra: se cierra aquí
        assertThat(FakePayPal.get().subscription(paypalIdOf(second)).orElseThrow().status()).isEqualTo("APPROVAL_PENDING");
        FakePayPal.get().failCancellation(false);
        approveAndReturn(second);   // la aprueba tarde: el camino «varada» la da de baja en PayPal
        assertThat(sub(second).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(second)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("BASIC");
    }

    @Test
    void aFlaggedPendingThatPayPalStillHasUnapprovedIsClosedLocallyOnReconcile() {
        String id = checkout("BASIC", "MONTHLY");
        // marcada para retirarse sin haber podido leer PayPal (p. ej. caído durante la activación de otra)
        superuser("UPDATE tenant_subscription SET cancel_at_period_end = true WHERE id = '" + id + "'");
        assertThat(service.reconcile(sub(id)).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + paypalIdOf(id) + "/cancel")).isZero();
    }

    @Test
    void upgradeKeepsTheReplacedOpenAndFlaggedWhenPayPalCannotCancelItAndALaterReconcileRetries() {
        String basic = checkout("BASIC", "MONTHLY");
        approveAndReturn(basic);
        String pro = checkout("PRO", "MONTHLY");
        FakePayPal.get().failCancellation(true);
        approveAndReturn(pro);
        SubscriptionStore.Sub old = sub(basic);
        assertThat(old.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(old.cancelAtPeriodEnd()).isTrue();
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("ACTIVE");
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("PRO");   // el derecho ya es el de la nueva
        FakePayPal.get().failCancellation(false);
        service.reconcile(old);
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("PRO");
    }

    @Test
    void reconcilingATerminalRowThatPayPalHasActiveCancelsItAtPayPal() {
        String id = checkout("BASIC", "MONTHLY");
        superuser("UPDATE tenant_subscription SET status = 'CANCELLED' WHERE id = '" + id + "'");
        FakePayPal.get().activate(paypalIdOf(id));
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("ACTIVE");
        assertThat(service.reconcile(sub(id)).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("CANCELLED");
        FakePayPal.get().activate(paypalIdOf(id));
        FakePayPal.get().suspend(paypalIdOf(id));
        service.reconcile(sub(id));   // SUSPENDED también se cancela
        assertThat(FakePayPal.get().subscription(paypalIdOf(id)).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void tenOrMorePayPalSubscriptionsCreatedInTheLastHourBlockANewCheckout() {
        UUID plan = plans.byCode("BASIC").orElseThrow().id();
        for (int i = 0; i < 10; i++) {
            superuser("INSERT INTO tenant_subscription (id, tenant_id, plan_id, period, source, status, paypal_subscription_id, effective_from) VALUES ('%s', '%s', '%s', 'MONTHLY', 'PAYPAL', 'CANCELLED', 'I-LIMIT-%s-%d', now())"
                    .formatted(UUID.randomUUID(), t.tenantId(), plan, t.slug(), i));
        }
        MvcTestResult r = api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(429);
        // el límite es por institución
        TestFixtures.ProvisionedTenant other = provision("bill3");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/billing/checkout", "{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\"}").getResponse().getStatus()).isEqualTo(200);
    }
}
