package cloud.aulasvirtuales.lms.pagoplux.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: PaymentIntentStore
 *
 * Payment orders ({@code payment_intent}, global table without RLS; spec §4.2 and §4.5). The state transitions that the settlement decides
 * outside any transaction ({@link #startSettling}, {@link #markPaid}, {@link #markReview}) are their own short transaction
 * ({@code REQUIRES_NEW}, like {@code PayPalEventStore}): they stay firm even if the caller's transaction is rolled back afterwards, e.g.
 * with the 409 that follows a repeated claim. The rest writes with {@code REQUIRED}.
 */
@Component
public class PaymentIntentStore {

    /**
     * Class: Intent
     *
     * A {@code payment_intent} row. {@code status} is one of {@code PENDING}, {@code CLAIMED}, {@code SETTLING}, {@code PAID},
     * {@code EXPIRED} or {@code REVIEW}; {@code payerIdHash} is the identification's HMAC (never the number); {@code paymentRef} is the
     * {@code billing_payment.id} once paid.
     */
    public record Intent(UUID id, UUID tenantId, UUID payerUserId, String purpose, String purposeRef, int amountCents, int base0Cents, int base12Cents,
                         String description, String payerIdHash, String status, String transactionId, UUID paymentRef, Instant expiresAt, Instant claimedAt,
                         Instant paidAt, Instant createdAt, Instant updatedAt, String note) { }

    /**
     * Enum: ClaimResult
     *
     * Result of claiming an {@code id_transaccion} for an order.
     */
    public enum ClaimResult {
        /** The order moved to {@code CLAIMED} with that transaction. */
        CLAIMED,
        /** The order already had that same transaction (repeated claim, or the notice had already assigned it): nothing is touched. */
        SAME_CLAIM,
        /** The transaction belongs to another order (spec §4.5: the service leaves this order in {@code REVIEW} and answers 409). */
        TRANSACTION_TAKEN,
        /** The order does not exist, or its state or its transaction do not admit the claim. */
        NOT_CLAIMABLE
    }

    private static final String COLS = "id, tenant_id, payer_user_id, purpose, purpose_ref, amount_cents, base0_cents, base12_cents, description, payer_id_hash,"
            + " status, transaction_id, payment_ref, expires_at, claimed_at, paid_at, created_at, updated_at, note";
    /**
     * Constant: MATCH_WINDOW
     *
     * How much earlier than the payment the order matched without a claim could have been created (spec §4.5).
     */
    private static final Duration MATCH_WINDOW = Duration.ofHours(24);
    /**
     * Orders a notice can be matched with (spec §4.5): open (the states that {@link #assignTransaction} accepts), without a transaction or
     * with the notice's own, of the same amount, created before the payment and no more than {@link #MATCH_WINDOW} before. A single
     * definition for the automatic match ({@link #candidates}, which also requires the identification) and for the inbox
     * ({@link #inboxCandidates}).
     */
    private static final String LINKABLE = """
            status IN ('PENDING','CLAIMED','EXPIRED','REVIEW') AND (transaction_id IS NULL OR transaction_id = :tx)
               AND amount_cents = :amount AND created_at <= :paid AND created_at >= :from""";

    private final JdbcClient jdbc;

    PaymentIntentStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Instant ts(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static OffsetDateTime odt(Instant i) { return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC); }

    static Intent map(ResultSet rs, int n) throws SQLException {
        return new Intent(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("payer_user_id", UUID.class), rs.getString("purpose"),
                rs.getString("purpose_ref"), rs.getInt("amount_cents"), rs.getInt("base0_cents"), rs.getInt("base12_cents"), rs.getString("description"),
                rs.getString("payer_id_hash"), rs.getString("status"), rs.getString("transaction_id"), rs.getObject("payment_ref", UUID.class), ts(rs, "expires_at"),
                ts(rs, "claimed_at"), ts(rs, "paid_at"), ts(rs, "created_at"), ts(rs, "updated_at"), rs.getString("note"));
    }

    /**
     * Function: insert
     *
     * Creates the order with the state and dates the record carries; without {@code createdAt}/{@code updatedAt} the table's defaults
     * apply.
     *
     * Parameters:
     *
     *    i - The order to store.
     */
    @Transactional
    public void insert(Intent i) {
        jdbc.sql("""
                INSERT INTO payment_intent (id, tenant_id, payer_user_id, purpose, purpose_ref, amount_cents, base0_cents, base12_cents, description,
                                            payer_id_hash, status, transaction_id, payment_ref, expires_at, claimed_at, paid_at, created_at, updated_at, note)
                VALUES (:id, :tenant, :payer, :purpose, :ref, :amount, :base0, :base12, :description, :hash, :status, CAST(:tx AS text), :payment, :expires, :claimed,
                        :paid, COALESCE(CAST(:created AS timestamptz), now()), COALESCE(CAST(:updated AS timestamptz), now()), CAST(:note AS text))""")
                .param("id", i.id()).param("tenant", i.tenantId()).param("payer", i.payerUserId()).param("purpose", i.purpose()).param("ref", i.purposeRef())
                .param("amount", i.amountCents()).param("base0", i.base0Cents()).param("base12", i.base12Cents()).param("description", i.description())
                .param("hash", i.payerIdHash()).param("status", i.status()).param("tx", i.transactionId()).param("payment", i.paymentRef())
                .param("expires", odt(i.expiresAt())).param("claimed", odt(i.claimedAt())).param("paid", odt(i.paidAt())).param("created", odt(i.createdAt()))
                .param("updated", odt(i.updatedAt())).param("note", i.note()).update();
    }

    @Transactional(readOnly = true)
    public Optional<Intent> byId(UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM payment_intent WHERE id = :id").param("id", id).query(PaymentIntentStore::map).optional();
    }

    @Transactional(readOnly = true)
    public Optional<Intent> byTransactionId(String transactionId) {
        return jdbc.sql("SELECT " + COLS + " FROM payment_intent WHERE transaction_id = :tx").param("tx", transactionId).query(PaymentIntentStore::map).optional();
    }

    /**
     * Function: claim
     *
     * Claims the {@code id_transaccion} for the order (spec §4.5): assigns it if the order is still {@code PENDING} or {@code EXPIRED} and
     * does not yet have a transaction. An {@code id_transaccion} belongs to a single order: if it is already another's,
     * {@code TRANSACTION_TAKEN}; if it is this same order's (in any state, even already paid), {@code SAME_CLAIM}. Claims of the same
     * transaction are serialized with a database advisory lock, so the loser of a race receives {@code TRANSACTION_TAKEN} and not a
     * unique-index failure. A null or blank transaction is a caller error ({@link IllegalArgumentException}; the service answers 422
     * earlier).
     *
     * Parameters:
     *
     *    id            - Order that claims.
     *    transactionId - PagoPlux {@code id_transaccion}.
     *
     * Returns:
     *
     *    {@code CLAIMED}, {@code SAME_CLAIM}, {@code TRANSACTION_TAKEN} or {@code NOT_CLAIMABLE}.
     *
     * Throws:
     *
     *    IllegalArgumentException - If the transaction is null or blank.
     */
    @Transactional
    public ClaimResult claim(UUID id, String transactionId) {
        Optional<ClaimResult> owned = lockAndCheckOwner(id, transactionId);
        if (owned.isPresent()) return owned.get();
        int rows = jdbc.sql("""
                UPDATE payment_intent SET status = 'CLAIMED', transaction_id = :tx, claimed_at = now(), updated_at = now()
                 WHERE id = :id AND status IN ('PENDING','EXPIRED','CLAIMED') AND transaction_id IS NULL""")
                .param("id", id).param("tx", transactionId).update();
        return rows == 1 ? ClaimResult.CLAIMED : ClaimResult.NOT_CLAIMABLE;
    }

    /**
     * Function: assignTransaction
     *
     * Assigns a notice's {@code id_transaccion} to an order that does not have one yet, without a browser claim: the automatic match (spec
     * §4.5) and the linking from the portal's inbox. It accepts {@code PENDING} (moves to {@code CLAIMED}, so an order with a transaction
     * no longer expires), {@code CLAIMED} without a transaction, {@code EXPIRED} and {@code REVIEW} (these keep their state: settling them
     * is the service's decision). Same answers and same lock as {@link #claim}: {@code CLAIMED} if it assigned it, {@code SAME_CLAIM} if it
     * was already its own, {@code TRANSACTION_TAKEN} if it belongs to another order and {@code NOT_CLAIMABLE} if the order does not exist,
     * already has another one or is being settled or is paid.
     *
     * Parameters:
     *
     *    id            - Order it is assigned to.
     *    transactionId - The notice's {@code id_transaccion}.
     *
     * Returns:
     *
     *    The same {@link ClaimResult} as {@link #claim}.
     *
     * Throws:
     *
     *    IllegalArgumentException - If the transaction is null or blank.
     */
    @Transactional
    public ClaimResult assignTransaction(UUID id, String transactionId) {
        Optional<ClaimResult> owned = lockAndCheckOwner(id, transactionId);
        if (owned.isPresent()) return owned.get();
        int rows = jdbc.sql("""
                UPDATE payment_intent SET transaction_id = :tx, updated_at = now(),
                       claimed_at = CASE WHEN status = 'PENDING' THEN now() ELSE claimed_at END,
                       status = CASE WHEN status = 'PENDING' THEN 'CLAIMED' ELSE status END
                 WHERE id = :id AND status IN ('PENDING','CLAIMED','EXPIRED','REVIEW') AND transaction_id IS NULL""")
                .param("id", id).param("tx", transactionId).update();
        return rows == 1 ? ClaimResult.CLAIMED : ClaimResult.NOT_CLAIMABLE;
    }

    /**
     * Function: lockAndCheckOwner
     *
     * Serializes the assignments of one same transaction with a transaction-level advisory lock (the loser of a race sees the winner and
     * does not hit the unique index) and answers whether it already has an owner. An empty transaction is a caller error.
     */
    private Optional<ClaimResult> lockAndCheckOwner(UUID id, String transactionId) {
        if (transactionId == null || transactionId.isBlank()) throw new IllegalArgumentException("transactionId vacío");
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))").param("key", "pagoplux:claim:" + transactionId).query((rs, n) -> n).list();
        Optional<UUID> owner = jdbc.sql("SELECT id FROM payment_intent WHERE transaction_id = :tx").param("tx", transactionId).query(UUID.class).optional();
        return owner.map(o -> o.equals(id) ? ClaimResult.SAME_CLAIM : ClaimResult.TRANSACTION_TAKEN);
    }

    /**
     * Function: startSettling
     *
     * Whoever gets {@code true} is the only one that settles the order (spec §4.5): it moves to {@code SETTLING} from an open state,
     * including {@code EXPIRED} and {@code REVIEW} (money received is always recorded). Already {@code SETTLING} or {@code PAID} returns
     * {@code false}.
     *
     * Parameters:
     *
     *    id - Order to settle.
     *
     * Returns:
     *
     *    True if this caller obtained the right to settle.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean startSettling(UUID id) {
        return jdbc.sql("UPDATE payment_intent SET status = 'SETTLING', updated_at = now() WHERE id = :id AND status IN ('PENDING','CLAIMED','EXPIRED','REVIEW')")
                .param("id", id).update() == 1;
    }

    /**
     * Function: markPaid
     *
     * {@code SETTLING → PAID} with the resulting payment; {@code false} if the order was not in settlement. The note is kept as history.
     *
     * Parameters:
     *
     *    id         - Order settled.
     *    paymentRef - {@code billing_payment.id} returned by {@code fulfill}.
     *    paidAt     - Payment time.
     *
     * Returns:
     *
     *    True if the order was in {@code SETTLING}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markPaid(UUID id, UUID paymentRef, Instant paidAt) {
        return jdbc.sql("UPDATE payment_intent SET status = 'PAID', payment_ref = :payment, paid_at = :paid, updated_at = now() WHERE id = :id AND status = 'SETTLING'")
                .param("id", id).param("payment", paymentRef).param("paid", odt(paidAt)).update() == 1;
    }

    /**
     * Function: markReview
     *
     * Moves to review with the reason; keeps the {@code id_transaccion} (a later valid notice can still settle it). It never undoes a
     * {@code SETTLING} or {@code PAID} order: there it does nothing.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markReview(UUID id, String note) {
        jdbc.sql("UPDATE payment_intent SET status = 'REVIEW', note = CAST(:note AS text), updated_at = now() WHERE id = :id AND status IN ('PENDING','CLAIMED','EXPIRED','REVIEW')")
                .param("id", id).param("note", note).update();
    }

    /**
     * Constant: MANUAL_REVIEW_PREFIX
     *
     * Prefix of the note left by {@link #sendClaimedToReview}: a review requested by a platform person, not an automatic mismatch.
     */
    public static final String MANUAL_REVIEW_PREFIX = "REVISIÓN MANUAL: ";

    /**
     * Function: sendClaimedToReview
     *
     * «Send to review» from the inbox (wave 2, R6): a {@code CLAIMED} order claimed before {@code claimedBefore} (the same condition with
     * which {@link #stuck} lists it: the claim or, without one, the creation) moves to {@code REVIEW} with the note the person wrote
     * preceded by {@value #MANUAL_REVIEW_PREFIX}. A single conditional {@code UPDATE}: if the notice arrives just before and the order is
     * already {@code SETTLING} or {@code PAID}, or does not yet meet the deadline, or is already in review, it touches nothing and returns
     * {@code false}; it never downgrades a settlement. It keeps the {@code id_transaccion} and the claim: a later {@code PAGADO} notice can
     * still settle it ({@link #startSettling} admits {@code REVIEW}), and from review the transaction can be released
     * ({@link #releaseTransaction}). On leaving {@code CLAIMED} it stops blocking new payments for its reference ({@link #inProgress}).
     *
     * Parameters:
     *
     *    id            - {@code CLAIMED} order.
     *    claimedBefore - It only moves if it was claimed before this instant.
     *    note          - Person's note; stored with the prefix {@value #MANUAL_REVIEW_PREFIX}.
     *
     * Returns:
     *
     *    True if the order moved to {@code REVIEW}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean sendClaimedToReview(UUID id, Instant claimedBefore, String note) {
        return jdbc.sql("""
                UPDATE payment_intent SET status = 'REVIEW', note = CAST(:note AS text), updated_at = now()
                 WHERE id = :id AND status = 'CLAIMED' AND COALESCE(claimed_at, created_at) < :before""")
                .param("id", id).param("note", MANUAL_REVIEW_PREFIX + note).param("before", odt(claimedBefore)).update() == 1;
    }

    /**
     * Function: noteSettling
     *
     * Notes the last error of a half-done settlement without changing the state (it stays {@code SETTLING} for the retry). Only the
     * exception's class, never its message: it could carry data. It does not touch an order in another state.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void noteSettling(UUID id, String note) {
        jdbc.sql("UPDATE payment_intent SET note = CAST(:note AS text), updated_at = now() WHERE id = :id AND status = 'SETTLING'")
                .param("id", id).param("note", note).update();
    }

    /**
     * Function: reviewSettling
     *
     * {@code SETTLING → REVIEW} when the consumer rejected the effect with a permanent business conflict (spec §4.5, Ruling 9): the money
     * is received and a person decides from the inbox. {@code note} is only the error code. It keeps the transaction. {@code false} if the
     * order was not in settlement. Different from {@link #markReview}, which never downgrades a {@code SETTLING}.
     *
     * Parameters:
     *
     *    id   - Order in settlement.
     *    note - Consumer's error code.
     *
     * Returns:
     *
     *    True if it was in {@code SETTLING} and moved to {@code REVIEW}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reviewSettling(UUID id, String note) {
        return jdbc.sql("UPDATE payment_intent SET status = 'REVIEW', note = CAST(:note AS text), updated_at = now() WHERE id = :id AND status = 'SETTLING'")
                .param("id", id).param("note", note).update() == 1;
    }

    /**
     * Function: retakeSettling
     *
     * Resumes a {@code SETTLING} with no movement since before {@code olderThan} to retry its settlement: whoever gets {@code true}
     * retries, and since it renews {@code updated_at}, a second simultaneous retry does not take it again.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean retakeSettling(UUID id, Instant olderThan) {
        return jdbc.sql("UPDATE payment_intent SET updated_at = now() WHERE id = :id AND status = 'SETTLING' AND updated_at < :older")
                .param("id", id).param("older", odt(olderThan)).update() == 1;
    }

    /**
     * Function: expireOlderThan
     *
     * Expires the {@code PENDING} orders whose deadline has passed (a claimed or settling order waits for its notice). Returns how many.
     *
     * Parameters:
     *
     *    now - Reference instant: those with {@code expires_at} less than or equal expire.
     *
     * Returns:
     *
     *    How many orders moved to {@code EXPIRED}.
     */
    @Transactional
    public int expireOlderThan(Instant now) {
        return jdbc.sql("UPDATE payment_intent SET status = 'EXPIRED', updated_at = now() WHERE status = 'PENDING' AND expires_at <= :now").param("now", odt(now)).update();
    }

    /**
     * Function: stuckSettling
     *
     * The {@code SETTLING} orders with no movement since before {@code olderThan}: the settlement was left half done and must be retried.
     */
    @Transactional(readOnly = true)
    public List<Intent> stuckSettling(Instant olderThan) {
        return jdbc.sql("SELECT " + COLS + " FROM payment_intent WHERE status = 'SETTLING' AND updated_at < :older ORDER BY updated_at").param("older", odt(olderThan))
                .query(PaymentIntentStore::map).list();
    }

    /**
     * Function: candidates
     *
     * The orders to match a notice with, without a claim (spec §4.5): same amount and identification, created before the payment and no
     * more than 24 h before, across the whole database (not filtered by institution: two institutions with the same payer and amount are a
     * real ambiguity), without a transaction or with this same notice's, in {@code PENDING}, {@code CLAIMED}, {@code EXPIRED} or
     * {@code REVIEW}. The set is monotonic: expiring or moving to review does not take an order out of it; only one that took ANOTHER
     * transaction (or is settled, with it) leaves. This way an ambiguous notice never becomes matchable because another candidate expired
     * (the retry and repetitions re-evaluate it for 24 h). Only the service decides whether there is a single one.
     *
     * Parameters:
     *
     *    amountCents   - Notice's amount in cents.
     *    payerIdHash   - HMAC of the notice's identification.
     *    paidAt        - Payment time.
     *    transactionId - Notice's transaction.
     *
     * Returns:
     *
     *    The candidates, oldest first.
     */
    @Transactional(readOnly = true)
    public List<Intent> candidates(int amountCents, String payerIdHash, Instant paidAt, String transactionId) {
        return jdbc.sql("SELECT " + COLS + " FROM payment_intent WHERE " + LINKABLE + " AND payer_id_hash = :hash ORDER BY created_at")
                .param("amount", amountCents).param("hash", payerIdHash).param("paid", odt(paidAt)).param("from", odt(paidAt.minus(MATCH_WINDOW)))
                .param("tx", transactionId).query(PaymentIntentStore::map).list();
    }

    /**
     * Function: inboxCandidates
     *
     * The orders the portal's inbox offers for linking an unmatched notice: the same as {@link #candidates} but for any payer (the
     * superadministrator decides the identification), most recent first and at most {@code limit}.
     */
    @Transactional(readOnly = true)
    public List<Intent> inboxCandidates(int amountCents, Instant paidAt, String transactionId, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM payment_intent WHERE " + LINKABLE + " ORDER BY created_at DESC LIMIT :limit")
                .param("amount", amountCents).param("paid", odt(paidAt)).param("from", odt(paidAt.minus(MATCH_WINDOW))).param("tx", transactionId)
                .param("limit", limit).query(PaymentIntentStore::map).list();
    }

    /**
     * Function: stuck
     *
     * Stuck orders for the inbox (read-only): {@code CLAIMED} claimed before {@code claimedBefore} (the notice does not arrive and a
     * claimed order does not expire) and {@code SETTLING} claimed (or created, if they have no claim) before {@code settlingBefore} (the
     * settlement fails again and again; the retry renews {@code updated_at}, so it is useless as a reference). Oldest first.
     */
    @Transactional(readOnly = true)
    public List<Intent> stuck(Instant claimedBefore, Instant settlingBefore, int limit) {
        return jdbc.sql("""
                SELECT %s FROM payment_intent
                 WHERE (status = 'CLAIMED' AND COALESCE(claimed_at, created_at) < :claimed)
                    OR (status = 'SETTLING' AND COALESCE(claimed_at, created_at) < :settling)
                 ORDER BY COALESCE(claimed_at, created_at) LIMIT :limit""".formatted(COLS))
                .param("claimed", odt(claimedBefore)).param("settling", odt(settlingBefore)).param("limit", limit).query(PaymentIntentStore::map).list();
    }

    /**
     * Function: createdLastHourForRef
     *
     * Like {@link #createdLastHour} but of a single institution's {@code (purpose, reference)}: the cap per reference.
     */
    @Transactional(readOnly = true)
    public List<Instant> createdLastHourForRef(UUID tenantId, String purpose, String purposeRef, int limit) {
        return jdbc.sql("""
                SELECT created_at FROM payment_intent WHERE tenant_id = :t AND purpose = :purpose AND purpose_ref = :ref AND created_at > now() - interval '1 hour'
                 ORDER BY created_at ASC LIMIT :l""").param("t", tenantId).param("purpose", purpose).param("ref", purposeRef).param("l", limit)
                .query((rs, n) -> ts(rs, "created_at")).list();
    }

    /**
     * Function: inProgress
     *
     * The most recent order in progress of an institution's {@code (purpose, reference)}: {@code CLAIMED} or {@code SETTLING}, created
     * within the match window ({@link #MATCH_WINDOW}, 24 h). {@code PENDING} does not count (a Paybox closed without paying is retried) and
     * an older claimed one does not either (it appears in {@link #stuck}). Read-only: it touches no cap.
     */
    @Transactional(readOnly = true)
    public Optional<UUID> inProgress(UUID tenantId, String purpose, String purposeRef) {
        return jdbc.sql("""
                SELECT id FROM payment_intent
                 WHERE tenant_id = :t AND purpose = :purpose AND purpose_ref = :ref AND status IN ('CLAIMED','SETTLING')
                   AND created_at > now() - make_interval(hours => :hours)
                 ORDER BY created_at DESC LIMIT 1""")
                .param("t", tenantId).param("purpose", purpose).param("ref", purposeRef).param("hours", (int) MATCH_WINDOW.toHours())
                .query(UUID.class).optional();
    }

    /**
     * Function: createdLastHour
     *
     * Creation instants (oldest first, up to {@code limit}) of the institution's orders with any of those purposes in the last hour: the
     * cap per institution per hour counts rows, so it holds across replicas (like the PayPal checkout one).
     */
    @Transactional(readOnly = true)
    public List<Instant> createdLastHour(UUID tenantId, Collection<String> purposes, int limit) {
        return jdbc.sql("""
                SELECT created_at FROM payment_intent WHERE tenant_id = :t AND purpose IN (:purposes) AND created_at > now() - interval '1 hour'
                 ORDER BY created_at ASC LIMIT :l""").param("t", tenantId).param("purposes", purposes).param("l", limit)
                .query((rs, n) -> ts(rs, "created_at")).list();
    }

    /**
     * Constant: RELEASED_NOTE
     *
     * Note that {@link #releaseTransaction} leaves on the released order.
     */
    public static final String RELEASED_NOTE = "RELEASED";

    /**
     * Function: releaseTransaction
     *
     * Releases from the inbox the transaction of an order in {@code REVIEW} (foreign claim: it took another payer's {@code id_transaccion}
     * and the notice was closed in review with it). In ONE transaction of its own: the order loses the transaction and stays {@code REVIEW}
     * with the note {@value #RELEASED_NOTE}, and the {@code PAGADO} notices of that transaction matched with it are reopened
     * ({@code processed_at} and {@code intent_id} null) to go back to the inbox unmatched; those of another state stay closed (they are not
     * money to link). Atomic on purpose: releasing the order without reopening the notice would leave it closed and matched with an order
     * that no longer has its transaction, with no way to link it. It never touches a {@code SETTLING} or {@code PAID} order. Returns the
     * released transaction; empty if the order does not exist, is not in {@code REVIEW} or has no transaction.
     *
     * Parameters:
     *
     *    id - Order in review.
     *
     * Returns:
     *
     *    The released transaction, or empty.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<String> releaseTransaction(UUID id) {
        Optional<String> tx = jdbc.sql("""
                UPDATE payment_intent p SET transaction_id = NULL, note = :note, updated_at = now()
                  FROM (SELECT id, transaction_id FROM payment_intent WHERE id = :id FOR UPDATE) old
                 WHERE p.id = old.id AND p.status = 'REVIEW' AND p.transaction_id IS NOT NULL
                RETURNING old.transaction_id""")
                .param("id", id).param("note", RELEASED_NOTE).query(String.class).optional();
        tx.ifPresent(t -> jdbc.sql("UPDATE pagoplux_event SET processed_at = NULL, intent_id = NULL WHERE transaction_id = :tx AND intent_id = :id AND state = :paid")
                .param("tx", t).param("id", id).param("paid", SettlementService.PAID_STATE).update());
        return tx;
    }

    /**
     * Function: inReview
     *
     * Review inbox: whatever changed last first.
     */
    @Transactional(readOnly = true)
    public List<Intent> inReview(int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM payment_intent WHERE status = 'REVIEW' ORDER BY updated_at DESC LIMIT :limit").param("limit", limit)
                .query(PaymentIntentStore::map).list();
    }
}
