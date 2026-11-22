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
 * Asientos de C en el libro mayor de B ({@code ledger_entry}, de solo añadir; R5–R7). Todos llevan {@code withdrawal_id}; el único
 * parcial {@code (withdrawal_id, kind)} impide reservar o devolver dos veces. Los débitos y la devolución cuentan como disponibles desde la época.
 */
@Component
public class WithdrawalLedgerStore {

    /**
     * Constant: DEBIT_AVAILABLE_AT
     *
     * Un débito nunca puede quedar «pendiente»: así ninguna lectura del saldo, con el now() que sea, deja de verlo.
     */
    static final OffsetDateTime DEBIT_AVAILABLE_AT = OffsetDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC);

    public record Entry(UUID id, String kind, long amountCents, Instant availableAt, String note) { }

    private final JdbcClient jdbc;

    WithdrawalLedgerStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Function: reserve
     *
     * Reserva el bruto: WITHDRAWAL por −neto y COMMISSION por −comisión (cada uno solo si no es cero).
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
     * Devuelve el bruto completo con un ADJUSTMENT positivo, disponible desde ya (rechazo o cancelación). Usa la misma época que los
     * débitos de {@link #reserve}: la reserva ya se contaba como disponible, así que su reversa lo es de inmediato. Con el reloj de la
     * JVM (o un {@code now()} de otra transacción) un reloj adelantado la dejaba «pendiente» y el reintento daba INSUFFICIENT espurio:
     * B compara {@code available_at <= now()} con el reloj y el instante de inicio de transacción de la base.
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
