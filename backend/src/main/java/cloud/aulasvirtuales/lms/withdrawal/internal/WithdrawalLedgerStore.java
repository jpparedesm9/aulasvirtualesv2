package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: WithdrawalLedgerStore
 *
 * C's entries in B's ledger ({@code ledger_entry}, append-only; R5–R7). All carry {@code withdrawal_id}; the single partial index
 * {@code (withdrawal_id, kind)} prevents reserving or returning twice. The debits and the return count as available since the epoch.
 */
@Component
public class WithdrawalLedgerStore {

    /**
     * Constant: DEBIT_AVAILABLE_AT
     *
     * A debit can never be left «pending»: this way no balance read, whatever its now(), fails to see it.
     */
    static final OffsetDateTime DEBIT_AVAILABLE_AT = OffsetDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC);

    public record Entry(UUID id, String kind, long amountCents, Instant availableAt, String note) { }

    private final JdbcClient jdbc;

    WithdrawalLedgerStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Function: reserve
     *
     * Reserves the gross: WITHDRAWAL for −net and COMMISSION for −commission (each only if it is not zero).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(Withdrawal w) {
        if (w.netCents() > 0) insert(w, "WITHDRAWAL", -w.netCents(), DEBIT_AVAILABLE_AT, "retiro " + w.id());
        if (w.commissionCents() > 0) {
            insert(w, "COMMISSION", -w.commissionCents(), DEBIT_AVAILABLE_AT,
                    "comisión " + w.commissionPct().stripTrailingZeros().toPlainString() + " % del retiro " + w.id());
        }
    }

    /**
     * Function: release
     *
     * Returns the full gross with a positive ADJUSTMENT, available immediately (rejection or cancellation). It uses the same epoch as the
     * debits of {@link #reserve}: the reservation already counted as available, so its reversal is too immediately. With the JVM clock (or
     * a {@code now()} from another transaction) an advanced clock left it «pending» and the retry gave a spurious INSUFFICIENT: B compares
     * {@code available_at <= now()} against the clock and the database's transaction start instant.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(Withdrawal w, String note) {
        insert(w, "ADJUSTMENT", w.grossCents(), DEBIT_AVAILABLE_AT, note + " " + w.id());
    }

    @Transactional(readOnly = true)
    public List<Entry> ofWithdrawal(UUID withdrawalId) {
        return jdbc.sql("SELECT id, kind, amount_cents, available_at, note FROM ledger_entry WHERE withdrawal_id = :w ORDER BY created_at, kind")
                .param("w", withdrawalId)
                .query((rs, n) -> new Entry(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getLong("amount_cents"),
                        WithdrawalStore.ts(rs, "available_at"), rs.getString("note"))).list();
    }

    private void insert(Withdrawal w, String kind, long amount, OffsetDateTime availableAt, String note) {
        jdbc.sql("""
                INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, withdrawal_id, note)
                VALUES (:id, :t, :k, :a, :at, :w, :n)""")
                .param("id", UUID.randomUUID()).param("t", w.tenantId()).param("k", kind).param("a", amount).param("at", availableAt)
                .param("w", w.id()).param("n", note).update();
    }
}
