package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class WithdrawalStoreTest extends WithdrawalTestSupport {

    @Autowired PlatformTransactionManager txManager;

    private Withdrawal draft(long gross, long commission) {
        return new Withdrawal(UUID.randomUUID(), t.tenantId(), t.adminUserId(), WithdrawalStatus.REQUESTED, gross, BigDecimal.TEN, commission,
                gross - commission, WithdrawalMethod.PAYPAL, "pa***@x.test", null, null, null, null, null, null, null, null);
    }

    private <R> R inTx(Supplier<R> body) { return new TransactionTemplate(txManager).execute(s -> body.get()); }

    private Withdrawal reserved(long gross, long commission) {
        Withdrawal w = draft(gross, commission);
        inTx(() -> {
            withdrawals.lockTenant(t.tenantId());
            withdrawals.insert(w, new byte[] {9});
            withdrawalLedger.reserve(w);
            withdrawals.event(w.id(), t.tenantId(), "REQUESTED", "TENANT_USER", t.adminUserId(), null);
            return null;
        });
        return w;
    }

    @Test
    void lockTenantRequiresATransaction() {
        assertThatThrownBy(() -> withdrawals.lockTenant(t.tenantId())).isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    @Test
    void transitionsOnlyHappenFromTheExpectedState() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = reserved(10_000, 1_000);
        Withdrawal read = withdrawals.byId(w.id()).orElseThrow();
        assertThat(read.status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(read.commissionPct()).isEqualByComparingTo("10");
        assertThat(read.requestedAt()).isNotNull();
        assertThat(withdrawals.openOf(t.tenantId())).map(Withdrawal::id).contains(w.id());
        assertThat(withdrawals.destinationOf(w.id())).hasValueSatisfying(b -> assertThat(b).containsExactly(9));
        assertThat(inTx(() -> withdrawals.markPaid(w.id(), rootId, "PP-1"))).isFalse();   // REQUESTED → PAID no (R16)
        assertThat(inTx(() -> withdrawals.approve(w.id(), rootId))).isTrue();
        assertThat(inTx(() -> withdrawals.approve(w.id(), rootId))).isFalse();
        assertThat(inTx(() -> withdrawals.cancel(w.id()))).isFalse();                      // una APPROVED no se cancela
        assertThat(inTx(() -> withdrawals.markPaid(w.id(), rootId, "PP-1"))).isTrue();
        Withdrawal paid = withdrawals.byId(w.id()).orElseThrow();
        assertThat(paid.status()).isEqualTo(WithdrawalStatus.PAID);
        assertThat(paid.paidReference()).isEqualTo("PP-1");
        assertThat(paid.paidBy()).isEqualTo(rootId);
        assertThat(paid.decidedBy()).isEqualTo(rootId);
        assertThat(withdrawals.openOf(t.tenantId())).isEmpty();
        assertThat(withdrawals.referenceTaken("PP-1")).isTrue();
        assertThat(withdrawals.referenceTaken("PP-2")).isFalse();
        assertThat(withdrawals.events(w.id())).extracting(WithdrawalStore.Event::action).containsExactly("REQUESTED");
    }

    @Test
    void reservationAndReleaseAreAppendOnlyEntriesOfTheWithdrawal() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = reserved(10_000, 1_000);
        assertThat(withdrawalLedger.ofWithdrawal(w.id())).extracting(WithdrawalLedgerStore.Entry::kind, WithdrawalLedgerStore.Entry::amountCents)
                .containsExactlyInAnyOrder(tuple("WITHDRAWAL", -9_000L), tuple("COMMISSION", -1_000L));
        assertThat(ledgerSum(t.tenantId())).isZero();
        inTx(() -> { withdrawalLedger.release(w, "rechazado"); return null; });
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
        // un segundo ADJUSTMENT del mismo retiro lo impide el único parcial (Review Focus 7)
        assertThatThrownBy(() -> inTx(() -> { withdrawalLedger.release(w, "otra vez"); return null; })).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aZeroCommissionWritesNoCommissionEntry() {
        credit(t.tenantId(), 5_000);
        Withdrawal w = reserved(5_000, 0);
        assertThat(withdrawalLedger.ofWithdrawal(w.id())).extracting(WithdrawalLedgerStore.Entry::kind).containsExactly("WITHDRAWAL");
    }

    @Test
    void debitsCountAsAvailableImmediately() {
        credit(t.tenantId(), 10_000);
        reserved(4_000, 400);
        // una lectura con un instante anterior al commit (el now() de otra transacción que empezó antes) ya ve el débito (Review Focus 8)
        long seenEarlier = jdbc().sql("SELECT coalesce(sum(amount_cents), 0) FROM ledger_entry WHERE tenant_id = :t AND available_at <= now() - interval '10 seconds'")
                .param("t", t.tenantId()).query(Long.class).single();
        assertThat(seenEarlier).isEqualTo(6_000);
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(6_000);
        assertThat(tenantBalance.of(t.tenantId()).pendingCents()).isZero();
    }

    /**
     * Fix round 1: la devolución (rechazo o cancelación) cuenta como disponible en cuanto se escribe, con el reloj que sea. Antes llevaba
     * el reloj de la JVM, y un reloj adelantado respecto al de la base la dejaba «pendiente» (INSUFFICIENT espurio al reintentar).
     * Se comprueba el valor guardado (la época, como los débitos) y que el saldo la ve en la misma transacción y con un now() anterior.
     */
    @Test
    void releaseCountsAsAvailableImmediatelyEvenWithAnEarlierClock() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = reserved(10_000, 1_000);
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isZero();
        long insideTx = inTx(() -> {
            withdrawalLedger.release(w, "cancelado");
            return tenantBalance.of(t.tenantId()).availableCents();
        });
        assertThat(insideTx).isEqualTo(10_000);
        assertThat(withdrawalLedger.ofWithdrawal(w.id())).filteredOn(e -> e.kind().equals("ADJUSTMENT"))
                .singleElement().satisfies(e -> assertThat(e.availableAt()).isEqualTo(Instant.EPOCH));
        long seenEarlier = jdbc().sql("SELECT coalesce(sum(amount_cents), 0) FROM ledger_entry WHERE withdrawal_id = :w AND kind = 'ADJUSTMENT' AND available_at <= now() - interval '1 day'")
                .param("w", w.id()).query(Long.class).single();
        assertThat(seenEarlier).isEqualTo(10_000);
    }

    @Test
    void pageCountsAndRequestTimes() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = reserved(3_000, 300);
        assertThat(withdrawals.page(WithdrawalStatus.REQUESTED, t.tenantId(), 0, 50)).extracting(Withdrawal::id).containsExactly(w.id());
        assertThat(withdrawals.page(WithdrawalStatus.PAID, t.tenantId(), 0, 50)).isEmpty();
        assertThat(withdrawals.page(null, t.tenantId(), 0, 50)).hasSize(1);
        assertThat(withdrawals.ofTenant(t.tenantId(), 0, 20)).hasSize(1);
        assertThat(withdrawals.counts().requested()).isGreaterThanOrEqualTo(1);
        assertThat(withdrawals.requestTimesSince(t.tenantId(), Instant.now().minusSeconds(3600))).hasSize(1);
    }
}
