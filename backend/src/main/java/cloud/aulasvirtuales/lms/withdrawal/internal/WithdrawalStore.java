package cloud.aulasvirtuales.lms.withdrawal.internal;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: WithdrawalStore
 *
 * Solicitudes de retiro ({@code withdrawal}) e historial ({@code withdrawal_event}); tablas globales sin RLS. El destino cifrado nunca
 * viaja en {@link Withdrawal}: solo {@link #destinationOf} lo devuelve, para que el portal lo descifre. Las transiciones son
 * condicionadas (devuelven {@code false} si el estado ya no era el esperado) y se llaman bajo {@link #lockTenant}.
 */
@Component
public class WithdrawalStore {

    public record Withdrawal(UUID id, UUID tenantId, UUID requestedBy, WithdrawalStatus status, long grossCents, BigDecimal commissionPct,
                             long commissionCents, long netCents, WithdrawalMethod method, String destinationHint, Instant requestedAt,
                             UUID decidedBy, Instant decidedAt, UUID paidBy, Instant paidAt, String paidReference, String rejectReason,
                             Instant updatedAt) { }

    public record Event(UUID id, UUID withdrawalId, String action, String actorKind, UUID actorId, Instant at, String detail) { }

    public record Counts(int requested, int approved) { }

    private static final String COLS = """
            id, tenant_id, requested_by, status, gross_cents, commission_pct, commission_cents, net_cents, method, destination_hint,
            requested_at, decided_by, decided_at, paid_by, paid_at, paid_reference, reject_reason, updated_at""";
    private final JdbcClient jdbc;

    WithdrawalStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Instant ts(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static OffsetDateTime odt(Instant i) { return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC); }

    static Withdrawal map(ResultSet rs, int n) throws SQLException {
        return new Withdrawal(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("requested_by", UUID.class),
                WithdrawalStatus.valueOf(rs.getString("status")), rs.getLong("gross_cents"), rs.getBigDecimal("commission_pct"),
                rs.getLong("commission_cents"), rs.getLong("net_cents"), WithdrawalMethod.valueOf(rs.getString("method")),
                rs.getString("destination_hint"), ts(rs, "requested_at"), rs.getObject("decided_by", UUID.class), ts(rs, "decided_at"),
                rs.getObject("paid_by", UUID.class), ts(rs, "paid_at"), rs.getString("paid_reference"), rs.getString("reject_reason"),
                ts(rs, "updated_at"));
    }

    /**
     * Function: lockTenant
     *
     * Serializa toda escritura de retiros de la institución hasta el fin de la transacción. Primer y único bloqueo de C.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockTenant(UUID tenantId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('withdrawal:tenant:' || :t, 0))").param("t", tenantId.toString()).query().singleRow();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(Withdrawal w, byte[] destinationEnc) {
        jdbc.sql("""
                INSERT INTO withdrawal (id, tenant_id, requested_by, status, gross_cents, commission_pct, commission_cents, net_cents, method,
                                        destination_enc, destination_hint)
                VALUES (:id, :t, :by, 'REQUESTED', :gross, :pct, :comm, :net, :method, :enc, :hint)""")
                .param("id", w.id()).param("t", w.tenantId()).param("by", w.requestedBy()).param("gross", w.grossCents())
                .param("pct", w.commissionPct()).param("comm", w.commissionCents()).param("net", w.netCents()).param("method", w.method().name())
                .param("enc", destinationEnc).param("hint", w.destinationHint()).update();
    }

    @Transactional(readOnly = true)
    public Optional<Withdrawal> byId(UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM withdrawal WHERE id = :id").param("id", id).query(WithdrawalStore::map).optional();
    }

    @Transactional(readOnly = true)
    public Optional<Withdrawal> openOf(UUID tenantId) {
        return jdbc.sql("SELECT " + COLS + " FROM withdrawal WHERE tenant_id = :t AND status IN ('REQUESTED','APPROVED')")
                .param("t", tenantId).query(WithdrawalStore::map).optional();
    }

    @Transactional(readOnly = true)
    public List<Withdrawal> ofTenant(UUID tenantId, int page, int size) {
        return jdbc.sql("SELECT " + COLS + " FROM withdrawal WHERE tenant_id = :t ORDER BY requested_at DESC, id OFFSET :off LIMIT :size")
                .param("t", tenantId).param("off", (long) page * size).param("size", size).query(WithdrawalStore::map).list();
    }

    /**
     * Function: page
     *
     * Cola del portal: las abiertas de la más antigua a la más nueva (orden de atención); el resto, de la más nueva a la más antigua.
     */
    @Transactional(readOnly = true)
    public List<Withdrawal> page(WithdrawalStatus status, UUID tenantId, int page, int size) {
        String order = status != null && status.open() ? "ASC" : "DESC";
        return jdbc.sql("""
                SELECT %s FROM withdrawal WHERE (:s::text IS NULL OR status = :s) AND (:t::uuid IS NULL OR tenant_id = :t)
                 ORDER BY requested_at %s, id OFFSET :off LIMIT :size""".formatted(COLS, order))
                .param("s", status == null ? null : status.name()).param("t", tenantId).param("off", (long) page * size).param("size", size)
                .query(WithdrawalStore::map).list();
    }

    @Transactional(readOnly = true)
    public Counts counts() {
        return jdbc.sql("SELECT count(*) FILTER (WHERE status = 'REQUESTED') AS r, count(*) FILTER (WHERE status = 'APPROVED') AS a FROM withdrawal")
                .query((rs, n) -> new Counts(rs.getInt("r"), rs.getInt("a"))).single();
    }

    /**
     * Function: requestTimesSince
     *
     * Instantes de las solicitudes de la institución desde {@code since}, de la más antigua a la más nueva (límite por institución, R12).
     */
    @Transactional(readOnly = true)
    public List<Instant> requestTimesSince(UUID tenantId, Instant since) {
        return jdbc.sql("SELECT requested_at FROM withdrawal WHERE tenant_id = :t AND requested_at > :since ORDER BY requested_at ASC")
                .param("t", tenantId).param("since", odt(since)).query((rs, n) -> ts(rs, "requested_at")).list();
    }

    @Transactional(readOnly = true)
    public Optional<byte[]> destinationOf(UUID id) {
        return jdbc.sql("SELECT destination_enc FROM withdrawal WHERE id = :id").param("id", id).query((rs, n) -> rs.getBytes(1)).optional();
    }

    @Transactional(readOnly = true)
    public boolean referenceTaken(String reference) {
        return Boolean.TRUE.equals(jdbc.sql("SELECT EXISTS (SELECT 1 FROM withdrawal WHERE paid_reference = :r)").param("r", reference)
                .query(Boolean.class).single());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean approve(UUID id, UUID actor) {
        return jdbc.sql("""
                UPDATE withdrawal SET status = 'APPROVED', decided_by = :a, decided_at = now(), updated_at = now()
                 WHERE id = :id AND status = 'REQUESTED'""").param("id", id).param("a", actor).update() == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reject(UUID id, UUID actor, String reason) {
        return jdbc.sql("""
                UPDATE withdrawal SET status = 'REJECTED', decided_by = :a, decided_at = now(), reject_reason = :r, updated_at = now()
                 WHERE id = :id AND status IN ('REQUESTED','APPROVED')""").param("id", id).param("a", actor).param("r", reason).update() == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean markPaid(UUID id, UUID actor, String reference) {
        return jdbc.sql("""
                UPDATE withdrawal SET status = 'PAID', paid_by = :a, paid_at = now(), paid_reference = :r, updated_at = now()
                 WHERE id = :id AND status = 'APPROVED'""").param("id", id).param("a", actor).param("r", reference).update() == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean cancel(UUID id) {
        return jdbc.sql("UPDATE withdrawal SET status = 'CANCELLED', updated_at = now() WHERE id = :id AND status = 'REQUESTED'")
                .param("id", id).update() == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void event(UUID withdrawalId, UUID tenantId, String action, String actorKind, UUID actorId, String detail) {
        jdbc.sql("""
                INSERT INTO withdrawal_event (id, withdrawal_id, tenant_id, action, actor_kind, actor_id, detail)
                VALUES (:id, :w, :t, :action, :kind, :actor, :detail)""")
                .param("id", UUID.randomUUID()).param("w", withdrawalId).param("t", tenantId).param("action", action).param("kind", actorKind)
                .param("actor", actorId).param("detail", detail).update();
    }

    @Transactional(readOnly = true)
    public List<Event> events(UUID withdrawalId) {
        return jdbc.sql("SELECT id, withdrawal_id, action, actor_kind, actor_id, at, detail FROM withdrawal_event WHERE withdrawal_id = :w ORDER BY at, id")
                .param("w", withdrawalId)
                .query((rs, n) -> new Event(rs.getObject("id", UUID.class), rs.getObject("withdrawal_id", UUID.class), rs.getString("action"),
                        rs.getString("actor_kind"), rs.getObject("actor_id", UUID.class), ts(rs, "at"), rs.getString("detail"))).list();
    }
}
