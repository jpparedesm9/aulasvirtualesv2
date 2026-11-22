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
 * Ledger ({@code ledger_entry}, global append-only table: there is no UPDATE or DELETE here).
 */
@Component
public class LedgerStore {

    /**
     * Class: Entry
     *
     * {@code externalRef}: reference at the gateway (refund id), or null.
     */
    public record Entry(UUID id, UUID tenantId, String kind, long amountCents, Instant availableAt, UUID paymentId, UUID withdrawalId, String note,
                        String externalRef, Instant createdAt) { }
    /**
     * Class: MonthTotal
     *
     * Totals of a month, all positive: {@code commissionCents} already discounts the returned commission;
     * {@code netCents = gross − refunds − fees − commission}.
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
     * {@code true} if it was inserted; without a conflict target, so that any partial unique index applies (sale, charge and commission
     * unique per payment). It joins the caller's transaction.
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
     * Available = sum of the entries with {@code available_at <= now()}; pending = the rest. It is computed with the database clock.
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
     * Gross sales, returns, fees and commission net of returns (all positive) per UTC month since {@code since}, only the months with
     * entries. The month is that of the PAYMENT ({@code billing_payment.paid_at}): a sale recorded late by a webhook retry or the sweep
     * falls in its real month, and its refund is subtracted in that same month. Entries without a payment (ADJUSTMENT) use
     * {@code created_at}.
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
     * Signed sum of the payment's entries of those types (0 if there are none). It joins the caller's transaction.
     */
    @Transactional(readOnly = true)
    public long sumOfPayment(UUID paymentId, String... kinds) {
        return jdbc.sql("SELECT coalesce(sum(amount_cents), 0) FROM ledger_entry WHERE payment_id = :p AND kind IN (:kinds)")
                .param("p", paymentId).param("kinds", List.of(kinds)).query(Long.class).single();
    }

    /**
     * Function: hasReference
     *
     * Is there already an entry of that type with that external reference?
     */
    @Transactional(readOnly = true)
    public boolean hasReference(String kind, String externalRef) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM ledger_entry WHERE kind = :k AND external_ref = :ref)")
                .param("k", kind).param("ref", externalRef).query(Boolean.class).single();
    }

    /**
     * Class: Referenced
     *
     * Payment and amount (with its sign) of an entry with an external reference.
     */
    public record Referenced(UUID paymentId, long amountCents) { }

    /**
     * Function: ofReference
     *
     * The payment and the amount of the entry of that type with that external reference (unique per type, index
     * {@code ledger_entry_external_ref}), if it exists and has a payment.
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
