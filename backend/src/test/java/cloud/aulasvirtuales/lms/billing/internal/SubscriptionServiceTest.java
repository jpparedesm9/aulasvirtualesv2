package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Baja del plan de la institución (spec §4.1, §4.3 último párrafo y §4.6): motivo, intención antes que PayPal, reintento en el tic
 * rápido, baja por suspensión de la institución y «Mantener mi plan» sin crédito de subida.
 */
class SubscriptionServiceTest extends BillingTestSupport {

    @Autowired SubscriptionService service;
    @Autowired BillingReconciler reconciler;

    /** El catálogo es global: el checkout crea planes de PayPal perezosos y una prueba quita el tope de Campus; se deja como lo sembró V42. */
    @AfterEach
    void restoreCatalog() {
        superuser("UPDATE billing_plan SET paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL",
                "UPDATE billing_plan SET max_users = 1000 WHERE code = 'CAMPUS'");
    }

    private Sub sub(UUID id) { return subs.byId(id).orElseThrow(); }

    private String paypalIdOf(UUID id) { return sub(id).paypalSubscriptionId(); }

    /** Plan contratado y aprobado en PayPal (vigente ya, con el próximo cobro en un periodo). */
    private UUID activePlan(String plan, SubscriptionPeriod period) {
        UUID id = service.checkout(t.tenantId(), t.adminUserId(), plan, period).subscriptionId();
        FakePayPal.get().activate(paypalIdOf(id));
        assertThat(service.reconcile(sub(id)).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        return id;
    }

    private long notices(String type) {
        return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND type = '" + type + "'");
    }

    private String planCode() {
        entitlementService.invalidate(t.tenantId());
        return entitlementService.current(t.tenantId()).planCode();
    }

    @Test
    void cancellingWithAReasonKeepsThePlanUntilThePeriodEndAndThenFallsToFree() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.plan("MISSING_FEATURE", "  Nos falta el foro  "));
        Sub cancelled = sub(basic);
        assertThat(cancelled.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(cancelled.cancelAtPeriodEnd()).isTrue();
        assertThat(cancelled.cancellation().origin()).isEqualTo(CancelOrigin.SELF);
        assertThat(cancelled.cancellation().reasonCode()).isEqualTo("MISSING_FEATURE");
        assertThat(cancelled.cancellation().reasonText()).isEqualTo("Nos falta el foro");
        assertThat(cancelled.cancellation().actor()).isEqualTo(t.adminUserId());
        assertThat(cancelled.cancellation().pending()).isFalse();
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(planCode()).isEqualTo("BASIC");
        assertThat(notices("billing.subscription-cancelled")).isEqualTo(1);
        // el periodo pagado termina: el repaso lo vence y la institución pasa al plan gratuito
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + basic + "'");
        reconciler.tick();
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(planCode()).isEqualTo(plans.free().code());
    }

    @Test
    void cancellingWhilePayPalFailsDoesNotThrowStaysPendingAndTheFastTickConfirmsIt() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        FakePayPal.get().failCancellation(true);
        assertThatCode(() -> service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE)).doesNotThrowAnyException();
        Sub pending = sub(basic);
        assertThat(pending.cancelAtPeriodEnd()).isTrue();
        assertThat(pending.cancellation().pending()).isTrue();
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("ACTIVE");
        assertThat(notices("billing.subscription-cancelled")).isEqualTo(1);   // la institución la ve hecha
        assertThat(planCode()).isEqualTo("BASIC");

        FakePayPal.get().failCancellation(false);
        reconciler.retryCancels();
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(sub(basic).cancellation().pending()).isFalse();
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.ACTIVE);   // conserva el periodo pagado
    }

    @Test
    void aPendingCancelFreezesThePeriodEvenIfPayPalStillReportsTheNextCharge() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        FakePayPal.get().failCancellation(true);
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        superuser("UPDATE tenant_subscription SET current_period_end = now() + interval '5 days' WHERE id = '" + basic + "'");
        Instant end = sub(basic).currentPeriodEnd();
        service.reconcile(sub(basic));   // PayPal sigue ACTIVE con su próximo cobro en un mes
        assertThat(sub(basic).currentPeriodEnd()).isEqualTo(end);
        assertThat(sub(basic).cancellation().pending()).isTrue();
    }

    @Test
    void theFastTickStopsAfterFiveConsecutivePayPalOutages() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        FakePayPal.get().failCancellation(true);
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        FakePayPal.get().failCancellation(false);
        FakePayPal.get().failSubscriptionReads(true);   // 500: caída de PayPal
        assertThatCode(reconciler::retryCancels).doesNotThrowAnyException();
        assertThat(sub(basic).cancellation().pending()).isTrue();
        FakePayPal.get().failSubscriptionReads(false);
        reconciler.retryCancels();
        assertThat(sub(basic).cancellation().pending()).isFalse();
    }

    @Test
    void suspendingTheInstitutionCancelsThePlanWithoutTheCancelledNoticeAndNeverThrows() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        FakePayPal.get().failCancellation(true);
        assertThatCode(() -> service.cancelForSuspension(t.tenantId())).doesNotThrowAnyException();
        Sub s = sub(basic);
        assertThat(s.cancellation().origin()).isEqualTo(CancelOrigin.TENANT_SUSPENDED);
        assertThat(s.cancellation().reasonCode()).isNull();
        assertThat(s.cancellation().actor()).isNull();
        assertThat(s.cancellation().pending()).isTrue();
        assertThat(s.status()).isEqualTo(SubscriptionStatus.ACTIVE);   // el plan pagado se conserva hasta su fin
        assertThat(notices("billing.subscription-cancelled")).isZero();
        assertThatCode(() -> service.cancelForSuspension(t.tenantId())).doesNotThrowAnyException();   // repetirla no hace nada
        FakePayPal.get().failCancellation(false);
        reconciler.retryCancels();
        assertThat(sub(basic).cancellation().pending()).isFalse();
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void aRowFlaggedBeforeCancellationsWereRecordedIsTreatedAsAlreadyCancelled() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET cancel_at_period_end = true WHERE id = '" + basic + "'");
        assertThatThrownBy(() -> service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.BILLING_STATE));
        assertThatCode(() -> service.cancelForSuspension(t.tenantId())).doesNotThrowAnyException();
        assertThatCode(reconciler::retryCancels).doesNotThrowAnyException();
        assertThat(sub(basic).cancellation()).isNull();
        assertThat(service.overview(t.tenantId()).keepAvailable()).isTrue();
    }

    // ------------------------------------------------------------------ «Mantener mi plan»

    @Test
    void keepingThePlanIsNeverAnUpgradeEvenWithoutAUserCap() {
        Plan uncapped = new Plan(UUID.randomUUID(), "CAMPUS", "Campus", PlanKind.TIERED, null, 16_900, true, true, 45, null, null, null);
        assertThat(SubscriptionService.isUpgrade(uncapped, uncapped)).isFalse();
        Plan capped = new Plan(UUID.randomUUID(), "BASIC", "Básico", PlanKind.TIERED, 100, 2_500, true, true, 20, null, null, null);
        assertThat(SubscriptionService.isUpgrade(capped, uncapped)).isTrue();   // a otro plan sin tope sigue siendo subida
        assertThat(SubscriptionService.isUpgrade(capped, capped)).isFalse();
    }

    @Test
    void keepingAnUncappedPlanStartsAtThePeriodEndWithoutCreditAndLeavesNoGap() {
        superuser("UPDATE billing_plan SET max_users = NULL WHERE code = 'CAMPUS'");
        UUID campus = activePlan("CAMPUS", SubscriptionPeriod.ANNUAL);
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.plan("PRICE", null));
        Instant end = sub(campus).currentPeriodEnd();
        assertThat(service.overview(t.tenantId()).keepAvailable()).isTrue();

        SubscriptionService.ChangePreview preview = service.previewChange(t.tenantId(), "CAMPUS", SubscriptionPeriod.ANNUAL);
        assertThat(preview.upgrade()).isFalse();
        assertThat(preview.creditCents()).isZero();
        assertThat(preview.firstChargeAt()).isEqualTo(end);

        SubscriptionService.Checkout kept = service.keep(t.tenantId(), t.adminUserId());
        assertThat(kept.approveUrl()).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        Sub successor = sub(kept.subscriptionId());
        assertThat(successor.planId()).isEqualTo(sub(campus).planId());
        assertThat(successor.period()).isEqualTo(SubscriptionPeriod.ANNUAL);
        assertThat(FakePayPal.get().subscription(successor.paypalSubscriptionId()).orElseThrow().startTime()).isCloseTo(end, within(1, ChronoUnit.SECONDS));

        FakePayPal.get().activate(successor.paypalSubscriptionId());
        service.reconcile(successor);
        Sub approved = sub(successor.id());
        assertThat(approved.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(approved.effectiveFrom()).isEqualTo(end);   // toma el relevo justo al terminar lo pagado
        Sub old = sub(campus);
        assertThat(old.status()).isEqualTo(SubscriptionStatus.ACTIVE);   // sigue vigente hasta su último día
        assertThat(old.currentPeriodEnd()).isEqualTo(end);
        assertThat(subs.currentOf(t.tenantId(), end.minusSeconds(1)).orElseThrow().id()).isEqualTo(campus);
        assertThat(subs.currentOf(t.tenantId(), end.plusSeconds(1)).orElseThrow().id()).isEqualTo(successor.id());
        assertThat(planCode()).isEqualTo("CAMPUS");
        assertThat(service.overview(t.tenantId()).keepAvailable()).isFalse();   // ya hay un cambio programado
    }

    @Test
    void keepIsRejectedWithoutACancelledPayPalPlan() {
        assertThatThrownBy(() -> service.keep(t.tenantId(), t.adminUserId()))   // plan gratuito: nada que mantener
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.BILLING_STATE));
        activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        assertThatThrownBy(() -> service.keep(t.tenantId(), t.adminUserId()))   // vigente y sin cancelar
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.BILLING_STATE));
        assertThat(service.overview(t.tenantId()).keepAvailable()).isFalse();
    }

    @Test
    void keepIsRejectedWhenThePlanCanNoLongerBeBought() {
        activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        superuser("UPDATE billing_plan SET active = false WHERE code = 'BASIC'");
        try {
            assertThat(service.overview(t.tenantId()).keepAvailable()).isFalse();
            assertThatThrownBy(() -> service.keep(t.tenantId(), t.adminUserId()))
                    .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.BILLING_STATE));
        } finally {
            superuser("UPDATE billing_plan SET active = true WHERE code = 'BASIC'");
        }
    }

    @Test
    void keepIsRejectedForAManualPlan() {
        grantPlan(t.tenantId(), "PRO");
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        assertThat(service.overview(t.tenantId()).keepAvailable()).isFalse();
        assertThatThrownBy(() -> service.keep(t.tenantId(), t.adminUserId()))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.BILLING_STATE));
        assertThat(TenantApi.<Object>json(api.get(admin, "/api/tenant/billing"), "$.keepAvailable")).isEqualTo(false);
    }
}
