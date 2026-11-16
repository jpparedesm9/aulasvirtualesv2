package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import cloud.aulasvirtuales.lms.billing.internal.LostRefundRecovery;
import cloud.aulasvirtuales.lms.billing.internal.PaymentStore;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Reembolsos de membresías cuyo webhook no llegó: se recuperan antes de que el cobro sea retirable (y nunca dos veces). */
class LostRefundRecoveryTest extends MembershipTestSupport {

    @Autowired LostRefundRecovery recovery;
    @Autowired PaymentStore payments;
    @Autowired LedgerService ledger;

    private MemberSub member;

    @BeforeEach
    void member() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
        member = activeMember("socio" + UUID.randomUUID().toString().substring(0, 6));
    }

    private String sale() {
        String saleId = "SALE-LR-" + UUID.randomUUID();
        webhook("PAYMENT.SALE.COMPLETED", "{\"id\":\"%s\",\"billing_agreement_id\":\"%s\",\"amount\":{\"total\":\"15.00\"},\"create_time\":\"%s\"}"
                .formatted(saleId, member.paypalSubscriptionId(), Instant.now()));
        assertThat(payments.bySaleId(saleId)).isPresent();
        return saleId;
    }

    private UUID paymentId(String saleId) { return payments.bySaleId(saleId).orElseThrow().id(); }

    @Test
    void aRefundWhoseWebhookWasLostIsDebitedOnceAndTheLateWebhookAddsNothing() {
        String saleId = sale();
        FakePayPal.get().saleState(saleId, "refunded");

        assertThat(recovery.sweep()).isEqualTo(1);

        assertThat(payments.bySaleId(saleId).orElseThrow().status()).isEqualTo("REFUNDED");
        assertThat(ledger.refundedCents(paymentId(saleId))).isEqualTo(1500);
        // el webhook llega tarde, con el id del reembolso de PayPal: no se debita otra vez
        webhook("PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-" + UUID.randomUUID() + "\",\"sale_id\":\"" + saleId + "\",\"amount\":{\"total\":\"15.00\"}}");
        assertThat(ledger.refundedCents(paymentId(saleId))).isEqualTo(1500);
        // ya REFUNDED: la siguiente pasada ni pregunta a PayPal
        long reads = FakePayPal.get().count("GET", "/v1/payments/sale/" + saleId);
        assertThat(recovery.sweep()).isZero();
        assertThat(FakePayPal.get().count("GET", "/v1/payments/sale/" + saleId)).isEqualTo(reads);
    }

    @Test
    void aPartialRefundIsLeftForManualReviewWithoutGuessingTheAmount() {
        String saleId = sale();
        FakePayPal.get().saleState(saleId, "partially_refunded");

        assertThat(recovery.sweep()).isZero();

        assertThat(payments.bySaleId(saleId).orElseThrow().status()).isEqualTo("COMPLETED");
        assertThat(ledger.refundedCents(paymentId(saleId))).isZero();
    }

    @Test
    void aCompletedSaleIsUntouchedAndAnOldOneIsNotAskedAbout() {
        String recent = sale();
        String old = sale();
        superuser("UPDATE billing_payment SET paid_at = now() - interval '40 days' WHERE paypal_sale_id = '" + old + "'");
        FakePayPal.get().saleState(old, "refunded");

        assertThat(recovery.sweep()).isZero();

        assertThat(FakePayPal.get().count("GET", "/v1/payments/sale/" + recent)).isEqualTo(1);
        assertThat(FakePayPal.get().count("GET", "/v1/payments/sale/" + old)).isZero();
        assertThat(payments.bySaleId(old).orElseThrow().status()).isEqualTo("COMPLETED");
    }

    @Test
    void whenPayPalIsDownNothingChangesAndNothingThrows() {
        String saleId = sale();
        FakePayPal.get().saleState(saleId, "refunded");
        FakePayPal.get().failSaleReads(true);

        assertThatCode(() -> assertThat(recovery.sweep()).isZero()).doesNotThrowAnyException();

        assertThat(payments.bySaleId(saleId).orElseThrow().status()).isEqualTo("COMPLETED");
        assertThat(ledger.refundedCents(paymentId(saleId))).isZero();
    }
}
