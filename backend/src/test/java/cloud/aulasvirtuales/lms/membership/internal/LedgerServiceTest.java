package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.SaleCharges;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class LedgerServiceTest extends MembershipTestSupport {

    /** Sin cargos: las pruebas del saldo y la retención comparan con el bruto. */
    private static final SaleCharges NONE = new SaleCharges(0, false, 0, 0);

    @Autowired LedgerService ledger;
    @Autowired LedgerStore store;
    @Autowired MembershipPayments membershipPayments;

    @AfterEach
    void clearHold() { settings.clear(rootId, SettingKeys.BILLING_HOLD_DAYS); }

    @Test
    void aSaleIsRecordedOncePerPaymentAndHeldForTheHoldDays() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID recent = payment(sub, 1500);
        assertThat(ledger.recordSale(t.tenantId(), recent, 1500, NONE, Instant.now().minus(Duration.ofDays(2)))).isTrue();
        assertThat(ledger.recordSale(t.tenantId(), recent, 1500, NONE, Instant.now().minus(Duration.ofDays(2)))).isFalse();
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 1500));
        UUID old = payment(sub, 2000);
        ledger.recordSale(t.tenantId(), old, 2000, NONE, Instant.now().minus(Duration.ofDays(8)));
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(2000, 1500));
    }

    @Test
    void saleWritesThreeEntriesWithTheSameAvailability() {
        settings.update(rootId, Map.of(SettingKeys.BILLING_HOLD_DAYS, "14"));
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1000);
        UUID pay = payment(sub, 1000);
        Instant paidAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        assertThat(ledger.recordSale(t.tenantId(), pay, 1000, new SaleCharges(84, false, 10, 100), paidAt)).isTrue();
        assertThat(store.ofPayment(pay)).extracting(LedgerStore.Entry::kind, LedgerStore.Entry::amountCents, LedgerStore.Entry::availableAt)
                .containsExactlyInAnyOrder(
                        tuple(LedgerService.SALE, 1000L, paidAt.plus(Duration.ofDays(14))),
                        tuple(LedgerService.PROCESSOR_FEE, -84L, paidAt.plus(Duration.ofDays(14))),
                        tuple(LedgerService.SALE_COMMISSION, -100L, paidAt.plus(Duration.ofDays(14))));
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 816));
    }

    @Test
    void repeatedSaleWritesNothing() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1000);
        UUID pay = payment(sub, 1000);
        SaleCharges charges = new SaleCharges(84, false, 10, 100);
        assertThat(ledger.recordSale(t.tenantId(), pay, 1000, charges, Instant.now())).isTrue();
        assertThat(ledger.recordSale(t.tenantId(), pay, 1000, charges, Instant.now())).isFalse();
        assertThat(store.ofPayment(pay)).hasSize(3);
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 816));
    }

    @Test
    void zeroChargesWriteNoEntry() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1000);
        UUID pay = payment(sub, 1000);
        ledger.recordSale(t.tenantId(), pay, 1000, new SaleCharges(84, false, 0, 0), Instant.now());
        assertThat(store.ofPayment(pay)).extracting(LedgerStore.Entry::kind).containsExactlyInAnyOrder(LedgerService.SALE, LedgerService.PROCESSOR_FEE);
    }

    @Test
    void aPaymentFromBeforeNetSalesHasNoCommission() {
        UUID pay = payment(memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1000), 1000);   // sin columnas de cargos
        assertThat(membershipPayments.charges(pay)).contains(new MembershipPayments.PaymentCharges(1000, 0));
        assertThat(membershipPayments.charges(UUID.randomUUID())).isEmpty();
    }

    @Test
    void refundsAreNegativeAvailableAtOnceAndMayLeaveTheBalanceNegative() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID pay = payment(sub, 1500);
        ledger.recordSale(t.tenantId(), pay, 1500, NONE, Instant.now());
        assertThat(ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 1500)).isTrue();
        assertThat(ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 1500)).isFalse();   // webhook repetido
        assertThat(ledger.recordReversal(t.tenantId(), pay, LedgerService.REVERSAL, 1500)).isTrue();   // disputa además del reembolso
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(-3000, 1500));
        assertThatThrownBy(() -> ledger.recordReversal(t.tenantId(), pay, LedgerService.SALE, 1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theHoldComesFromTheSetting() {
        settings.update(rootId, Map.of(SettingKeys.BILLING_HOLD_DAYS, "0"));
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        ledger.recordSale(t.tenantId(), payment(sub, 1500), 1500, NONE, Instant.now().minusSeconds(1));
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(1500, 0));
    }

    @Test
    void amountsAreLongAndTheLedgerIsAppendOnly() {
        ledger.recordAdjustment(t.tenantId(), 2_000_000_000L, "saldo inicial de prueba");
        ledger.recordAdjustment(t.tenantId(), 2_000_000_000L, "saldo inicial de prueba");
        assertThat(ledger.balance(t.tenantId()).availableCents()).isEqualTo(4_000_000_000L);
        assertThatThrownBy(() -> superuser("UPDATE ledger_entry SET amount_cents = 0 WHERE tenant_id = '" + t.tenantId() + "'")).hasStackTraceContaining("solo añadir");
    }

    @Test
    void lastMonthsReturnsTheRequestedMonthsInOrderWithZeros() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID pay = payment(sub, 1500);
        ledger.recordSale(t.tenantId(), pay, 1500, NONE, Instant.now());
        ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 500);
        List<LedgerStore.MonthTotal> months = ledger.lastMonths(t.tenantId(), 12);
        assertThat(months).hasSize(12);
        assertThat(months.get(11)).isEqualTo(new LedgerStore.MonthTotal(YearMonth.now(ZoneOffset.UTC).toString(), 1500, 500));
        assertThat(months.get(0).grossCents()).isZero();
        assertThat(months.get(0).month()).isEqualTo(YearMonth.now(ZoneOffset.UTC).minusMonths(11).toString());
    }
}
