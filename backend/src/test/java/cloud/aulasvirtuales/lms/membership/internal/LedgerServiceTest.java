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
        ledger.recordSale(t.tenantId(), old, 2000, NONE, Instant.now().minus(Duration.ofDays(15)));   // retención por defecto: 14 días
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(2000, 1500));
    }

    @Test
    void holdDaysUpTo180ApplyToTheNextSaleOnly() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1000);
        Instant paidAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        UUID first = payment(sub, 1000);
        ledger.recordSale(t.tenantId(), first, 1000, NONE, paidAt);
        settings.update(rootId, Map.of(SettingKeys.BILLING_HOLD_DAYS, "45"));
        UUID second = payment(sub, 1000);
        ledger.recordSale(t.tenantId(), second, 1000, NONE, paidAt);
        assertThat(store.ofPayment(first)).extracting(LedgerStore.Entry::availableAt).containsOnly(paidAt.plus(Duration.ofDays(14)));
        assertThat(store.ofPayment(second)).extracting(LedgerStore.Entry::availableAt).containsOnly(paidAt.plus(Duration.ofDays(45)));
        settings.update(rootId, Map.of(SettingKeys.BILLING_HOLD_DAYS, "180"));   // el tope del rango
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.BILLING_HOLD_DAYS, "180");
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
        MembershipPayments.PaymentCharges gross = new MembershipPayments.PaymentCharges(1500, 0);
        ledger.recordSale(t.tenantId(), pay, 1500, NONE, Instant.now());
        assertThat(ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 1500, "R-" + pay, gross)).isEqualTo(1500);
        assertThat(ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 1500, "R-" + pay, gross)).isZero();   // webhook repetido
        assertThat(ledger.recordReversal(t.tenantId(), pay, LedgerService.REVERSAL, 1500, "EV-" + pay, gross)).isZero();   // ya no queda nada
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(-1500, 1500));
        assertThatThrownBy(() -> ledger.recordReversal(t.tenantId(), pay, LedgerService.SALE, 1, "X-" + pay, gross)).isInstanceOf(IllegalArgumentException.class);
    }

    // ---------------------------------------------------------------- reembolsos exactos (pago de 1000 con comisión de 100)

    private UUID paid1000() { return payment(memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1000), 1000); }

    private static final MembershipPayments.PaymentCharges CHARGES = new MembershipPayments.PaymentCharges(1000, 100);

    /** Las referencias son únicas por tipo en toda la tabla (la BD de pruebas es compartida): se sufijan con el pago. */
    private static String ref(String prefix, UUID p) { return prefix + "-" + p; }

    private long sum(UUID p, String kind) { return store.sumOfPayment(p, kind); }

    private List<LedgerStore.Entry> entries(UUID p, String kind) { return store.ofPayment(p).stream().filter(e -> e.kind().equals(kind)).toList(); }

    /** Reembolso anterior a esta versión: sin referencia externa. */
    private void insertLegacyRefund(UUID p, long amountCents) {
        superuser("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id) VALUES ('%s', '%s', 'REFUND', %d, now(), '%s')"
                .formatted(UUID.randomUUID(), t.tenantId(), amountCents, p));
    }

    @Test
    void partialRefundsAddUpAndReturnCommissionInProportion() {
        UUID p = paid1000();
        assertThat(ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 400, ref("R-1", p), CHARGES)).isEqualTo(400);
        assertThat(sum(p, LedgerService.COMMISSION_REFUND)).isEqualTo(40);
        assertThat(ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 600, ref("R-2", p), CHARGES)).isEqualTo(600);
        assertThat(sum(p, LedgerService.REFUND)).isEqualTo(-1000);
        assertThat(sum(p, LedgerService.COMMISSION_REFUND)).isEqualTo(100);
        assertThat(entries(p, LedgerService.COMMISSION_REFUND)).extracting(LedgerStore.Entry::externalRef).containsExactlyInAnyOrder(ref("R-1", p), ref("R-2", p));
    }

    @Test
    void refundPlusReversalNeverExceedThePayment() {
        UUID p = paid1000();
        ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 400, ref("R-1", p), CHARGES);
        assertThat(ledger.recordReversal(t.tenantId(), p, LedgerService.REVERSAL, 1000, ref("EV-9", p), CHARGES)).isEqualTo(600);
        assertThat(ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 50, ref("R-3", p), CHARGES)).isZero();
        assertThat(sum(p, LedgerService.REFUND) + sum(p, LedgerService.REVERSAL)).isEqualTo(-1000);
        assertThat(sum(p, LedgerService.COMMISSION_REFUND)).isEqualTo(100);
        assertThat(entries(p, LedgerService.REFUND)).extracting(LedgerStore.Entry::externalRef).containsExactly(ref("R-1", p));
    }

    @Test
    void repeatedReferenceWritesNothing() {
        UUID p = paid1000();
        ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 400, ref("R-1", p), CHARGES);
        assertThat(ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 400, ref("R-1", p), CHARGES)).isZero();
        assertThat(sum(p, LedgerService.REFUND)).isEqualTo(-400);
        assertThat(sum(p, LedgerService.COMMISSION_REFUND)).isEqualTo(40);
        assertThat(ledger.hasReference(LedgerService.REFUND, ref("R-1", p))).isTrue();
        assertThat(ledger.hasReference(LedgerService.REVERSAL, ref("R-1", p))).isFalse();
    }

    @Test
    void legacyRefundWithoutReferenceCountsTowardsTheCap() {   // Review Focus 2
        UUID p = paid1000();
        insertLegacyRefund(p, -700);
        assertThat(ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 500, ref("R-1", p), CHARGES)).isEqualTo(300);
        assertThat(sum(p, LedgerService.COMMISSION_REFUND)).isEqualTo(100);   // sobre el acumulado: el reembolso antiguo no devolvió nada
    }

    @Test
    void commissionIsReturnedOnTheRunningTotalSoAFullRefundReturnsAllOfIt() {
        UUID p = paid1000();
        ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 333, ref("R-1", p), CHARGES);   // 33,3 → 33
        ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 333, ref("R-2", p), CHARGES);   // 66,6 → 67 − 33 = 34
        ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 334, ref("R-3", p), CHARGES);   // 100 − 67 = 33
        assertThat(sum(p, LedgerService.REFUND)).isEqualTo(-1000);
        assertThat(sum(p, LedgerService.COMMISSION_REFUND)).isEqualTo(100);   // redondeando cada parcial serían 99
    }

    @Test
    void aLegacyRefundOf700ThenARefundOf300ReturnsTheWholeCommission() {
        UUID p = paid1000();
        insertLegacyRefund(p, -700);
        assertThat(ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 300, ref("R-1", p), CHARGES)).isEqualTo(300);
        assertThat(entries(p, LedgerService.COMMISSION_REFUND)).extracting(LedgerStore.Entry::amountCents).containsExactly(100L);
    }

    @Test
    void commissionReturnIsRoundedHalfUpAndNeverExceedsTheCommission() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1000);
        UUID p = payment(sub, 1000);
        MembershipPayments.PaymentCharges odd = new MembershipPayments.PaymentCharges(1000, 99);
        ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 5, ref("R-1", p), odd);     // 99 × 5 / 1000 = 0,495 → 0
        ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 15, ref("R-2", p), odd);    // acumulado 20: 1,98 → 2
        assertThat(sum(p, LedgerService.COMMISSION_REFUND)).isEqualTo(2);
        UUID q = payment(sub, 1000);
        ledger.recordReversal(t.tenantId(), q, LedgerService.REFUND, 500, ref("R-1", q), odd);   // 49,5 → 50
        ledger.recordReversal(t.tenantId(), q, LedgerService.REFUND, 500, ref("R-2", q), odd);   // acumulado 99 − 50 = 49
        assertThat(sum(q, LedgerService.COMMISSION_REFUND)).isEqualTo(99);
    }

    @Test
    void reversalEntriesAreAvailableWhateverTheJvmClockSays() {
        UUID p = paid1000();
        ledger.recordReversal(t.tenantId(), p, LedgerService.REFUND, 400, ref("R-1", p), CHARGES);
        assertThat(entries(p, LedgerService.REFUND)).allMatch(e -> e.availableAt().equals(Instant.EPOCH));
        assertThat(entries(p, LedgerService.COMMISSION_REFUND)).allMatch(e -> e.availableAt().equals(Instant.EPOCH));
        UUID adj = ledger.recordAdjustment(t.tenantId(), 10, "ajuste");
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry WHERE id = '" + adj + "' AND available_at = 'epoch'")).isEqualTo(1);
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
        ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 500, "R-" + pay, new MembershipPayments.PaymentCharges(1500, 0));
        List<LedgerStore.MonthTotal> months = ledger.lastMonths(t.tenantId(), 12);
        assertThat(months).hasSize(12);
        assertThat(months.get(11)).isEqualTo(new LedgerStore.MonthTotal(YearMonth.now(ZoneOffset.UTC).toString(), 1500, 500, 0, 0, 1000));
        assertThat(months.get(0).grossCents()).isZero();
        assertThat(months.get(0).month()).isEqualTo(YearMonth.now(ZoneOffset.UTC).minusMonths(11).toString());
    }
}
