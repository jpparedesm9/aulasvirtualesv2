package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PayPalGatewayTest extends BillingTestSupport {

    @Autowired PayPalGateway gateway;

    @Test
    void sameIdempotencyKeyReturnsTheSameRefund() {
        FakePayPal.get().registerSale("SALE-9", "20.00");
        PayPalGateway.RefundResult first = gateway.refundSale("SALE-9", "key-1");
        PayPalGateway.RefundResult again = gateway.refundSale("SALE-9", "key-1");
        assertThat(first.refundId()).startsWith("REF-");
        assertThat(first.amountCents()).isEqualTo(2000);
        assertThat(again).isEqualTo(first);
        assertThat(FakePayPal.get().refundIds("SALE-9")).containsExactly(first.refundId());
    }

    @Test
    void refundFailureCarriesPayPalStatus() {
        FakePayPal.get().failRefund(true);
        assertThatThrownBy(() -> gateway.refundSale("SALE-10", "key-2")).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.PAYPAL_ERROR);
            assertThat(e.properties()).containsEntry("status", 422);
        });
    }

    @Test
    void createSubscriptionWithStartTimeSendsIt() {
        String plan = gateway.createMonthlyPlan("Plan de prueba", 2000);
        Instant start = Instant.now().plusSeconds(15 * 86400).truncatedTo(ChronoUnit.SECONDS);
        PayPalGateway.RemoteSubscription s = gateway.createSubscription(plan, t.tenantId().toString(), start, "https://x.test/r", "https://x.test/c");
        assertThat(FakePayPal.get().subscription(s.id()).orElseThrow().startTime()).isEqualTo(start);
    }
}
