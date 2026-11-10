package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.PayPalWebhookService;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberCancellationService.RefundOutcome;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * La institución cancela el cobro de un miembro y puede reembolsar el último pago (spec §4.4). Las ventas y los webhooks de reembolso
 * entran por los puntos de entrada de los servicios (no por HTTP): el filtro de límite del webhook admite 60 por minuto.
 *
 * <p>Venta de 1500: tarifa estimada 111, comisión 150 (10 %), neto 1239 retenido. Reembolsarla debita 1500 y devuelve los 150 de la
 * comisión: el saldo baja exactamente 1350 (la tarifa no se recupera).
 */
class MemberCancellationServiceTest extends MembershipTestSupport {

    private static final int DEBIT = 1350;

    @Autowired MemberCancellationService cancellation;
    @Autowired MembershipPayments payments;
    @Autowired LedgerService ledger;
    @Autowired Memberships memberships;
    @Autowired PayPalGateway paypal;
    @Autowired PayPalWebhookService webhookService;

    @BeforeEach
    void openPaidOffer() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
    }

    private MemberSub reload(MemberSub s) { return memberSubs.byId(s.id()).orElseThrow(); }

    /** Venta de 15.00 de la suscripción, registrada como la registra el webhook; devuelve su pago. */
    private MembershipPayments.LastSale sold(MemberSub s) {
        String saleId = "SALE-AC-" + UUID.randomUUID();
        FakePayPal.get().registerSale(saleId, "15.00");
        lifecycle.recordSale(s, new PayPalSubscriptionHandler.Sale(saleId, 1500, Instant.now(), null));
        return payments.lastSale(s.id()).orElseThrow();
    }

    /** Saldo suficiente para reembolsar (un ajuste disponible ya). */
    private void funds() { ledger.recordAdjustment(t.tenantId(), 10_000, "saldo de prueba"); }

    private long total() {
        LedgerBalance b = ledger.balance(t.tenantId());
        return b.availableCents() + b.pendingCents();
    }

    private long entries(UUID paymentId, String kind) {
        return superuserCount("SELECT count(*) FROM ledger_entry WHERE payment_id = '" + paymentId + "' AND kind = '" + kind + "'");
    }

    private long sum(UUID paymentId, String kind) {
        return superuserCount("SELECT coalesce(sum(amount_cents), 0) FROM ledger_entry WHERE payment_id = '" + paymentId + "' AND kind = '" + kind + "'");
    }

    private String paymentStatus(UUID paymentId) {
        return superuserCount("SELECT CASE status WHEN 'REFUNDED' THEN 1 ELSE 0 END FROM billing_payment WHERE id = '" + paymentId + "'") == 1 ? "REFUNDED" : "COMPLETED";
    }

    private long audits(MemberSub s, String refund) {
        return superuserCount("SELECT count(*) FROM platform_audit WHERE action = 'membership.subscription.cancel' AND actor = '" + t.adminUserId()
                + "' AND detail LIKE '%subscription=" + s.id() + "%' AND detail LIKE '%refund=" + refund + "%'");
    }

    /** PAYMENT.SALE.REFUNDED de PayPal por el servicio del webhook (firma "ok" de FakePayPal). */
    private int refundWebhook(String saleId, String refundId) {
        String body = FakePayPal.get().webhookEvent("WH-AC-" + UUID.randomUUID(), "PAYMENT.SALE.REFUNDED",
                "{\"id\":\"" + refundId + "\",\"sale_id\":\"" + saleId + "\",\"state\":\"completed\",\"amount\":{\"total\":\"15.00\",\"currency\":\"USD\"}}");
        Map<String, String> headers = Map.of("PAYPAL-AUTH-ALGO", "SHA256withRSA", "PAYPAL-CERT-URL", "https://api.sandbox.paypal.com/cert",
                "PAYPAL-TRANSMISSION-ID", "tx-" + UUID.randomUUID(), "PAYPAL-TRANSMISSION-SIG", "ok", "PAYPAL-TRANSMISSION-TIME", "2026-10-14T10:00:00Z");
        return webhookService.handle(headers, body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void cancellingWithoutRefundRecordsTheAdminTheNoteAndKeepsAccessUntilThePeriodEnd() {
        MemberSub s = activeMember("socioac1");
        sold(s);

        MemberCancellationService.Result r = cancellation.cancel(t.tenantId(), s.userId(), false, "  Me lo pidió por correo  ", t.adminUserId());

        assertThat(r.refund()).isEqualTo(RefundOutcome.NONE);
        MemberSub after = reload(s);
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.cancelAtPeriodEnd()).isTrue();
        assertThat(after.cancellation().origin()).isEqualTo(CancelOrigin.ADMIN);
        assertThat(after.cancellation().actor()).isEqualTo(t.adminUserId());
        assertThat(after.cancellation().note()).isEqualTo("Me lo pidió por correo");
        assertThat(after.cancellation().reasonCode()).isNull();
        assertThat(after.cancellation().pending()).isFalse();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
        assertThat(notices("membership.cancelled-by-admin")).isEqualTo(1);
        assertThat(notices("membership.cancelled")).isZero();
        assertThat(audits(s, "NONE")).isEqualTo(1);
    }

    @Test
    void refundingTheLastPaymentDebitsExactlyTheGrossMinusTheCommissionAndEndsAccessAtOnce() {
        MemberSub s = activeMember("socioac2");
        MembershipPayments.LastSale sale = sold(s);
        funds();
        long before = total();

        MemberCancellationService.Result r = cancellation.cancel(t.tenantId(), s.userId(), true, null, t.adminUserId());

        assertThat(r.refund()).isEqualTo(RefundOutcome.DONE);
        assertThat(FakePayPal.get().refundIds(sale.paypalSaleId())).hasSize(1);
        assertThat(FakePayPal.get().refundRequestIds(sale.paypalSaleId())).containsExactly("admin-" + sale.paymentId());
        assertThat(total()).isEqualTo(before - DEBIT);
        assertThat(sum(sale.paymentId(), LedgerService.REFUND)).isEqualTo(-1500);
        assertThat(sum(sale.paymentId(), LedgerService.COMMISSION_REFUND)).isEqualTo(150);
        assertThat(paymentStatus(sale.paymentId())).isEqualTo("REFUNDED");
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isFalse();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(reload(s).cancellation().origin()).isEqualTo(CancelOrigin.ADMIN);
        assertThat(notices("membership.cancelled-by-admin")).isEqualTo(1);
        assertThat(notices("membership.expired")).isZero();
        assertThat(notices("membership.member-left")).isZero();
        assertThat(audits(s, "DONE")).isEqualTo(1);
    }

    /** Review Focus 4: la respuesta de PayPal se asienta primero y después llega su webhook con el mismo reembolso. */
    @Test
    void theRefundWebhookAfterThePostingAddsNothing() {
        MemberSub s = activeMember("socioac3");
        MembershipPayments.LastSale sale = sold(s);
        funds();
        long before = total();
        assertThat(cancellation.cancel(t.tenantId(), s.userId(), true, null, t.adminUserId()).refund()).isEqualTo(RefundOutcome.DONE);
        String refundId = FakePayPal.get().refundIds(sale.paypalSaleId()).getFirst();

        assertThat(refundWebhook(sale.paypalSaleId(), refundId)).isEqualTo(200);

        assertThat(entries(sale.paymentId(), LedgerService.REFUND)).isEqualTo(1);
        assertThat(entries(sale.paymentId(), LedgerService.COMMISSION_REFUND)).isEqualTo(1);
        assertThat(paymentStatus(sale.paymentId())).isEqualTo("REFUNDED");
        assertThat(total()).isEqualTo(before - DEBIT);
    }

    /** Review Focus 4, al revés: el webhook del reembolso llega antes de que se asiente la respuesta de PayPal. */
    @Test
    void theRefundWebhookBeforeThePostingLeavesTheSameState() {
        MemberSub s = activeMember("socioac4");
        MembershipPayments.LastSale sale = sold(s);
        funds();
        long before = total();
        PayPalGateway.RefundResult refund = paypal.refundSale(sale.paypalSaleId(), "admin-" + sale.paymentId());

        assertThat(refundWebhook(sale.paypalSaleId(), refund.refundId())).isEqualTo(200);
        cancellation.settleRefund(reload(s), sale, refund, () -> { });

        assertThat(entries(sale.paymentId(), LedgerService.REFUND)).isEqualTo(1);
        assertThat(entries(sale.paymentId(), LedgerService.COMMISSION_REFUND)).isEqualTo(1);
        assertThat(paymentStatus(sale.paymentId())).isEqualTo("REFUNDED");
        assertThat(total()).isEqualTo(before - DEBIT);
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    @Test
    void aRefundPayPalRefusesStillCancelsAndKeepsTheBalanceAndAccess() {
        MemberSub s = activeMember("socioac5");
        MembershipPayments.LastSale sale = sold(s);
        funds();
        long before = total();
        FakePayPal.get().refuseRefund(sale.paypalSaleId());

        MemberCancellationService.Result r = cancellation.cancel(t.tenantId(), s.userId(), true, "pidió la devolución", t.adminUserId());

        assertThat(r.refund()).isEqualTo(RefundOutcome.FAILED);
        assertThat(total()).isEqualTo(before);
        assertThat(entries(sale.paymentId(), LedgerService.REFUND)).isZero();
        assertThat(paymentStatus(sale.paymentId())).isEqualTo("COMPLETED");
        MemberSub after = reload(s);
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.cancellation().origin()).isEqualTo(CancelOrigin.ADMIN);
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
        assertThat(notices("membership.cancelled-by-admin")).isEqualTo(1);
        assertThat(audits(s, "FAILED")).isEqualTo(1);
    }

    @Test
    void aMemberWhoAlreadyCancelledAndKeepsAccessCanBeRefundedAndLosesAccess() {
        MemberSub s = activeMember("socioac6");
        MembershipPayments.LastSale sale = sold(s);
        funds();
        lifecycle.cancelByMember(t.tenantId(), s.userId(), CancelReason.member("PRICE", null));
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
        long before = total();

        MemberCancellationService.Result r = cancellation.cancel(t.tenantId(), s.userId(), true, null, t.adminUserId());

        assertThat(r.refund()).isEqualTo(RefundOutcome.DONE);
        assertThat(total()).isEqualTo(before - DEBIT);
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isFalse();
        assertThat(reload(s).cancellation().origin()).isEqualTo(CancelOrigin.SELF);   // la baja del miembro se conserva
        assertThat(entries(sale.paymentId(), LedgerService.REFUND)).isEqualTo(1);
    }

    /** PayPal no confirma la baja y el reembolso cierra la fila: el tic rápido sigue reintentando la baja de una fila ya vencida. */
    @Test
    void aPendingCancellationOfARefundedMemberIsStillRetried() {
        MemberSub s = activeMember("socioac7");
        sold(s);
        funds();
        FakePayPal.get().failCancellation(true);

        assertThat(cancellation.cancel(t.tenantId(), s.userId(), true, null, t.adminUserId()).refund()).isEqualTo(RefundOutcome.DONE);
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(reload(s).cancellation().pending()).isTrue();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("ACTIVE");

        FakePayPal.get().failCancellation(false);
        lifecycle.retryPendingCancels();

        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(reload(s).cancellation().pending()).isFalse();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    /**
     * Fix 1 (a): el asiento falla después de que PayPal reembolsara (un disparador hace fallar el REFUND de ese pago). El acceso termina
     * igual, la respuesta es DONE, la auditoría queda, y el webhook posterior asienta el reembolso una sola vez.
     */
    @Test
    void aPostingFailureAfterPayPalRefundedStillEndsAccessAndTheWebhookPostsTheLedger() {
        MemberSub s = activeMember("socioac8");
        MembershipPayments.LastSale sale = sold(s);
        funds();
        long before = total();
        String fn = "fail_refund_" + sale.paymentId().toString().replace("-", "");
        superuser("CREATE FUNCTION " + fn + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'asiento caído'; END $$",
                "CREATE TRIGGER " + fn + " BEFORE INSERT ON ledger_entry FOR EACH ROW WHEN (NEW.payment_id = '" + sale.paymentId() + "' AND NEW.kind = 'REFUND') EXECUTE FUNCTION " + fn + "()");
        MemberCancellationService.Result r;
        try {
            r = cancellation.cancel(t.tenantId(), s.userId(), true, null, t.adminUserId());
        } finally {
            superuser("DROP TRIGGER " + fn + " ON ledger_entry", "DROP FUNCTION " + fn + "()");
        }

        assertThat(r.refund()).isEqualTo(RefundOutcome.DONE);
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isFalse();
        assertThat(entries(sale.paymentId(), LedgerService.REFUND)).isZero();
        assertThat(audits(s, "DONE")).isEqualTo(1);
        assertThat(notices("membership.cancelled-by-admin")).isEqualTo(1);

        assertThat(refundWebhook(sale.paypalSaleId(), FakePayPal.get().refundIds(sale.paypalSaleId()).getFirst())).isEqualTo(200);

        assertThat(entries(sale.paymentId(), LedgerService.REFUND)).isEqualTo(1);
        assertThat(entries(sale.paymentId(), LedgerService.COMMISSION_REFUND)).isEqualTo(1);
        assertThat(paymentStatus(sale.paymentId())).isEqualTo("REFUNDED");
        assertThat(total()).isEqualTo(before - DEBIT);
    }

    /**
     * Fix 1 (b): una petición anterior reembolsó en PayPal con la clave de este endpoint pero no llegó a cerrar el acceso, y el webhook
     * ya asentó el reembolso. Repetir el POST termina el trabajo (mismo reembolso de PayPal, sin otro asiento) en vez de dar 409.
     */
    @Test
    void retryingAfterTheWebhookPostedOurRefundEndsAccessInsteadOfRefusing() {
        MemberSub s = activeMember("socioac9");
        MembershipPayments.LastSale sale = sold(s);
        funds();
        long before = total();
        PayPalGateway.RefundResult ours = paypal.refundSale(sale.paypalSaleId(), "admin-" + sale.paymentId());
        assertThat(refundWebhook(sale.paypalSaleId(), ours.refundId())).isEqualTo(200);
        assertThat(cancellation.preview(t.tenantId(), s.userId()).refundBlocked()).isEqualTo(MemberCancellationService.RefundBlock.ALREADY_REFUNDED);

        MemberCancellationService.Result r = cancellation.cancel(t.tenantId(), s.userId(), true, null, t.adminUserId());

        assertThat(r.refund()).isEqualTo(RefundOutcome.DONE);
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(reload(s).cancellation().origin()).isEqualTo(CancelOrigin.ADMIN);
        assertThat(FakePayPal.get().refundIds(sale.paypalSaleId())).containsExactly(ours.refundId());
        assertThat(entries(sale.paymentId(), LedgerService.REFUND)).isEqualTo(1);
        assertThat(entries(sale.paymentId(), LedgerService.COMMISSION_REFUND)).isEqualTo(1);
        assertThat(paymentStatus(sale.paymentId())).isEqualTo("REFUNDED");
        assertThat(total()).isEqualTo(before - DEBIT);
    }

    /** Fix 1 (c): un reembolso hecho a mano en PayPal (otro id, otra clave) sigue bloqueando con ALREADY_REFUNDED y no cancela nada. */
    @Test
    void aRefundMadeByHandInPayPalStillBlocks() {
        MemberSub s = activeMember("socioac10");
        MembershipPayments.LastSale sale = sold(s);
        funds();
        PayPalGateway.RefundResult manual = paypal.refundSale(sale.paypalSaleId(), "manual-" + UUID.randomUUID());
        assertThat(refundWebhook(sale.paypalSaleId(), manual.refundId())).isEqualTo(200);

        assertThatThrownBy(() -> cancellation.cancel(t.tenantId(), s.userId(), true, null, t.adminUserId()))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.MEMBERSHIP_REFUND_NOT_ALLOWED);
                    assertThat(e.properties().get("reason")).isEqualTo("ALREADY_REFUNDED");
                });
        assertThat(reload(s).cancellation()).isNull();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(FakePayPal.get().refundIds(sale.paypalSaleId())).containsExactly(manual.refundId());
    }
}
