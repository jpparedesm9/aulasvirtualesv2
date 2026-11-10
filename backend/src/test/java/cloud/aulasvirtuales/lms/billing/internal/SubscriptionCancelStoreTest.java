package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** V45 en las suscripciones de plan: pedir y confirmar la baja, y la lectura de las pendientes de confirmar. */
class SubscriptionCancelStoreTest extends BillingTestSupport {

    @Autowired PaymentStore payments;

    /** Suscripción de PayPal; sin id de PayPal (el esquema lo impide para PAYPAL) es MANUAL. */
    private Sub paypalSub(SubscriptionStatus status, String paypalId) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Sub s = new Sub(UUID.randomUUID(), t.tenantId(), plans.byCode("BASIC").orElseThrow().id(), SubscriptionPeriod.MONTHLY,
                paypalId == null ? SubscriptionSource.MANUAL : SubscriptionSource.PAYPAL, status, paypalId, now, now, now.plusSeconds(86_400), false, null, null, null, null, null, now, now);
        subs.insert(s);
        return s;
    }

    private static Cancellation request(Instant at) {
        return new Cancellation(at, CancelOrigin.SELF, "PRICE", "caro", UUID.randomUUID(), "nota", null);
    }

    @Test
    void requestCancelWritesOnceAndMarksThePeriodEnd() {
        Sub s = paypalSub(SubscriptionStatus.ACTIVE, "I-cancel-" + UUID.randomUUID());
        assertThat(s.cancellation()).isNull();
        Cancellation first = request(Instant.now().truncatedTo(ChronoUnit.MILLIS));
        assertThat(subs.requestCancel(s.id(), first)).isTrue();
        assertThat(subs.requestCancel(s.id(), new Cancellation(Instant.now(), CancelOrigin.ADMIN, null, null, null, null, null))).isFalse();
        Sub read = subs.byId(s.id()).orElseThrow();
        assertThat(read.cancelAtPeriodEnd()).isTrue();
        assertThat(read.cancellation()).isEqualTo(first);
        assertThat(read.cancellation().pending()).isTrue();
    }

    @Test
    void confirmCancelOnlyActsOnAPendingCancellationAndUpdateKeepsTheCancelColumns() {
        Sub s = paypalSub(SubscriptionStatus.ACTIVE, "I-confirm-" + UUID.randomUUID());
        Instant at = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        subs.confirmCancel(s.id(), at);   // sin baja pedida: no hace nada
        assertThat(subs.byId(s.id()).orElseThrow().cancellation()).isNull();
        subs.requestCancel(s.id(), request(at));
        subs.confirmCancel(s.id(), at.plusSeconds(5));
        subs.confirmCancel(s.id(), at.plusSeconds(99));   // ya confirmada: no cambia
        Sub confirmed = subs.byId(s.id()).orElseThrow();
        assertThat(confirmed.cancellation().confirmedAt()).isEqualTo(at.plusSeconds(5));
        assertThat(confirmed.cancellation().pending()).isFalse();
        subs.update(new Sub(s.id(), s.tenantId(), s.planId(), s.period(), s.source(), SubscriptionStatus.PAST_DUE, s.paypalSubscriptionId(), s.effectiveFrom(),
                s.currentPeriodStart(), s.currentPeriodEnd(), true, null, null, null, null, null, s.createdAt(), s.updatedAt(), null));
        Sub after = subs.byId(s.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(after.cancellation()).isEqualTo(confirmed.cancellation());
    }

    @Test
    void pendingCancelsReturnsOnlyOpenPayPalRowsWithAnIdAndAnUnconfirmedRequest() {
        Sub pending = paypalSub(SubscriptionStatus.ACTIVE, "I-pend-" + UUID.randomUUID());
        Sub confirmed = paypalSub(SubscriptionStatus.PAST_DUE, "I-conf-" + UUID.randomUUID());
        Sub terminal = paypalSub(SubscriptionStatus.CANCELLED, "I-term-" + UUID.randomUUID());
        Sub noId = paypalSub(SubscriptionStatus.PENDING, null);
        Sub notAsked = paypalSub(SubscriptionStatus.ACTIVE, "I-none-" + UUID.randomUUID());
        Instant now = Instant.now();
        subs.requestCancel(pending.id(), request(now));
        subs.requestCancel(confirmed.id(), request(now));
        subs.confirmCancel(confirmed.id(), now);
        subs.requestCancel(terminal.id(), request(now));
        subs.requestCancel(noId.id(), request(now));
        List<UUID> ids = subs.pendingCancels(1000).stream().map(Sub::id).toList();
        assertThat(ids).contains(pending.id()).doesNotContain(confirmed.id(), terminal.id(), noId.id(), notAsked.id());
    }

    @Test
    void paymentsRememberWhetherTheyAreLateCharges() {
        Sub s = paypalSub(SubscriptionStatus.ACTIVE, "I-late-" + UUID.randomUUID());
        UUID late = UUID.randomUUID();
        UUID normal = UUID.randomUUID();
        Instant now = Instant.now();
        payments.insertIfAbsent(new PaymentStore.Payment(late, t.tenantId(), s.id(), "PLATFORM_PLAN", 2000, "SALE-LATE-" + late, "COMPLETED", now, null, true));
        payments.insertIfAbsent(new PaymentStore.Payment(normal, t.tenantId(), s.id(), "PLATFORM_PLAN", 2000, "SALE-NORM-" + normal, "COMPLETED", now, null));
        assertThat(payments.byId(late).orElseThrow().lateCharge()).isTrue();
        assertThat(payments.byId(normal).orElseThrow().lateCharge()).isFalse();
    }
}
