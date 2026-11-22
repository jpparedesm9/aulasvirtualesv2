package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: LedgerStore
 *
 * Libro mayor ({@code ledger_entry}, tabla global de solo añadir: no hay UPDATE ni DELETE aquí).
 */
@Component
public class LedgerStore {

    /**
     * Class: Entry
     *
     * {@code externalRef}: referencia en la pasarela (id del reembolso), o nula.
     */
    public record Entry(UUID id, UUID tenantId, String kind, long amountCents, Instant availableAt, UUID paymentId, UUID withdrawalId, String note,
                        String externalRef, Instant createdAt) { }
    /**
     * Class: MonthTotal
     *
     * Totales de un mes, todos en positivo: {@code commissionCents} ya descuenta la comisión devuelta; {@code netCents = bruto − reembolsos − tarifas − comisión}.
     */
    public record MonthTotal(String month, long grossCents, long refundsCents, long feesCents, long commissionCents, long netCents) {
        static MonthTotal empty(String month) { return new MonthTotal(month, 0, 0, 0, 0, 0); }
    }

    private final JdbcClient jdbc;

    LedgerStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Entry map(ResultSet rs, int n) throws SQLException {
        return new Entry(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getString("kind"), rs.getLong("amount_cents"),
                MembershipJdbc.ts(rs, "available_at"), rs.getObject("payment_id", UUID.class), rs.getObject("withdrawal_id", UUID.class),
                rs.getString("note"), rs.getString("external_ref"), MembershipJdbc.ts(rs, "created_at"));
    }

    /**
     * Function: insertIfAbsent
     *
     * {@code true} si se insertó; sin destino de conflicto, para que valga cualquier índice único parcial (venta, cargo y comisión únicos por pago). Se une a la transacción del llamador.
     */
    @Transactional
    public boolean insertIfAbsent(Entry e) {
        return jdbc.sql("""
                INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id, withdrawal_id, note, external_ref)
                VALUES (:id, :t, :kind, :amount, :available, :payment, :withdrawal, :note, :ref) ON CONFLICT DO NOTHING""")
                .param("id", e.id()).param("t", e.tenantId()).param("kind", e.kind()).param("amount", e.amountCents())
                .param("available", MembershipJdbc.odt(e.availableAt())).param("payment", e.paymentId()).param("withdrawal", e.withdrawalId())
                .param("note", e.note()).param("ref", e.externalRef()).update() == 1;
    }

    /**
     * Function: balance
     *
     * Disponible = suma de los asientos con {@code available_at <= now()}; pendiente = el resto. Se calcula con el reloj de la base.
     */
    @Transactional(readOnly = true)
    public LedgerBalance balance(UUID tenantId) {
        return jdbc.sql("""
                SELECT coalesce(sum(amount_cents) FILTER (WHERE available_at <= now()), 0) AS available,
                       coalesce(sum(amount_cents) FILTER (WHERE available_at > now()), 0) AS pending
                  FROM ledger_entry WHERE tenant_id = :t""")
                .param("t", tenantId).query((rs, n) -> new LedgerBalance(rs.getLong("available"), rs.getLong("pending"))).single();
    }

    /**
     * Function: monthly
     *
     * Ventas brutas, devoluciones, tarifas y comisión neta de devoluciones (todo en positivo) por mes UTC desde {@code since}, solo los meses con asientos. El mes es el del PAGO
     * ({@code billing_payment.paid_at}): una venta registrada tarde por un reintento del webhook o el repaso cae en su mes real, y
     * su reembolso se resta en ese mismo mes. Los asientos sin pago (ADJUSTMENT) usan {@code created_at}.
     */
    @Transactional(readOnly = true)
    public List<MonthTotal> monthly(UUID tenantId, Instant since) {
        return jdbc.sql("""
                SELECT to_char(coalesce(p.paid_at, e.created_at) AT TIME ZONE 'UTC', 'YYYY-MM') AS month,
                       coalesce(sum(e.amount_cents) FILTER (WHERE e.kind = 'SALE'), 0) AS gross,
                       coalesce(-sum(e.amount_cents) FILTER (WHERE e.kind IN ('REFUND','REVERSAL')), 0) AS refunds,
                       coalesce(-sum(e.amount_cents) FILTER (WHERE e.kind = 'PROCESSOR_FEE'), 0) AS fees,
                       coalesce(-sum(e.amount_cents) FILTER (WHERE e.kind IN ('SALE_COMMISSION','COMMISSION_REFUND')), 0) AS commission
                  FROM ledger_entry e LEFT JOIN billing_payment p ON p.id = e.payment_id
                 WHERE e.tenant_id = :t AND coalesce(p.paid_at, e.created_at) >= :since GROUP BY 1 ORDER BY 1""")
                .param("t", tenantId).param("since", MembershipJdbc.odt(since))
                .query((rs, n) -> {
                    long gross = rs.getLong("gross"), refunds = rs.getLong("refunds"), fees = rs.getLong("fees"), commission = rs.getLong("commission");
                    return new MonthTotal(rs.getString("month"), gross, refunds, fees, commission, gross - refunds - fees - commission);
                }).list();
    }

    /**
     * Function: sumOfPayment
     *
     * Suma con signo de los asientos del pago de esos tipos (0 si no hay). Se une a la transacción del llamador.
     */
    @Transactional(readOnly = true)
    public long sumOfPayment(UUID paymentId, String... kinds) {
        return jdbc.sql("SELECT coalesce(sum(amount_cents), 0) FROM ledger_entry WHERE payment_id = :p AND kind IN (:kinds)")
                .param("p", paymentId).param("kinds", List.of(kinds)).query(Long.class).single();
    }

    /**
     * Function: hasReference
     *
     * ¿Ya hay un asiento de ese tipo con esa referencia externa?
     */
    @Transactional(readOnly = true)
    public boolean hasReference(String kind, String externalRef) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM ledger_entry WHERE kind = :k AND external_ref = :ref)")
                .param("k", kind).param("ref", externalRef).query(Boolean.class).single();
    }

    /**
     * Class: Referenced
     *
     * Pago e importe (con su signo) de un asiento con referencia externa.
     */
    public record Referenced(UUID paymentId, long amountCents) { }

    /**
     * Function: ofReference
     *
     * El pago y el importe del asiento de ese tipo con esa referencia externa (única por tipo, índice {@code ledger_entry_external_ref}),
     * si existe y tiene pago.
     */
    @Transactional(readOnly = true)
    public Optional<Referenced> ofReference(String kind, String externalRef) {
        return jdbc.sql("SELECT payment_id, amount_cents FROM ledger_entry WHERE kind = :k AND external_ref = :ref AND payment_id IS NOT NULL")
                .param("k", kind).param("ref", externalRef)
                .query((rs, n) -> new Referenced(rs.getObject("payment_id", UUID.class), rs.getLong("amount_cents"))).optional();
    }

    @Transactional(readOnly = true)
    public List<Entry> ofPayment(UUID paymentId) {
        return jdbc.sql("SELECT id, tenant_id, kind, amount_cents, available_at, payment_id, withdrawal_id, note, external_ref, created_at FROM ledger_entry WHERE payment_id = :p ORDER BY created_at")
                .param("p", paymentId).query(LedgerStore::map).list();
    }
}
