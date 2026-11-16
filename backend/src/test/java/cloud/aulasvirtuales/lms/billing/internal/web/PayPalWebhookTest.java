package cloud.aulasvirtuales.lms.billing.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.billing.internal.PayPalEventStore;
import cloud.aulasvirtuales.lms.billing.internal.PayPalWebhookService;
import cloud.aulasvirtuales.lms.billing.internal.PaymentStore;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PayPalWebhookTest extends BillingTestSupport {

    @Autowired PaymentStore payments;
    @Autowired PayPalEventStore eventStore;
    @Autowired JdbcTemplate jdbc;
    @Autowired cloud.aulasvirtuales.lms.billing.internal.SubscriptionService subscriptions;

    /** El catálogo es global: el checkout crea los planes de PayPal perezosamente y no deben sobrevivir a la prueba. */
    @AfterEach
    void restoreCatalog() {
        superuser("UPDATE billing_plan SET paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL");
    }

    private MvcTestResult post(String body, String sig) {
        return mvc.post().uri("/api/webhooks/paypal").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("PAYPAL-TRANSMISSION-ID", "tx-" + UUID.randomUUID()).header("PAYPAL-TRANSMISSION-TIME", "2026-10-14T10:00:00Z")
                .header("PAYPAL-TRANSMISSION-SIG", sig).header("PAYPAL-CERT-URL", "https://api.sandbox.paypal.com/cert").header("PAYPAL-AUTH-ALGO", "SHA256withRSA")
                .exchange();
    }

    /** Avisos de la institución de prueba (la tabla tiene RLS: se cuentan con el superusuario). */
    private long notices(String where) {
        return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND " + where);
    }

    private String pendingCheckout() {
        MvcTestResult r = api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\"}");
        return subs.byId(UUID.fromString(TenantApi.json(r, "$.subscriptionId"))).orElseThrow().paypalSubscriptionId();
    }

    @Test
    void activatedEventActivatesAndSaleCompletedRecordsOnePaymentEvenIfRepeated() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        assertThat(post(FakePayPal.get().webhookEvent("WH-1", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}"), "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(subs.byPayPalId(pp).orElseThrow().status()).isEqualTo(SubscriptionStatus.ACTIVE);

        String sale = FakePayPal.get().webhookEvent("WH-2", "PAYMENT.SALE.COMPLETED",
                "{\"id\":\"SALE-1\",\"billing_agreement_id\":\"" + pp + "\",\"amount\":{\"total\":\"20.00\",\"currency\":\"USD\"},\"create_time\":\"2026-10-14T10:00:00Z\"}");
        assertThat(post(sale, "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(post(sale, "ok").getResponse().getStatus()).isEqualTo(200);   // duplicado: 200 sin reprocesar
        assertThat(payments.ofTenant(t.tenantId(), 10)).hasSize(1);
        assertThat(payments.ofTenant(t.tenantId(), 10).get(0).amountCents()).isEqualTo(2000);
        assertThat(TenantApi.body(api.get(admin, "/api/tenant/billing"))).contains("\"amountCents\":2000");
        assertThat(notices("type IN ('billing.subscription-activated','billing.payment-received')")).isEqualTo(2);
        assertThat(eventStore.isProcessed("WH-2")).isTrue();
        assertThat(eventStore.errorOf("WH-2").orElse(null)).isNull();   // procesado sin nota
    }

    @Test
    void invalidSignatureOrMissingHeadersGive401WithoutStoringAnything() {
        String body = FakePayPal.get().webhookEvent("WH-3", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"I-none\"}");
        assertThat(post(body, "invalid").getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.post().uri("/api/webhooks/paypal").contentType(MediaType.APPLICATION_JSON).content(body).exchange().getResponse().getStatus()).isEqualTo(401);
        assertThat(eventStore.isProcessed("WH-3")).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM paypal_event WHERE id = 'WH-3'", Integer.class)).isZero();
    }

    @Test
    void paymentFailedMarksPastDueAndKeepsTheRightThenCancelledAtPeriodEnd() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        post(FakePayPal.get().webhookEvent("WH-4", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}"), "ok");
        FakePayPal.get().suspend(pp);
        assertThat(post(FakePayPal.get().webhookEvent("WH-5", "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "{\"id\":\"" + pp + "\"}"), "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(subs.byPayPalId(pp).orElseThrow().status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("BASIC");
        assertThat(notices("type = 'billing.payment-failed'")).isEqualTo(1);
        FakePayPal.get().cancel(pp);
        post(FakePayPal.get().webhookEvent("WH-6", "BILLING.SUBSCRIPTION.CANCELLED", "{\"id\":\"" + pp + "\"}"), "ok");
        assertThat(subs.byPayPalId(pp).orElseThrow().cancelAtPeriodEnd()).isTrue();
    }

    @Test
    void aLatePaymentFailedAfterARetryChargedDoesNotMarkPastDue() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        post(FakePayPal.get().webhookEvent("WH-41", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}"), "ok");
        Instant failedAt = Instant.now().minusSeconds(3600);
        FakePayPal.get().charged(pp, "S-RETRY", "25.00", "1.20", failedAt.plusSeconds(600));   // el reintento de PayPal sí cobró
        String failed = "{\"id\":\"" + pp + "\",\"billing_info\":{\"last_failed_payment\":{\"time\":\"" + failedAt + "\"}}}";
        assertThat(post(FakePayPal.get().webhookEvent("WH-42", "BILLING.SUBSCRIPTION.PAYMENT.FAILED", failed), "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(subs.byPayPalId(pp).orElseThrow().status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(notices("type = 'billing.payment-failed'")).isZero();
        assertThat(eventStore.errorOf("WH-42").orElse("")).contains("cobrado después del fallo");
    }

    @Test
    void aPaymentFailedWithoutALaterChargeStillMarksPastDue() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        post(FakePayPal.get().webhookEvent("WH-43", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}"), "ok");
        Instant failedAt = Instant.now().minusSeconds(3600);
        FakePayPal.get().charged(pp, "S-BEFORE", "25.00", "1.20", failedAt.minusSeconds(86_400));   // el cobro anterior al fallo no cuenta
        String failed = "{\"id\":\"" + pp + "\",\"billing_info\":{\"last_failed_payment\":{\"time\":\"" + failedAt + "\"}}}";
        post(FakePayPal.get().webhookEvent("WH-44", "BILLING.SUBSCRIPTION.PAYMENT.FAILED", failed), "ok");
        assertThat(subs.byPayPalId(pp).orElseThrow().status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(notices("type = 'billing.payment-failed'")).isEqualTo(1);
    }

    @Test
    void ifPayPalCannotListTheSalesAPaymentFailedMarksPastDueAsBefore() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        post(FakePayPal.get().webhookEvent("WH-45", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}"), "ok");
        Instant failedAt = Instant.now().minusSeconds(3600);
        FakePayPal.get().charged(pp, "S-RETRY2", "25.00", "1.20", failedAt.plusSeconds(600));
        FakePayPal.get().failTransactionReads(true);
        String failed = "{\"id\":\"" + pp + "\",\"billing_info\":{\"last_failed_payment\":{\"time\":\"" + failedAt + "\"}}}";
        post(FakePayPal.get().webhookEvent("WH-46", "BILLING.SUBSCRIPTION.PAYMENT.FAILED", failed), "ok");
        assertThat(subs.byPayPalId(pp).orElseThrow().status()).isEqualTo(SubscriptionStatus.PAST_DUE);
    }

    @Test
    void unknownSubscriptionAndUnknownTypesAre200AndOversizedBodyIs401() {
        assertThat(post(FakePayPal.get().webhookEvent("WH-7", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"I-unknown\"}"), "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf("WH-7")).contains("unknown subscription");
        assertThat(eventStore.isProcessed("WH-7")).isTrue();   // la nota no se pierde al marcar procesado
        assertThat(post(FakePayPal.get().webhookEvent("WH-8", "CHECKOUT.ORDER.APPROVED", "{}"), "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.isProcessed("WH-8")).isTrue();
        assertThat(post("{\"id\":\"WH-9\",\"pad\":\"" + "x".repeat(70_000) + "\"}", "ok").getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void refundMarksThePaymentRefundedWithoutTouchingTheEntitlement() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        post(FakePayPal.get().webhookEvent("WH-10", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}"), "ok");
        post(FakePayPal.get().webhookEvent("WH-11", "PAYMENT.SALE.COMPLETED",
                "{\"id\":\"SALE-R1\",\"billing_agreement_id\":\"" + pp + "\",\"amount\":{\"total\":\"20.00\",\"currency\":\"USD\"},\"create_time\":\"2026-10-14T10:00:00Z\"}"), "ok");
        assertThat(post(FakePayPal.get().webhookEvent("WH-12", "PAYMENT.SALE.REFUNDED", "{\"id\":\"REFUND-1\",\"sale_id\":\"SALE-R1\"}"), "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(payments.bySaleId("SALE-R1").orElseThrow().status()).isEqualTo("REFUNDED");
        assertThat(subs.byPayPalId(pp).orElseThrow().status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    /**
     * Spec §4.1.3: un cobro del plan ejecutado después de pedir la baja se guarda como tardío, se reembolsa entero (clave
     * «late-» + venta), no alarga el periodo ni avisa «pago recibido», y la baja se reintenta en PayPal.
     */
    @Test
    void aPlanChargeAfterTheCancellationRequestIsRefundedAndNeitherExtendsNorNotifies() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        post(FakePayPal.get().webhookEvent("WH-L-" + UUID.randomUUID(), "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}"), "ok");
        SubscriptionStore.Sub active = subs.byPayPalId(pp).orElseThrow();
        assertThat(subs.requestCancel(active.id(), new Cancellation(Instant.now().minusSeconds(60), CancelOrigin.SELF, null, null, null, null, null))).isTrue();
        Instant end = subs.byPayPalId(pp).orElseThrow().currentPeriodEnd();
        String saleId = "SALE-L-" + UUID.randomUUID();
        FakePayPal.get().registerSale(saleId, "20.00");
        String eventId = "WH-L-" + UUID.randomUUID();
        assertThat(post(FakePayPal.get().webhookEvent(eventId, "PAYMENT.SALE.COMPLETED", "{\"id\":\"" + saleId + "\",\"billing_agreement_id\":\"" + pp
                + "\",\"amount\":{\"total\":\"20.00\",\"currency\":\"USD\"},\"create_time\":\"" + Instant.now() + "\"}"), "ok").getResponse().getStatus()).isEqualTo(200);
        PaymentStore.Payment p = payments.bySaleId(saleId).orElseThrow();
        assertThat(p.lateCharge()).isTrue();
        assertThat(p.kind()).isEqualTo("PLATFORM_PLAN");
        assertThat(p.status()).isEqualTo("REFUNDED");
        assertThat(FakePayPal.get().refundIds(saleId)).hasSize(1);
        assertThat(FakePayPal.get().refundRequestIds(saleId)).containsOnly("late-" + saleId);
        assertThat(notices("type = 'billing.payment-received'")).isZero();
        SubscriptionStore.Sub after = subs.byPayPalId(pp).orElseThrow();
        assertThat(after.currentPeriodEnd()).isEqualTo(end);
        assertThat(after.cancellation().pending()).isFalse();   // la baja se reintentó y PayPal la aceptó
        assertThat(FakePayPal.get().subscription(pp).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(eventStore.errorOf(eventId)).contains(PayPalWebhookService.LATE_CHARGE);
        // el webhook del reembolso: sigue REFUNDED, con la nota de que lo absorbe la plataforma
        String refundEvent = "WH-L-" + UUID.randomUUID();
        assertThat(post(FakePayPal.get().webhookEvent(refundEvent, "PAYMENT.SALE.REFUNDED", "{\"id\":\"" + FakePayPal.get().refundIds(saleId).get(0)
                + "\",\"sale_id\":\"" + saleId + "\"}"), "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(payments.bySaleId(saleId).orElseThrow().status()).isEqualTo("REFUNDED");
        assertThat(eventStore.errorOf(refundEvent)).contains(PayPalWebhookService.LATE_CHARGE_ABSORBED);
    }

    /** Un cobro del plan ejecutado antes de pedir la baja sigue el flujo de hoy: pago normal, aviso y sin reembolso. */
    @Test
    void aPlanChargeExecutedBeforeTheCancellationRequestIsAnOrdinaryPayment() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        post(FakePayPal.get().webhookEvent("WH-L-" + UUID.randomUUID(), "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}"), "ok");
        Instant requested = Instant.now();
        subs.requestCancel(subs.byPayPalId(pp).orElseThrow().id(), new Cancellation(requested, CancelOrigin.SELF, null, null, null, null, null));
        String saleId = "SALE-L-" + UUID.randomUUID();
        post(FakePayPal.get().webhookEvent("WH-L-" + UUID.randomUUID(), "PAYMENT.SALE.COMPLETED", "{\"id\":\"" + saleId + "\",\"billing_agreement_id\":\"" + pp
                + "\",\"amount\":{\"total\":\"20.00\",\"currency\":\"USD\"},\"create_time\":\"" + requested.minusSeconds(1) + "\"}"), "ok");
        PaymentStore.Payment p = payments.bySaleId(saleId).orElseThrow();
        assertThat(p.lateCharge()).isFalse();
        assertThat(p.status()).isEqualTo("COMPLETED");
        assertThat(FakePayPal.get().refundRequestIds(saleId)).isEmpty();
        assertThat(notices("type = 'billing.payment-received'")).isEqualTo(1);
    }

    /**
     * La renovación del plan cobrada antes de pedir la baja, cuyo aviso llega con la baja ya confirmada (PayPal responde CANCELLED y no
     * da el próximo cobro): el dinero se conserva, así que el periodo pagado existe. Se alarga un periodo desde su fin, una sola vez.
     */
    @Test
    void aRenewalChargedBeforeTheCancellationExtendsThePeriodEvenWhenTheCancelIsAlreadyConfirmed() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        subscriptions.reconcile(subs.byPayPalId(pp).orElseThrow());   // sin webhook: el límite de 60 por minuto es compartido por la suite
        subscriptions.cancel(t.tenantId(), t.adminUserId(), cloud.aulasvirtuales.lms.billing.CancelReason.NONE);
        SubscriptionStore.Sub cancelled = subs.byPayPalId(pp).orElseThrow();
        assertThat(cancelled.cancellation().pending()).isFalse();
        assertThat(FakePayPal.get().subscription(pp).orElseThrow().status()).isEqualTo("CANCELLED");
        // la renovación se cobró al terminar el periodo, un minuto antes de pedir la baja (el repaso aún no la venció)
        superuser("UPDATE tenant_subscription SET current_period_end = cancel_requested_at - interval '1 minute' WHERE id = '" + cancelled.id() + "'");
        Instant end = subs.byPayPalId(pp).orElseThrow().currentPeriodEnd();
        String saleId = "SALE-K-" + UUID.randomUUID();
        String sale = FakePayPal.get().webhookEvent("WH-K-" + UUID.randomUUID(), "PAYMENT.SALE.COMPLETED", "{\"id\":\"" + saleId + "\",\"billing_agreement_id\":\"" + pp
                + "\",\"amount\":{\"total\":\"25.00\",\"currency\":\"USD\"},\"create_time\":\"" + end + "\"}");
        assertThat(post(sale, "ok").getResponse().getStatus()).isEqualTo(200);
        SubscriptionStore.Sub after = subs.byPayPalId(pp).orElseThrow();
        assertThat(payments.bySaleId(saleId).orElseThrow().lateCharge()).isFalse();
        assertThat(after.currentPeriodEnd()).isEqualTo(end.atOffset(java.time.ZoneOffset.UTC).plusMonths(1).toInstant());
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.cancelAtPeriodEnd()).isTrue();   // la baja sigue pedida: vale para el fin del periodo nuevo
        assertThat(FakePayPal.get().refundRequestIds(saleId)).isEmpty();
    }

    /** Un cobro del plan sin fecha legible con la baja pedida se trata como legítimo (nunca se compara la llegada): pago normal y aviso. */
    @Test
    void anUndatedPlanChargeAfterTheCancellationRequestIsAnOrdinaryPayment() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        post(FakePayPal.get().webhookEvent("WH-L-" + UUID.randomUUID(), "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}"), "ok");
        subs.requestCancel(subs.byPayPalId(pp).orElseThrow().id(), new Cancellation(Instant.now().minusSeconds(60), CancelOrigin.SELF, null, null, null, null, null));
        String saleId = "SALE-L-" + UUID.randomUUID();
        assertThat(post(FakePayPal.get().webhookEvent("WH-L-" + UUID.randomUUID(), "PAYMENT.SALE.COMPLETED", "{\"id\":\"" + saleId + "\",\"billing_agreement_id\":\"" + pp
                + "\",\"amount\":{\"total\":\"20.00\",\"currency\":\"USD\"},\"create_time\":\"ayer\"}"), "ok").getResponse().getStatus()).isEqualTo(200);
        PaymentStore.Payment p = payments.bySaleId(saleId).orElseThrow();
        assertThat(p.lateCharge()).isFalse();
        assertThat(p.status()).isEqualTo("COMPLETED");
        assertThat(FakePayPal.get().refundRequestIds(saleId)).isEmpty();
        assertThat(notices("type = 'billing.payment-received'")).isEqualTo(1);
    }

    @Test
    void failureWhileProcessingGives500LeavesTheEventUnprocessedAndTheRetryProcessesIt() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        String event = FakePayPal.get().webhookEvent("WH-13", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}");
        FakePayPal.get().failSubscriptionReads(true);   // la conciliación no puede leer la suscripción en PayPal
        assertThat(post(event, "ok").getResponse().getStatus()).isEqualTo(500);
        assertThat(eventStore.isProcessed("WH-13")).isFalse();
        assertThat(eventStore.errorOf("WH-13")).isPresent();
        assertThat(subs.byPayPalId(pp).orElseThrow().status()).isEqualTo(SubscriptionStatus.PENDING);
        FakePayPal.get().failSubscriptionReads(false);
        assertThat(post(event, "ok").getResponse().getStatus()).isEqualTo(200);   // el reintento de PayPal lo procesa
        assertThat(eventStore.isProcessed("WH-13")).isTrue();
        assertThat(eventStore.errorOf("WH-13").orElse(null)).isNull();   // el error del intento anterior se limpia
        assertThat(subs.byPayPalId(pp).orElseThrow().status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }
}
