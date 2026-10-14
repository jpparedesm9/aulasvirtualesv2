package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class LedgerServiceTest extends MembershipTestSupport {

    @Autowired LedgerService ledger;

    @AfterEach
    void clearHold() { settings.clear(rootId, SettingKeys.BILLING_HOLD_DAYS); }

    @Test
    void aSaleIsRecordedOncePerPaymentAndHeldForTheHoldDays() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID recent = payment(sub, 1500);
        assertThat(ledger.recordSale(t.tenantId(), recent, 1500, Instant.now().minus(Duration.ofDays(2)))).isTrue();
        assertThat(ledger.recordSale(t.tenantId(), recent, 1500, Instant.now().minus(Duration.ofDays(2)))).isFalse();
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 1500));
        UUID old = payment(sub, 2000);
        ledger.recordSale(t.tenantId(), old, 2000, Instant.now().minus(Duration.ofDays(8)));
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(2000, 1500));
    }

    @Test
    void refundsAreNegativeAvailableAtOnceAndMayLeaveTheBalanceNegative() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID pay = payment(sub, 1500);
        ledger.recordSale(t.tenantId(), pay, 1500, Instant.now());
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
        ledger.recordSale(t.tenantId(), payment(sub, 1500), 1500, Instant.now().minusSeconds(1));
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
        ledger.recordSale(t.tenantId(), pay, 1500, Instant.now());
        ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 500);
        List<LedgerStore.MonthTotal> months = ledger.lastMonths(t.tenantId(), 12);
        assertThat(months).hasSize(12);
        assertThat(months.get(11)).isEqualTo(new LedgerStore.MonthTotal(YearMonth.now(ZoneOffset.UTC).toString(), 1500, 500));
        assertThat(months.get(0).grossCents()).isZero();
        assertThat(months.get(0).month()).isEqualTo(YearMonth.now(ZoneOffset.UTC).minusMonths(11).toString());
    }
}
