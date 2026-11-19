package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.PaidIntent;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Reembolso manual de membresías PagoPlux desde el portal (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.7 y §8): asienta
 * {@code REFUND} con la comisión devuelta por el mismo camino del libro mayor, idempotente por la referencia ({@code manual:<referencia>},
 * única entre pagos), nunca más que lo que queda por reembolsar, marca el pago {@code REFUNDED} al completarse y solo para pagos de
 * membresía de PagoPlux. Auditado con ids e importe.
 */
class ManualRefundTest extends MembershipTestSupport {

    private static final int PRICE = 1500;

    @Autowired MembershipPagoPluxPurpose purpose;
    @Autowired MembershipPayments payments;

    @BeforeEach
    void enablePagoPlux() {
        PagoPluxTestSettings.configure(settings, rootId);
        community();
        offers.upsert(t.tenantId(), true, PRICE, "Club de lectura", null);
    }

    @AfterEach
    void disablePagoPlux() { PagoPluxTestSettings.clear(settings, rootId); }

    // ------------------------------------------------------------------ utilidades

    /** Una referencia única por prueba (el índice de referencias del libro mayor es global). */
    private static String ref() { return "PPX-DEV-" + UUID.randomUUID().toString().substring(0, 18); }

    /** Pago de membresía PagoPlux real: alta pública PENDING liquidada por el consumidor. */
    private UUID pagoPluxPayment(String username) {
        UserAccount u = TenantContext.runAs(t.tenantId(), () -> userAccounts.createPending(new NewUser(username, username + "@x.test", "Socio " + username, "ClaveSocio123", "es")));
        UUID sub = memberRow(u.id(), SubscriptionStatus.PENDING, MemberSource.PAGOPLUX, PRICE);
        String tx = "TX-MR-" + UUID.randomUUID();
        return purpose.fulfill(new PaidIntent(UUID.randomUUID(), t.tenantId(), null, "MEMBERSHIP", sub.toString(), PRICE, tx, "voucher-" + tx, Instant.now()));
    }

    private MvcTestResult refund(UUID paymentId, long amountCents, String reference, String note) {
        return platformPost("/api/platform/payments/" + paymentId + "/manual-refund",
                "{\"amountCents\":" + amountCents + ",\"reference\":\"" + reference + "\",\"note\":\"" + note + "\"}");
    }

    private MvcTestResult refund(UUID paymentId, long amountCents, String reference) { return refund(paymentId, amountCents, reference, "Devuelto por transferencia"); }

    private long sum(UUID paymentId, String kind) {
        return superuserCount("SELECT coalesce(sum(amount_cents), 0) FROM ledger_entry WHERE payment_id = '" + paymentId + "' AND kind = '" + kind + "'");
    }

    private long rows(UUID paymentId, String kind) {
        return superuserCount("SELECT count(*) FROM ledger_entry WHERE payment_id = '" + paymentId + "' AND kind = '" + kind + "'");
    }

    private String status(UUID paymentId) {
        return JdbcClient.create(dataSource).sql("SELECT status FROM billing_payment WHERE id = :id").param("id", paymentId).query(String.class).single();
    }

    private int commission(UUID paymentId) { return payments.charges(paymentId).orElseThrow().commissionCents(); }

    private List<String> audits(UUID paymentId) {
        return JdbcClient.create(dataSource).sql("SELECT detail FROM platform_audit WHERE action = 'billing.payment.manual-refund' AND detail LIKE :f")
                .param("f", "%" + paymentId + "%").query(String.class).list();
    }

    /** {@code comisión × reembolsado / bruto}, mitad hacia arriba (la regla de {@link LedgerService#commissionShare}). */
    private static long share(int commission, long refunded) { return (2L * commission * refunded + PRICE) / (2L * PRICE); }

    // ------------------------------------------------------------------ pruebas

