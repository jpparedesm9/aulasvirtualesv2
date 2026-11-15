package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
    @Autowired PayPalWebhookService webhooks;
    @Autowired PaymentStore payments;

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

    /**
     * Seis bajas pendientes de esta institución, las más antiguas de toda la tabla (pedidas hace años, en orden), cada una con su
     * suscripción ACTIVE en PayPal. Se crean con checkouts de planes y periodos distintos (el checkout reutiliza uno igual reciente).
     */
    private List<Sub> sixPendingCancels() {
        String[][] combos = {{"BASIC", "MONTHLY"}, {"BASIC", "ANNUAL"}, {"PRO", "MONTHLY"}, {"PRO", "ANNUAL"}, {"CAMPUS", "MONTHLY"}, {"CAMPUS", "ANNUAL"}};
        List<Sub> rows = new ArrayList<>();
        for (int i = 0; i < combos.length; i++) {
            UUID id = service.checkout(t.tenantId(), t.adminUserId(), combos[i][0], SubscriptionPeriod.valueOf(combos[i][1])).subscriptionId();
            FakePayPal.get().activate(paypalIdOf(id));
            superuser("UPDATE tenant_subscription SET status = 'ACTIVE', effective_from = now() - interval '1 day', current_period_start = now(), current_period_end = now() + interval '20 days' WHERE id = '" + id + "'");
            subs.requestCancel(id, new Cancellation(Instant.parse("2001-01-01T00:00:00Z").plusSeconds(i), CancelOrigin.SELF, null, null, null, null, null));
            rows.add(sub(id));
        }
        return rows;
    }

    private long reads(Sub s) { return FakePayPal.get().count("GET", "/v1/billing/subscriptions/" + s.paypalSubscriptionId()); }

    @Test
    void theFastTickStopsAfterFiveConsecutivePayPalOutagesAndLeavesTheSixthUntouched() {
        List<Sub> rows = sixPendingCancels();
        FakePayPal.get().failSubscriptionReads(true);   // 500: caída de PayPal
        assertThatCode(reconciler::retryCancels).doesNotThrowAnyException();
        for (int i = 0; i < 5; i++) assertThat(reads(rows.get(i))).as("fila %d", i).isEqualTo(1);
        assertThat(reads(rows.get(5))).isZero();   // la pasada se detuvo: la sexta ni se leyó
        assertThat(rows).allSatisfy(r -> assertThat(sub(r.id()).cancellation().pending()).isTrue());
        FakePayPal.get().failSubscriptionReads(false);
        reconciler.retryCancels();
        assertThat(rows).allSatisfy(r -> assertThat(sub(r.id()).cancellation().pending()).isFalse());
    }

    @Test
    void rowsThatPayPalRefusesAreSkippedWithoutStoppingThePass() {
        List<Sub> rows = sixPendingCancels();
        for (int i = 0; i < 5; i++) FakePayPal.get().refuseCancellation(rows.get(i).paypalSubscriptionId());   // 422 propio de cada fila
        reconciler.retryCancels();
        for (int i = 0; i < 5; i++) {
            assertThat(sub(rows.get(i).id()).cancellation().pending()).isTrue();
            assertThat(FakePayPal.get().subscription(rows.get(i).paypalSubscriptionId()).orElseThrow().status()).isEqualTo("ACTIVE");
        }
        assertThat(sub(rows.get(5).id()).cancellation().pending()).isFalse();   // la sexta se procesó en la misma pasada
        assertThat(FakePayPal.get().subscription(rows.get(5).paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    // ------------------------------------------------------------------ cobro legítimo que se conserva: siempre da su periodo

    /** Venta de PayPal por la entrada del servicio (sin pasar por el límite de 60 webhooks por minuto del endpoint). */
    private void sale(UUID subscriptionId, String saleId, Instant paidAt) {
        String body = FakePayPal.get().webhookEvent("WH-S-" + UUID.randomUUID(), "PAYMENT.SALE.COMPLETED", "{\"id\":\"" + saleId
                + "\",\"billing_agreement_id\":\"" + paypalIdOf(subscriptionId) + "\",\"amount\":{\"total\":\"25.00\",\"currency\":\"USD\"},\"create_time\":\"" + paidAt + "\"}");
        Map<String, String> headers = Map.of("PAYPAL-AUTH-ALGO", "SHA256withRSA", "PAYPAL-CERT-URL", "https://api.sandbox.paypal.com/cert",
                "PAYPAL-TRANSMISSION-ID", "tx-" + UUID.randomUUID(), "PAYPAL-TRANSMISSION-SIG", "ok", "PAYPAL-TRANSMISSION-TIME", "2026-10-14T10:00:00Z");
        assertThat(webhooks.handle(headers, body.getBytes(StandardCharsets.UTF_8))).isEqualTo(200);
    }

    private static Instant plusMonth(Instant i) { return i.atOffset(ZoneOffset.UTC).plusMonths(1).toInstant(); }

    /** El plan sigue en vigor hasta {@code end} y, pasado ese fin, el repaso lo vence y la institución pasa al plan gratuito. */
    private void inForceUntilThenFree(UUID id, Instant end) {
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(sub(id).currentPeriodEnd()).isEqualTo(end);
        assertThat(sub(id).cancelAtPeriodEnd()).isTrue();
        assertThat(planCode()).isEqualTo("BASIC");
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + id + "'");
        reconciler.tick();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(planCode()).isEqualTo(plans.free().code());
    }

    /** Renovación cobrada en T (el periodo aún no se movió), baja confirmada en T + 1 min, y después llega la venta. */
    @Test
    void aRenewalChargedJustBeforeAConfirmedCancelStillGivesItsPaidPeriod() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + basic + "'");
        Instant renewal = sub(basic).currentPeriodEnd();
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        assertThat(sub(basic).cancellation().pending()).isFalse();
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.ACTIVE);   // la baja no la vence por un periodo que acaba de pasar
        sale(basic, "SALE-R-" + UUID.randomUUID(), renewal);
        inForceUntilThenFree(basic, plusMonth(renewal));
    }

    @Test
    void aRenewalChargedJustBeforeACancelConfirmedByTheFastTickStillGivesItsPaidPeriod() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + basic + "'");
        Instant renewal = sub(basic).currentPeriodEnd();
        FakePayPal.get().failCancellation(true);
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        FakePayPal.get().failCancellation(false);
        reconciler.retryCancels();
        assertThat(sub(basic).cancellation().pending()).isFalse();
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        sale(basic, "SALE-R-" + UUID.randomUUID(), renewal);
        inForceUntilThenFree(basic, plusMonth(renewal));
    }

    /** El repaso ya la venció (baja confirmada y periodo pasado) cuando llega la venta legítima: se reabre con el periodo pagado. */
    @Test
    void aLegitimateRenewalReopensARowThatExpiredAfterItsCancel() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + basic + "'");
        Instant renewal = sub(basic).currentPeriodEnd();
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        reconciler.tick();
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(planCode()).isEqualTo(plans.free().code());
        sale(basic, "SALE-R-" + UUID.randomUUID(), renewal);
        inForceUntilThenFree(basic, plusMonth(renewal));
    }

    // ------------------------------------------------------------------ relleno de ventas perdidas (ADR-0121)

    /** La renovación se cobró antes de la baja y su webhook se perdió: el repaso la encuentra en PayPal y da el periodo, no vence. */
    @Test
    void aRenewalWhoseWebhookWasLostIsRecoveredByTheSweepInsteadOfExpiring() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + basic + "'");
        Instant renewal = sub(basic).currentPeriodEnd();
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        long received = notices("billing.payment-received");
        String saleId = "SALE-REC-" + UUID.randomUUID();
        FakePayPal.get().charged(paypalIdOf(basic), saleId, "25.00", "1.20", renewal);   // cobrada, sin webhook

        reconciler.tick();

        PaymentStore.Payment p = payments.bySaleId(saleId).orElseThrow();
        assertThat(p.lateCharge()).isFalse();
        assertThat(p.amountCents()).isEqualTo(2500);
        assertThat(p.paidAt()).isEqualTo(renewal);
        assertThat(notices("billing.payment-received")).isGreaterThan(received);
        inForceUntilThenFree(basic, plusMonth(renewal));
    }

    /** Un segundo repaso y el webhook que llega tarde no duplican el pago ni el aviso. */
    @Test
    void aRecoveredSaleIsNotRecordedTwiceByAnotherSweepOrItsLateWebhook() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + basic + "'");
        Instant renewal = sub(basic).currentPeriodEnd();
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        String saleId = "SALE-REC-" + UUID.randomUUID();
        FakePayPal.get().charged(paypalIdOf(basic), saleId, "25.00", null, renewal);
        reconciler.tick();
        Instant end = sub(basic).currentPeriodEnd();
        long received = notices("billing.payment-received");

        reconciler.tick();
        sale(basic, saleId, renewal);   // el webhook perdido llega por fin

        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE paypal_sale_id = '" + saleId + "'")).isEqualTo(1);
        assertThat(notices("billing.payment-received")).isEqualTo(received);
        assertThat(sub(basic).currentPeriodEnd()).isEqualTo(end);
    }

    /** Un cobro posterior a la baja que solo se ve en PayPal se recupera como tardío: se reembolsa y la fila vence igual. */
    @Test
    void aLostLateChargeIsRecoveredAsLateAndRefunded() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + basic + "'");
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        String saleId = "SALE-RECL-" + UUID.randomUUID();
        FakePayPal.get().charged(paypalIdOf(basic), saleId, "25.00", null, Instant.now().minusMillis(1));

        reconciler.tick();

        assertThat(payments.bySaleId(saleId).orElseThrow().lateCharge()).isTrue();
        assertThat(payments.bySaleId(saleId).orElseThrow().status()).isEqualTo("REFUNDED");
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(planCode()).isEqualTo(plans.free().code());
    }

    /**
     * Sin poder leer las ventas en PayPal la fila no se vence a ciegas en esa pasada; una transacción que no es COMPLETED no se
     * recupera y, sin venta, la siguiente pasada la vence.
     */
    @Test
    void withoutReadingTheSalesTheRowIsNotExpiredAndOnlyCompletedOnesAreRecovered() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + basic + "'");
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        FakePayPal.get().transactionsOf(paypalIdOf(basic), "SALE-DECL-" + UUID.randomUUID(), "DECLINED", "25.00", null, Instant.now().minusSeconds(120));
        FakePayPal.get().failTransactionReads(true);

        reconciler.tick();
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.ACTIVE);

        FakePayPal.get().failTransactionReads(false);
        reconciler.tick();
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE subscription_id = '" + basic + "' AND paypal_sale_id LIKE 'SALE-DECL-%'")).isZero();
    }

    /** Sin hora de cobro (podría ser tardío) o en otra moneda no se recupera nada: solo queda el aviso para revisar; la fila vence. */
    @Test
    void aSaleWithoutAChargeTimeOrInAnotherCurrencyIsNotRecovered() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + basic + "'");
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        String noTime = "SALE-NT-" + UUID.randomUUID();
        String euros = "SALE-EU-" + UUID.randomUUID();
        FakePayPal.get().rawTransaction(paypalIdOf(basic), noTime, "COMPLETED", "25.00", "USD", null);
        FakePayPal.get().rawTransaction(paypalIdOf(basic), euros, "COMPLETED", "25.00", "EUR", Instant.now().minusSeconds(120).toString());

        reconciler.tick();

        assertThat(payments.bySaleId(noTime)).isEmpty();
        assertThat(payments.bySaleId(euros)).isEmpty();
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    /** PayPal puede mandar la hora sin fracción y con desfase «+0000»: se lee igual y la venta se recupera. */
    @Test
    void aChargeTimeWithACompactOffsetIsRead() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + basic + "'");
        Instant renewal = sub(basic).currentPeriodEnd();
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        String saleId = "SALE-OFF-" + UUID.randomUUID();
        String text = java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssxx").withZone(ZoneOffset.UTC).format(renewal);
        FakePayPal.get().rawTransaction(paypalIdOf(basic), saleId, "COMPLETED", "25.00", "USD", text);

        reconciler.tick();

        assertThat(payments.bySaleId(saleId).orElseThrow().paidAt()).isEqualTo(renewal.truncatedTo(ChronoUnit.SECONDS));
        assertThat(payments.bySaleId(saleId).orElseThrow().lateCharge()).isFalse();
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    @Autowired SaleRecoveryImpl recovery;

    @AfterEach
    void closeTheOutageBreaker() { recovery.resetOutages(); }

    /** Tras 5 caídas seguidas de PayPal la recuperación falla al momento, sin ir a PayPal (el repaso no espera plazos con el candado). */
    @Test
    void afterFiveOutagesInARowRecoveryFailsFastWithoutCallingPayPal() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        FakePayPal.get().failTransactionReads(true);
        for (int i = 0; i < SaleRecoveryImpl.OUTAGE_LIMIT; i++) {
            assertThatThrownBy(() -> recovery.recover(paypalIdOf(basic))).isInstanceOf(DomainException.class);
        }
        long calls = FakePayPal.get().count("GET", "/v1/billing/subscriptions/" + paypalIdOf(basic) + "/transactions");
        assertThat(calls).isEqualTo(SaleRecoveryImpl.OUTAGE_LIMIT);

        FakePayPal.get().failTransactionReads(false);
        assertThatThrownBy(() -> recovery.recover(paypalIdOf(basic))).isInstanceOf(DomainException.class);
        assertThat(FakePayPal.get().count("GET", "/v1/billing/subscriptions/" + paypalIdOf(basic) + "/transactions")).isEqualTo(calls);

        recovery.resetOutages();
        assertThat(recovery.recover(paypalIdOf(basic))).isZero();
    }

    @Test
    void aLateChargeOnAnExpiredRowIsRefundedAndDoesNotReopenIt() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + basic + "'");
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        reconciler.tick();
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        String saleId = "SALE-L-" + UUID.randomUUID();
        FakePayPal.get().registerSale(saleId, "25.00");
        sale(basic, saleId, Instant.now());   // cobrado después de pedir la baja
        assertThat(payments.bySaleId(saleId).orElseThrow().lateCharge()).isTrue();
        assertThat(payments.bySaleId(saleId).orElseThrow().status()).isEqualTo("REFUNDED");
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(planCode()).isEqualTo(plans.free().code());
    }

    /** Una baja vencida hace tiempo no se reabre: el periodo que pagaría la venta ya terminó. */
    @Test
    void aLegitimateSaleNeverReopensARowWhosePaidPeriodIsAlreadyOver() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        superuser("UPDATE tenant_subscription SET current_period_end = now() - interval '40 days' WHERE id = '" + basic + "'");
        Instant oldEnd = sub(basic).currentPeriodEnd();
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        reconciler.tick();
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        sale(basic, "SALE-O-" + UUID.randomUUID(), oldEnd);
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(sub(basic).currentPeriodEnd()).isEqualTo(oldEnd);
        assertThat(planCode()).isEqualTo(plans.free().code());
    }

    /** Con un cambio programado la vigente ya está marcada (sin datos de la baja): cancelar registra origen, motivo y quién, y avisa una vez. */
    @Test
    void cancellingWithAScheduledChangeRecordsTheReasonOnTheCurrentPlan() {
        UUID pro = activePlan("PRO", SubscriptionPeriod.MONTHLY);
        UUID basic = service.checkout(t.tenantId(), t.adminUserId(), "BASIC", SubscriptionPeriod.MONTHLY).subscriptionId();
        FakePayPal.get().activate(paypalIdOf(basic));
        service.reconcile(sub(basic));   // bajada aprobada: empieza al fin de Pro, que queda marcada
        assertThat(sub(pro).cancelAtPeriodEnd()).isTrue();
        assertThat(sub(pro).cancellation()).isNull();
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.plan("PRICE", "caro"));
        assertThat(sub(basic).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        Sub cancelled = sub(pro);
        assertThat(cancelled.cancellation().origin()).isEqualTo(CancelOrigin.SELF);
        assertThat(cancelled.cancellation().reasonCode()).isEqualTo("PRICE");
        assertThat(cancelled.cancellation().reasonText()).isEqualTo("caro");
        assertThat(cancelled.cancellation().actor()).isEqualTo(t.adminUserId());
        assertThat(cancelled.cancellation().pending()).isFalse();
        assertThat(notices("billing.subscription-cancelled")).isEqualTo(1);
        assertThatThrownBy(() -> service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.BILLING_STATE));
        assertThat(notices("billing.subscription-cancelled")).isEqualTo(1);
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

    /** Cancela, mantiene (sucesora B aprobada, programada al fin E) y vuelve a cancelar con PayPal fallando: devuelve B, aún abierta. */
    private Sub keptThenCancelledWhilePayPalFails() {
        activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.NONE);
        Sub successor = sub(service.keep(t.tenantId(), t.adminUserId()).subscriptionId());
        FakePayPal.get().activate(successor.paypalSubscriptionId());
        service.reconcile(successor);
        assertThat(sub(successor.id()).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(sub(successor.id()).effectiveFrom()).isAfter(Instant.now());
        FakePayPal.get().failCancellation(true);
        service.cancel(t.tenantId(), t.adminUserId(), CancelReason.plan("PRICE", null));
        FakePayPal.get().failCancellation(false);
        return sub(successor.id());
    }

    /** La sucesora que PayPal no dejó cancelar lleva su baja registrada: entra en el reintento rápido, que la confirma y la cierra. */
    @Test
    void aKeptSuccessorWhoseCancelPayPalRefusedIsRetriedByTheFastTickAndClosed() {
        Sub b = keptThenCancelledWhilePayPalFails();
        assertThat(b.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(b.cancelAtPeriodEnd()).isTrue();
        assertThat(b.cancellation()).isNotNull();
        assertThat(b.cancellation().origin()).isEqualTo(CancelOrigin.SELF);
        assertThat(b.cancellation().pending()).isTrue();
        assertThat(subs.pendingCancels(10_000)).extracting(Sub::id).contains(b.id());
        assertThat(FakePayPal.get().subscription(b.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("ACTIVE");

        service.retryPendingCancels();

        Sub after = sub(b.id());
        assertThat(after.status()).isEqualTo(SubscriptionStatus.CANCELLED);   // nunca rigió y PayPal ya no la cobra
        assertThat(after.cancellation().pending()).isFalse();
        assertThat(FakePayPal.get().subscription(b.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(subs.pendingCancels(10_000)).extracting(Sub::id).doesNotContain(b.id());
    }

    /** Si PayPal cobra la sucesora antes de que el tic la dé de baja, el cobro es tardío: se reembolsa y no se avisa «pago recibido». */
    @Test
    void aChargeOnAKeptSuccessorAfterItsCancelRequestIsALateChargeAndIsRefunded() {
        Sub b = keptThenCancelledWhilePayPalFails();
        long received = notices("billing.payment-received");
        String saleId = "SALE-B-" + UUID.randomUUID();
        FakePayPal.get().registerSale(saleId, "25.00");

        sale(b.id(), saleId, Instant.now());

        PaymentStore.Payment p = payments.bySaleId(saleId).orElseThrow();
        assertThat(p.lateCharge()).isTrue();
        assertThat(p.status()).isEqualTo("REFUNDED");
        assertThat(FakePayPal.get().refundIds(saleId)).hasSize(1);
        assertThat(notices("billing.payment-received")).isEqualTo(received);
    }

    /** Un plan sustituido por un cambio de plan cuya baja PayPal rechazó lleva su baja registrada (origen PLATFORM) y la reintenta el tic. */
    @Test
    void aReplacedPlanWhoseCancelFailedOnAPlanChangeIsRecordedAndRetriedByTheFastTick() {
        UUID basic = activePlan("BASIC", SubscriptionPeriod.MONTHLY);
        UUID pro = service.checkout(t.tenantId(), t.adminUserId(), "PRO", SubscriptionPeriod.MONTHLY).subscriptionId();
        FakePayPal.get().activate(paypalIdOf(pro));
        FakePayPal.get().failCancellation(true);
        service.reconcile(sub(pro));
        FakePayPal.get().failCancellation(false);

        Sub old = sub(basic);
        assertThat(old.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(old.cancellation()).isNotNull();
        assertThat(old.cancellation().origin()).isEqualTo(CancelOrigin.PLATFORM);
        assertThat(old.cancellation().pending()).isTrue();
        assertThat(subs.pendingCancels(10_000)).extracting(Sub::id).contains(basic);

        service.retryPendingCancels();

        assertThat(sub(basic).cancellation().pending()).isFalse();
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(planCode()).isEqualTo("PRO");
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
