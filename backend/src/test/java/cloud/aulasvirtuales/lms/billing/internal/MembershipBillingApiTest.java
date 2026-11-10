package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalStatus;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.RecordingPayPalHandler;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class MembershipBillingApiTest extends BillingTestSupport {

    @Autowired PayPalGateway gateway;
    @Autowired BillingTerms terms;
    @Autowired PaymentStore payments;
    @Autowired PayPalEventStore eventStore;
    @Autowired BillingReconciler reconciler;
    @Autowired RecordingPayPalHandler recording;
    @Autowired PayPalWebhookService webhooks;

    @BeforeEach
    void resetRecording() { recording.reset(); }

    @AfterEach
    void restore() {
        settings.clear(rootId, SettingKeys.BILLING_HOLD_DAYS);
        recording.reset();
    }

    private MvcTestResult webhook(String eventId, String type, String resourceJson) {
        return mvc.post().uri("/api/webhooks/paypal").contentType(MediaType.APPLICATION_JSON).content(FakePayPal.get().webhookEvent(eventId, type, resourceJson))
                .header("PAYPAL-TRANSMISSION-ID", "tx-" + UUID.randomUUID()).header("PAYPAL-TRANSMISSION-TIME", "2026-10-14T10:00:00Z")
                .header("PAYPAL-TRANSMISSION-SIG", "ok").header("PAYPAL-CERT-URL", "https://api.sandbox.paypal.com/cert").header("PAYPAL-AUTH-ALGO", "SHA256withRSA")
                .exchange();
    }

    private static String eventId() { return "WH-B-" + UUID.randomUUID(); }

    @Test
    void gatewayCreatesMonthlyPlansAndSubscriptionsAndCancelsOnlyWhatPayPalAllows() {
        assertThat(gateway.configured()).isTrue();
        String plan = gateway.createMonthlyPlan("Aulas Virtuales · Membresía de prueba", 1550);
        assertThat(FakePayPal.get().planPrice(plan)).contains("15.50");
        PayPalGateway.RemoteSubscription s = gateway.createSubscription(plan, "custom-1", "https://x.test/unirse/retorno?sub=1", "https://x.test/unirse");
        assertThat(s.status()).isEqualTo("APPROVAL_PENDING");
        assertThat(s.approveUrl()).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        assertThat(FakePayPal.get().subscription(s.id()).orElseThrow().customId()).isEqualTo("custom-1");
        assertThatThrownBy(() -> gateway.cancelSubscription(s.id(), "prueba"))   // como PayPal: una APPROVAL_PENDING no se cancela (422)
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.PAYPAL_ERROR));
        FakePayPal.get().activate(s.id());
        assertThat(PayPalStatus.of(gateway.getSubscription(s.id()).status())).isEqualTo(PayPalStatus.ACTIVE);
        gateway.cancelSubscription(s.id(), "prueba");
        assertThat(PayPalStatus.of(gateway.getSubscription(s.id()).status()).notCharging()).isTrue();
        assertThat(PayPalStatus.of("ALGO_NUEVO")).isEqualTo(PayPalStatus.UNKNOWN);
        assertThat(PayPalStatus.SUSPENDED.cancellable()).isTrue();
        assertThat(PayPalStatus.APPROVAL_PENDING.cancellable()).isFalse();
    }

    @Test
    void eventsOfUnknownPlatformSubscriptionsAreOfferedToTheHandlersByPayPalId() {
        recording.arm("I-member-1");
        String claimed = eventId();
        assertThat(webhook(claimed, "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"I-member-1\",\"custom_id\":\"" + UUID.randomUUID() + "\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(recording.events()).extracting(PayPalSubscriptionHandler.Event::type).containsExactly("BILLING.SUBSCRIPTION.ACTIVATED");
        assertThat(eventStore.errorOf(claimed)).contains("recorded");
        String nobody = eventId();
        assertThat(webhook(nobody, "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"I-nobody\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf(nobody)).contains(PayPalWebhookService.UNKNOWN_SUBSCRIPTION);
        assertThat(recording.events()).hasSize(1);
    }

    @Test
    void salesOfForeignSubscriptionsReachTheHandlerParsedAndBillingDoesNotRecordThem() {
        recording.arm("I-member-2");
        webhook(eventId(), "PAYMENT.SALE.COMPLETED",
                "{\"id\":\"SALE-M-1\",\"billing_agreement_id\":\"I-member-2\",\"amount\":{\"total\":\"12.34\",\"currency\":\"USD\"},\"create_time\":\"2026-10-14T10:00:00Z\"}");
        PayPalSubscriptionHandler.Event e = recording.events().get(0);
        assertThat(e.subscriptionId()).isEqualTo("I-member-2");
        assertThat(e.sale()).isEqualTo(new PayPalSubscriptionHandler.Sale("SALE-M-1", 1234, Instant.parse("2026-10-14T10:00:00Z"), null));
        assertThat(payments.bySaleId("SALE-M-1")).isEmpty();
        webhook(eventId(), "PAYMENT.SALE.COMPLETED", "{\"id\":\"SALE-M-2\",\"billing_agreement_id\":\"I-member-2\",\"amount\":{\"total\":\"99999999999.00\"}}");
        assertThat(recording.events().get(1).sale()).isNull();   // importe que no cabe en centavos int: venta inválida, el manejador decide
    }

    @Test
    void aRefundOfAMembershipPaymentMarksItRefundedOnceInsideTheHandlersTransaction() {
        UUID member = UUID.randomUUID();
        UUID pay = UUID.randomUUID();
        String sale = "SALE-MR-" + pay;
        superuser("INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source) VALUES ('%s', '%s', '%s', 1500, 'ACTIVE', 'PAYPAL')"
                        .formatted(member, t.tenantId(), t.adminUserId()),
                "INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', 1500, '%s', 'COMPLETED', now())"
                        .formatted(pay, t.tenantId(), member, sale));
        assertThat(platformPost("/api/platform/billing/payments/" + pay + "/refunded", "{}").getResponse().getStatus()).isEqualTo(409);   // R11
        assertThat(webhook(eventId(), "PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-1\",\"sale_id\":\"" + sale + "\",\"amount\":{\"total\":\"5.00\"}}").getResponse().getStatus()).isEqualTo(200);
        assertThat(payments.byId(pay).orElseThrow().status()).isEqualTo("REFUNDED");
        assertThat(recording.reversals()).containsExactly(new PayPalSubscriptionHandler.Reversal(pay, t.tenantId(), "REFUND", 500));
        assertThat(TenantApi.body(api.get(admin, "/api/tenant/billing"))).doesNotContain(pay.toString());
        assertThat(TenantApi.body(platformGet("/api/platform/billing/payments?tenantId=" + t.tenantId()))).doesNotContain(pay.toString());
    }

    @Test
    void aSecondPartialRefundOfTheSameKindIsNotRecordedAndLeavesANoteOnTheEvent() {
        UUID member = UUID.randomUUID();
        UUID pay = UUID.randomUUID();
        String sale = "SALE-MP-" + pay;
        superuser("INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source) VALUES ('%s', '%s', '%s', 1500, 'ACTIVE', 'PAYPAL')"
                        .formatted(member, t.tenantId(), t.adminUserId()),
                "INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', 1500, '%s', 'COMPLETED', now())"
                        .formatted(pay, t.tenantId(), member, sale));
        String first = eventId();
        assertThat(webhook(first, "PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-A\",\"sale_id\":\"" + sale + "\",\"amount\":{\"total\":\"5.00\"}}").getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf(first)).isEmpty();
        assertThat(recording.reversals()).hasSize(1);
        // el manejador real de membresías ya dejó el asiento REFUND en la misma transacción; este INSERT (idempotente) solo garantiza que
        // exista aunque la prueba corriera sin él
        superuser("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id) VALUES ('%s', '%s', 'REFUND', -500, now(), '%s') ON CONFLICT DO NOTHING"
                .formatted(UUID.randomUUID(), t.tenantId(), pay));
        String second = eventId();
        assertThat(webhook(second, "PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-B\",\"sale_id\":\"" + sale + "\",\"amount\":{\"total\":\"3.00\"}}").getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf(second)).contains("reembolso parcial adicional no registrado: ajustar a mano");
        assertThat(eventStore.isProcessed(second)).isTrue();
        assertThat(recording.reversals()).hasSize(1);   // no se ofrece de nuevo
        // una reversión es otro tipo de asiento: sigue entrando
        String reversal = eventId();
        assertThat(webhook(reversal, "PAYMENT.SALE.REVERSED", "{\"id\":\"REV-1\",\"sale_id\":\"" + sale + "\",\"amount\":{\"total\":\"2.00\"}}").getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf(reversal)).isEmpty();
        assertThat(recording.reversals()).extracting(PayPalSubscriptionHandler.Reversal::kind).containsExactly("REFUND", "REVERSAL");
    }

    /** Suscripción de miembro y su cobro de 15.00 en la institución de la prueba; devuelve el id del pago. */
    private UUID membershipPayment(String sale) {
        UUID member = UUID.randomUUID();
        UUID pay = UUID.randomUUID();
        superuser("INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source) VALUES ('%s', '%s', '%s', 1500, 'ACTIVE', 'PAYPAL')"
                        .formatted(member, t.tenantId(), t.adminUserId()),
                "INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', 1500, '%s', 'COMPLETED', now())"
                        .formatted(pay, t.tenantId(), member, sale));
        return pay;
    }

    private long refundEntries(UUID pay) { return superuserCount("SELECT count(*) FROM ledger_entry WHERE payment_id = '" + pay + "' AND kind = 'REFUND'"); }

    @Test
    void theSameRefundRedeliveredWithAnotherEventIdLeavesNoNote() {
        String sale = "SALE-MD-" + UUID.randomUUID();
        UUID pay = membershipPayment(sale);
        String body = "{\"id\":\"REF-D-" + UUID.randomUUID() + "\",\"sale_id\":\"" + sale + "\",\"amount\":{\"total\":\"5.00\"}}";
        String first = eventId();
        String again = eventId();
        assertThat(webhook(first, "PAYMENT.SALE.REFUNDED", body).getResponse().getStatus()).isEqualTo(200);
        assertThat(webhook(again, "PAYMENT.SALE.REFUNDED", body).getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf(first)).isEmpty();
        assertThat(eventStore.errorOf(again)).isEmpty();   // un reenvío no es un segundo reembolso: sin «ajustar a mano»
        assertThat(eventStore.isProcessed(again)).isTrue();
        assertThat(refundEntries(pay)).isEqualTo(1);
        assertThat(recording.reversals()).hasSize(1);
    }

    /**
     * P3: dos reembolsos parciales DISTINTOS del mismo pago a la vez. Con la fila del pago bloqueada desde fuera, ambos quedan esperando;
     * al soltarla, el primero asienta y el segundo (que relee bajo el bloqueo) deja la nota. Sin el bloqueo antes de la comprobación,
     * los dos la pasarían y el segundo se perdería sin nota.
     */
    @Test
    void concurrentPartialRefundsOfTheSamePaymentRecordOneAndNoteTheOther() throws Exception {
        String sale = "SALE-MC-" + UUID.randomUUID();
        UUID pay = membershipPayment(sale);
        List<String> ids = List.of(eventId(), eventId());
        List<String> bodies = List.of(
                FakePayPal.get().webhookEvent(ids.get(0), "PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-C1-" + pay + "\",\"sale_id\":\"" + sale + "\",\"amount\":{\"total\":\"5.00\"}}"),
                FakePayPal.get().webhookEvent(ids.get(1), "PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-C2-" + pay + "\",\"sale_id\":\"" + sale + "\",\"amount\":{\"total\":\"3.00\"}}"));
        Map<String, String> headers = Map.of("PAYPAL-AUTH-ALGO", "SHA256withRSA", "PAYPAL-CERT-URL", "https://api.sandbox.paypal.com/cert",
                "PAYPAL-TRANSMISSION-ID", "tx-" + UUID.randomUUID(), "PAYPAL-TRANSMISSION-SIG", "ok", "PAYPAL-TRANSMISSION-TIME", "2026-10-14T10:00:00Z");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Connection holder = DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"))) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                st.execute("SELECT id FROM billing_payment WHERE id = '" + pay + "' FOR UPDATE");
            }
            List<Future<Integer>> results = List.of(
                    pool.submit(() -> webhooks.handle(headers, bodies.get(0).getBytes(StandardCharsets.UTF_8))),
                    pool.submit(() -> webhooks.handle(headers, bodies.get(1).getBytes(StandardCharsets.UTF_8))));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (superuserCount("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE '%billing_payment%'") < 2) {
                assertThat(System.nanoTime()).as("los dos reembolsos esperan el bloqueo del pago").isLessThan(deadline);
                Thread.onSpinWait();
            }
            holder.rollback();
            for (Future<Integer> f : results) assertThat(f.get(30, TimeUnit.SECONDS)).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(refundEntries(pay)).isEqualTo(1);
        assertThat(ids.stream().filter(id -> eventStore.errorOf(id).filter(PayPalWebhookService.EXTRA_PARTIAL_REFUND::equals).isPresent()).count()).isEqualTo(1);
        assertThat(ids).allMatch(eventStore::isProcessed);
        assertThat(recording.reversals()).hasSize(1);
    }

    @Test
    void theScheduledSweepAlsoRunsTheHandlersSweep() {
        int before = recording.sweeps();
        reconciler.tick();
        assertThat(recording.sweeps()).isEqualTo(before + 1);
    }

    @Test
    void holdDaysDefaultToSevenAndAreEditableFromThePortal() {
        assertThat(terms.holdDays()).isEqualTo(7);
        assertThat(terms.graceDays()).isEqualTo(7);
        assertThat(TenantApi.<Integer>json(platformGet("/api/platform/billing/settings"), "$.holdDays")).isEqualTo(7);
        assertThat(TenantApi.<Integer>json(platformPut("/api/platform/billing/settings", "{\"holdDays\":3}"), "$.holdDays")).isEqualTo(3);
        assertThat(terms.holdDays()).isEqualTo(3);
        assertThat(platformPut("/api/platform/billing/settings", "{\"holdDays\":31}").getResponse().getStatus()).isEqualTo(422);
    }
}