    @Test
    void manualRefundPostsLedgerReversalAndCommissionRefund() {
        UUID p = pagoPluxPayment("mr-full");
        int commission = commission(p);
        assertThat(commission).isPositive();
        String reference = ref();
        String note = "Devuelto por transferencia";

        MvcTestResult r = refund(p, PRICE, reference, note);

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(r, "$.refundedCents")).isEqualTo(PRICE);
        assertThat(TenantApi.<Integer>json(r, "$.remainingCents")).isZero();
        assertThat(sum(p, "REFUND")).isEqualTo(-PRICE);
        assertThat(sum(p, "COMMISSION_REFUND")).isEqualTo(commission);
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry WHERE payment_id = '" + p + "' AND kind = 'REFUND' AND external_ref = 'manual:" + reference + "'"))
                .isEqualTo(1);
        assertThat(status(p)).isEqualTo("REFUNDED");
        // auditado con ids e importe: ni la nota ni la referencia
        assertThat(audits(p)).singleElement().satisfies(d -> assertThat(d).contains("tenant=" + t.tenantId()).contains("amountCents=" + PRICE)
                .doesNotContain(note).doesNotContain(reference));
    }

    @Test
    void manualRefundIsIdempotentByReference() {
        UUID p = pagoPluxPayment("mr-idem");
        String reference = ref();

        assertThat(refund(p, 500, reference).getResponse().getStatus()).isEqualTo(200);
        MvcTestResult again = refund(p, 500, reference);

        assertThat(again.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(again, "$.refundedCents")).isEqualTo(500);
        assertThat(rows(p, "REFUND")).isEqualTo(1);
        assertThat(sum(p, "REFUND")).isEqualTo(-500);
        assertThat(sum(p, "COMMISSION_REFUND")).isEqualTo(share(commission(p), 500));
        assertThat(status(p)).isEqualTo("COMPLETED");
        assertThat(audits(p)).hasSize(1);
    }

    @Test
    void theSameReferenceWithAnotherAmountIsAConflictNotARepetition() {
        UUID p = pagoPluxPayment("mr-ref-amount");
        String reference = ref();
        assertThat(refund(p, 500, reference).getResponse().getStatus()).isEqualTo(200);

        MvcTestResult other = refund(p, 700, reference);

        assertThat(other.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(other, "$.reason")).isEqualTo("REFERENCE_TAKEN");
        assertThat(TenantApi.<String>json(other, "$.field")).isEqualTo("reference");
        assertThat(TenantApi.body(other)).doesNotContain(reference);
        assertThat(rows(p, "REFUND")).isEqualTo(1);
        assertThat(sum(p, "REFUND")).isEqualTo(-500);
        assertThat(audits(p)).hasSize(1);
        // la repetición exacta sigue siendo idempotente
        assertThat(refund(p, 500, reference).getResponse().getStatus()).isEqualTo(200);
        assertThat(rows(p, "REFUND")).isEqualTo(1);
    }

    @Test
    void manualRefundRejectsPayPalPayment() {
        UUID sub = memberRow(UUID.randomUUID(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, PRICE);
        UUID paypal = payment(sub, PRICE);   // venta de PayPal (paypal_sale_id, provider PAYPAL)

        MvcTestResult r = refund(paypal, 500, ref());

        assertThat(r.getResponse().getStatus()).isEqualTo(422);
        assertThat(rows(paypal, "REFUND")).isZero();
        assertThat(status(paypal)).isEqualTo("COMPLETED");
        assertThat(audits(paypal)).isEmpty();
        // un pago desconocido: 404
        assertThat(refund(UUID.randomUUID(), 500, ref()).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void manualRefundCannotExceedTheRemainingAmount() {
        UUID p = pagoPluxPayment("mr-cap");

        assertThat(refund(p, PRICE + 1L, ref()).getResponse().getStatus()).isEqualTo(409);
        assertThat(rows(p, "REFUND")).isZero();
        assertThat(rows(p, "COMMISSION_REFUND")).isZero();

        assertThat(refund(p, 1000, ref()).getResponse().getStatus()).isEqualTo(200);
        MvcTestResult over = refund(p, 501, ref());

        assertThat(over.getResponse().getStatus()).isEqualTo(409);
        assertThat(rows(p, "REFUND")).isEqualTo(1);
        assertThat(sum(p, "REFUND")).isEqualTo(-1000);
        assertThat(status(p)).isEqualTo("COMPLETED");
        // validación de la petición: 422 y nada escrito
        assertThat(refund(p, 0, ref()).getResponse().getStatus()).isEqualTo(422);
        assertThat(refund(p, -5, ref()).getResponse().getStatus()).isEqualTo(422);
        assertThat(refund(p, 100, "").getResponse().getStatus()).isEqualTo(422);
        assertThat(refund(p, 100, "x".repeat(101)).getResponse().getStatus()).isEqualTo(422);
        assertThat(refund(p, 100, ref(), "").getResponse().getStatus()).isEqualTo(422);
        assertThat(refund(p, 100, ref(), "x".repeat(501)).getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost("/api/platform/payments/" + p + "/manual-refund", "{\"reference\":\"" + ref() + "\",\"note\":\"n\"}").getResponse().getStatus())
                .isEqualTo(422);
        assertThat(rows(p, "REFUND")).isEqualTo(1);
    }

    @Test
    void partialThenFinalRefundMarksRefunded() {
        UUID p = pagoPluxPayment("mr-partial");
        int commission = commission(p);

        assertThat(refund(p, 600, ref()).getResponse().getStatus()).isEqualTo(200);
        assertThat(status(p)).isEqualTo("COMPLETED");
        assertThat(sum(p, "COMMISSION_REFUND")).isEqualTo(share(commission, 600));

        MvcTestResult last = refund(p, 900, ref());

        assertThat(last.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(last, "$.remainingCents")).isZero();
        assertThat(sum(p, "REFUND")).isEqualTo(-PRICE);
        assertThat(sum(p, "COMMISSION_REFUND")).isEqualTo(commission);   // exactamente la comisión, sin céntimos perdidos
        assertThat(status(p)).isEqualTo("REFUNDED");
        assertThat(audits(p)).hasSize(2);
    }

    @Test
    void referenceCannotBeReusedForAnotherPayment() {
        UUID first = pagoPluxPayment("mr-ref-a");
        UUID second = pagoPluxPayment("mr-ref-b");
        String reference = ref();
        assertThat(refund(first, 500, reference).getResponse().getStatus()).isEqualTo(200);

        MvcTestResult r = refund(second, 500, reference);

        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(r)).doesNotContain(reference);
        assertThat(rows(second, "REFUND")).isZero();
        assertThat(rows(second, "COMMISSION_REFUND")).isZero();
        assertThat(rows(first, "REFUND")).isEqualTo(1);
        assertThat(audits(second)).isEmpty();
    }

    @Test
    void tenantTokenIsRejected() {
        UUID p = pagoPluxPayment("mr-tenant");

        assertThat(api.post(admin, "/api/platform/payments/" + p + "/manual-refund", "{\"amountCents\":500,\"reference\":\"" + ref() + "\",\"note\":\"n\"}")
                .getResponse().getStatus()).isIn(401, 403);

        assertThat(rows(p, "REFUND")).isZero();
    }
}
