package cloud.aulasvirtuales.lms.pagoplux.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: PagoPluxEventStore
 *
 * Notices received from the processor ({@code pagoplux_event}, global table without {@code tenant_id}; spec §4.3). The notice carries no
 * event id: {@code UNIQUE (transaction_id, state)} is the idempotency. It never stores the raw body or the plain identification. Each write
 * is its own short transaction (like {@code PayPalEventStore}): the row exists even if processing fails afterwards and the webhook answers
 * 500.
 */
@Component
public class PagoPluxEventStore {

    /**
     * Class: Event
     *
     * A {@code pagoplux_event} row: the processor's notice with its amount, the identification's HMAC ({@code clientIdHash}), the order it
     * was matched with ({@code intentId}, null if unmatched) and its closure ({@code processedAt} and {@code note}). {@code paidAt} is the
     * notice's {@code fecha}, null if it could not be read; {@code receivedAt} is the reception time.
     */
    public record Event(UUID id, String transactionId, String state, int amountCents, String clientIdHash, String cardIssuer, String cardType, String tipoPago,
                        String voucher, Instant paidAt, Instant receivedAt, UUID intentId, Instant processedAt, String note) {
        /**
         * Function: registeredManually
         *
         * A notice that a person registered from quarantine ({@link PagoPluxEventStore#registerFromQuarantine}) and that is still open:
         * only a person settles it, from the inbox. Once closed (settled or discarded) it stops being so: its note becomes another one.
         */
        public boolean registeredManually() { return processedAt == null && note != null && note.startsWith(REGISTERED_PREFIX); }
    }

    private static final String COLS = "id, transaction_id, state, amount_cents, client_id_hash, card_issuer, card_type, tipo_pago, voucher, paid_at, received_at,"
            + " intent_id, processed_at, note";

    private final JdbcClient jdbc;

    PagoPluxEventStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    private static Event map(ResultSet rs, int n) throws SQLException {
        return new Event(rs.getObject("id", UUID.class), rs.getString("transaction_id"), rs.getString("state"), rs.getInt("amount_cents"), rs.getString("client_id_hash"),
                rs.getString("card_issuer"), rs.getString("card_type"), rs.getString("tipo_pago"), rs.getString("voucher"), PaymentIntentStore.ts(rs, "paid_at"),
                PaymentIntentStore.ts(rs, "received_at"), rs.getObject("intent_id", UUID.class), PaymentIntentStore.ts(rs, "processed_at"), rs.getString("note"));
    }

    /**
     * Function: insertIfAbsent
     *
     * {@code true} if the notice is new; the repetition of the same (id_transaccion, estado) neither inserts nor modifies anything. Without
     * {@code receivedAt}, {@code now()} applies.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean insertIfAbsent(Event e) { return insert(e); }

    /**
     * Function: insert
     *
     * The {@code INSERT} of {@link #insertIfAbsent}, without its own transaction: {@link #registerFromQuarantine} reuses it inside its own.
     */
    private boolean insert(Event e) {
        return jdbc.sql("""
                INSERT INTO pagoplux_event (id, transaction_id, state, amount_cents, client_id_hash, card_issuer, card_type, tipo_pago, voucher, paid_at, received_at,
                                            intent_id, processed_at, note)
                VALUES (:id, :tx, :state, :amount, CAST(:client AS text), CAST(:issuer AS text), CAST(:cardType AS text), CAST(:tipoPago AS text), CAST(:voucher AS text),
                        :paid, COALESCE(CAST(:received AS timestamptz), now()), :intent, :processed, CAST(:note AS text))
                ON CONFLICT (transaction_id, state) DO NOTHING""")
                .param("id", e.id()).param("tx", e.transactionId()).param("state", e.state()).param("amount", e.amountCents()).param("client", e.clientIdHash())
                .param("issuer", e.cardIssuer()).param("cardType", e.cardType()).param("tipoPago", e.tipoPago()).param("voucher", e.voucher())
                .param("paid", PaymentIntentStore.odt(e.paidAt())).param("received", PaymentIntentStore.odt(e.receivedAt())).param("intent", e.intentId())
                .param("processed", PaymentIntentStore.odt(e.processedAt())).param("note", e.note()).update() == 1;
    }

    /**
     * Function: byTransaction
     *
     * The notice of a transaction with a given state (the idempotency key {@code (id_transaccion, estado)}).
     */
    @Transactional(readOnly = true)
    public Optional<Event> byTransaction(String transactionId, String state) {
        return jdbc.sql("SELECT " + COLS + " FROM pagoplux_event WHERE transaction_id = :tx AND state = :state").param("tx", transactionId).param("state", state)
                .query(PagoPluxEventStore::map).optional();
    }

    @Transactional(readOnly = true)
    public Optional<Event> byId(UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM pagoplux_event WHERE id = :id").param("id", id).query(PagoPluxEventStore::map).optional();
    }

    /**
     * Function: unprocessed
     *
     * Unclosed notices received before {@code olderThan} and after {@code since}, most recent first: those the settlement did not get to
     * close (a half-done crash) and those left unmatched, to retry them.
     */
    @Transactional(readOnly = true)
    public List<Event> unprocessed(Instant olderThan, Instant since, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM pagoplux_event WHERE processed_at IS NULL AND received_at < :older AND received_at > :since"
                        + " ORDER BY received_at DESC LIMIT :limit")
                .param("older", PaymentIntentStore.odt(olderThan)).param("since", PaymentIntentStore.odt(since)).param("limit", limit)
                .query(PagoPluxEventStore::map).list();
    }

    /**
     * Function: link
     *
     * Matches the notice with the order (a record remains even if the order never gets settled). {@code true} if the notice existed and was
     * matched; {@code false} if it no longer exists (e.g. {@link #annulRegistered} deleted it in the meantime): the caller must not go
     * ahead with a notice that is no longer there. Annulling and matching are serialized on the notice row's lock.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean link(UUID eventId, UUID intentId) {
        return jdbc.sql("UPDATE pagoplux_event SET intent_id = :intent WHERE id = :id").param("id", eventId).param("intent", intentId).update() == 1;
    }

    /**
     * Function: markProcessed
     *
     * Closes the notice: {@code processed_at = now()} and the note (may be null) with the outcome.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markProcessed(UUID eventId, String note) {
        jdbc.sql("UPDATE pagoplux_event SET processed_at = now(), note = CAST(:note AS text) WHERE id = :id").param("id", eventId).param("note", note).update();
    }

    /**
     * Constant: DISCARDED_PREFIX
     *
     * Prefix of the note of a notice discarded from the inbox.
     */
    public static final String DISCARDED_PREFIX = "DESCARTADO: ";

    /**
     * Constant: REGISTERED_PREFIX
     *
     * Prefix of the note of a notice registered by hand from quarantine (wave 2, R1); {@link Event#registeredManually} recognizes it by it.
     */
    public static final String REGISTERED_PREFIX = "REGISTRADO: ";

    /** An inbox notice: without an order and unclosed. The same condition to list it ({@link #unmatched}) and to discard ({@link #discard}). */
    private static final String IN_INBOX = "intent_id IS NULL AND processed_at IS NULL";

    /** What {@link #discard} adds to {@link #IN_INBOX}: that it is not a notice registered by hand ({@value #REGISTERED_PREFIX}); it carries the {@code registered} parameter. */
    private static final String NOT_REGISTERED = "(note IS NULL OR NOT starts_with(note, CAST(:registered AS text)))";

    /**
     * Function: discard
     *
     * Discards from the inbox: closes the notice with the superadministrator's note ({@value #DISCARDED_PREFIX} + note). Only an inbox
     * notice (without an order and unclosed): a matched or already closed one has its outcome (payment, review, a state that does not
     * settle or an earlier discard) and is not touched. Nor one registered by hand and still open ({@value #REGISTERED_PREFIX}, wave 3 R3):
     * discarding it would close it with its key {@code (id_transaccion, PAGADO)} occupied and with no charge applied, and the real notice
     * of that transaction would not be stored; what applies is {@link #annulRegistered}. {@code false} if it does not exist or cannot be
     * discarded (already matched, already closed or registered by hand and open): it does not say which of the causes; whoever needs to
     * distinguish «does not exist» (404) checks beforehand with {@link #byId}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean discard(UUID eventId, String note) {
        return jdbc.sql("UPDATE pagoplux_event SET processed_at = now(), note = :note WHERE id = :id AND " + IN_INBOX + " AND " + NOT_REGISTERED)
                .param("id", eventId).param("note", DISCARDED_PREFIX + note).param("registered", REGISTERED_PREFIX).update() == 1;
    }

    /**
     * Function: unmatched
     *
     * Inbox of unmatched notices: without an order and unclosed, the last received first.
     */
    @Transactional(readOnly = true)
    public List<Event> unmatched(int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM pagoplux_event WHERE " + IN_INBOX + " ORDER BY received_at DESC LIMIT :limit")
                .param("limit", limit).query(PagoPluxEventStore::map).list();
    }

    /**
     * Class: OtherState
     *
     * A notice stored with a state other than {@value SettlementService#PAID_STATE} for the inbox's «Notices with another state» list. Only
     * what the list shows: no identification hash, no receipt, no card, no note. {@code intentStatus}: the status of the order it was
     * matched with, or null if it was not matched (or the order no longer exists).
     */
    public record OtherState(UUID id, Instant receivedAt, String transactionId, String state, int amountCents, String intentStatus) { }

    /**
     * Function: otherStates
     *
     * Notices with a state other than {@value SettlementService#PAID_STATE} (the only one that settles; the success one is stored
     * canonicalized to it) received since {@code since}, most recent first. They are those that are closed outside the inbox (a record
     * without settling) and that previously only left a WARN. Read-only: nothing it lists can be handled from here.
     */
    @Transactional(readOnly = true)
    public List<OtherState> otherStates(Instant since, int limit) {
        return jdbc.sql("""
                SELECT e.id, e.received_at, e.transaction_id, e.state, e.amount_cents, i.status AS intent_status
                  FROM pagoplux_event e LEFT JOIN payment_intent i ON i.id = e.intent_id
                 WHERE e.state <> :paid AND e.received_at >= :since
                 ORDER BY e.received_at DESC, e.id LIMIT :limit""")
                .param("paid", SettlementService.PAID_STATE).param("since", PaymentIntentStore.odt(since)).param("limit", limit)
                .query((rs, n) -> new OtherState(rs.getObject("id", UUID.class), PaymentIntentStore.ts(rs, "received_at"), rs.getString("transaction_id"),
                        rs.getString("state"), rs.getInt("amount_cents"), rs.getString("intent_status")))
                .list();
    }

    /**
     * Enum: Reason
     *
     * Reason (fixed code) for an authenticated but unacceptable notice that goes to quarantine (wave 1, R1). {@link #UNKNOWN} is read-only
     * (wave 2, R10): a reason that the table stores and this version does not know (e.g. one written by a later version during a rolling
     * deployment) is read as {@code UNKNOWN} instead of breaking the whole list; it is never stored ({@link #quarantine} rejects it and the
     * table's {@code CHECK} does not admit it either).
     */
    public enum Reason {
        EMPTY_BODY, BODY_TOO_LARGE, NOT_JSON, NOT_AN_OBJECT, INVALID_FIELDS, UNKNOWN;

        /**
         * Function: read
         *
         * The reason the table stores as text; {@link #UNKNOWN} (and not an exception) if it is null or not from this version.
         */
        public static Reason read(String stored) {
            if (stored == null) return UNKNOWN;
            try {
                return valueOf(stored);
            } catch (IllegalArgumentException e) {
                return UNKNOWN;
            }
        }
    }

    /**
     * Class: Quarantined
     *
     * A quarantine row ({@code pagoplux_rejected_notice}). Without the body or free-form values: {@code transactionId} and {@code state},
     * if they could be read, sanitized; {@code failingFields}, the names of the failing fields (empty if the body could not be read).
     */
    public record Quarantined(UUID id, Instant receivedAt, Reason reason, List<String> failingFields, String transactionId, String state, Integer amountCents,
                              int bodySize) { }

    /**
     * Constant: PINNED_STATE
     *
     * The state ({@value}) of the quarantine row that the inbox pins at the top (wave 2, R7): an unreadable payment notice, money received
     * that was never applied. It is the exact state the webhook stores canonicalized ({@link SettlementService#PAID_STATE}); a null state
     * is not it.
     */
    public static final String PINNED_STATE = SettlementService.PAID_STATE;

    /**
     * Constant: QUARANTINE_MAX_STATE
     *
     * Caps on what is stored of a quarantined notice (the same ones the table checks).
     */
    static final int QUARANTINE_MAX_STATE = 32;

    /**
     * Function: quarantine
     *
     * Stores in quarantine an authenticated but unacceptable notice, in its own short transaction. It sanitizes what it receives (even if
     * the caller already did): {@code transactionId} and {@code state} are left with only {@code [A-Za-z0-9_ -]} and at most
     * {@value TransactionIds#MAX} and {@value #QUARANTINE_MAX_STATE} characters, or null if nothing remains; a non-positive amount is not
     * stored. It touches no notices or orders.
     *
     * Parameters:
     *
     *    reason        - Reason for the rejection; it cannot be {@link Reason#UNKNOWN}.
     *    failingFields - Names of the failing fields.
     *    transactionId - Readable transaction id, if any.
     *    state         - Readable state, if any.
     *    amountCents   - Readable amount, if any.
     *    bodySize      - Body size in bytes.
     *
     * Returns:
     *
     *    The row id.
     *
     * Throws:
     *
     *    IllegalArgumentException - If {@code reason} is {@link Reason#UNKNOWN} (read-only): before executing SQL.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public UUID quarantine(Reason reason, List<String> failingFields, String transactionId, String state, Integer amountCents, int bodySize) {
        if (reason == Reason.UNKNOWN) throw new IllegalArgumentException("El motivo UNKNOWN es solo de lectura: no se guarda en cuarentena");
        UUID id = UUID.randomUUID();
        String fields = failingFields == null || failingFields.isEmpty() ? null : String.join(",", failingFields);
        jdbc.sql("""
                INSERT INTO pagoplux_rejected_notice (id, reason, failing_fields, transaction_id, state, amount_cents, body_size)
                VALUES (:id, :reason, CAST(:fields AS text), CAST(:tx AS text), CAST(:state AS text), CAST(:amount AS int), :size)""")
                .param("id", id).param("reason", reason.name()).param("fields", fields)
                .param("tx", SettlementService.sanitized(transactionId, TransactionIds.MAX)).param("state", SettlementService.sanitized(state, QUARANTINE_MAX_STATE))
                .param("amount", amountCents == null || amountCents <= 0 ? null : amountCents).param("size", Math.max(0, bodySize)).update();
        return id;
    }

    /**
     * Enum: RegisterOutcome
     *
     * Outcome of {@link #registerFromQuarantine}.
     */
    public enum RegisterOutcome {
        /** The notice was created and the row was resolved. */
        REGISTERED,
        /** A {@code PAGADO} notice for that transaction already existed: it is not duplicated and the row is resolved all the same. */
        ALREADY_RECORDED,
        /** The quarantine row does not exist. */
        NOT_FOUND,
        /** The row was already resolved or its state is not {@code PAGADO} (null included). */
        NOT_REGISTRABLE
    }

    /**
     * Class: Registration
     *
     * {@code eventId}: the created notice ({@code REGISTERED}) or the one that already existed ({@code ALREADY_RECORDED}); null in the
     * other two outcomes.
     */
    public record Registration(RegisterOutcome outcome, UUID eventId) { }

    /**
     * Function: registerFromQuarantine
     *
     * «Register notice» (wave 2, R1 to R4): turns an unresolved quarantine row with state {@value SettlementService#PAID_STATE} (money
     * received that was never applied) into an open, unmatched notice, which «Link to order» settles. All in a single transaction: the row
     * is locked ({@code FOR UPDATE}) until the end, so two registrations at once do not create two notices (the second finds it already
     * resolved); the notice is inserted with {@code ON CONFLICT DO NOTHING} and the row is marked resolved in both cases.
     *
     * The notice carries the id and amount the person typed, the note with {@value #REGISTERED_PREFIX}, {@code paid_at} equal to the row's
     * reception (the best approximation of the payment), {@code received_at} now and nothing else: no identification, no card, no receipt,
     * no order; the automatic settlement ignores it ({@link Event#registeredManually}). The caller validates the three data.
     *
     * With {@code REGISTERED} the row also stores the link to the notice it created ({@code registered_event_id}, V63), which is what
     * enables {@link #annulRegistered}; with {@code ALREADY_RECORDED} it does not (the notice belongs to another delivery and annulling it
     * must not reopen this row).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Registration registerFromQuarantine(UUID quarantineId, String transactionId, int amountCents, String note) {
        record Row(Instant receivedAt, String state, boolean resolved) { }
        Optional<Row> row = jdbc.sql("SELECT received_at, state, resolved_at FROM pagoplux_rejected_notice WHERE id = :id FOR UPDATE").param("id", quarantineId)
                .query((rs, n) -> new Row(PaymentIntentStore.ts(rs, "received_at"), rs.getString("state"), PaymentIntentStore.ts(rs, "resolved_at") != null))
                .optional();
        if (row.isEmpty()) return new Registration(RegisterOutcome.NOT_FOUND, null);
        if (row.get().resolved() || !SettlementService.PAID_STATE.equals(row.get().state())) return new Registration(RegisterOutcome.NOT_REGISTRABLE, null);
        Event e = new Event(UUID.randomUUID(), transactionId, SettlementService.PAID_STATE, amountCents, null, null, null, null, null, row.get().receivedAt(), null,
                null, null, REGISTERED_PREFIX + note);
        Registration registration;
        if (insert(e)) {
            registration = new Registration(RegisterOutcome.REGISTERED, e.id());
        } else {
            // the first delivery did arrive (or another row of the same transaction registered it): it is kept as is
            UUID existing = jdbc.sql("SELECT id FROM pagoplux_event WHERE transaction_id = :tx AND state = :state").param("tx", transactionId)
                    .param("state", SettlementService.PAID_STATE).query(UUID.class).single();
            registration = new Registration(RegisterOutcome.ALREADY_RECORDED, existing);
        }
        // the link only if this row CREATED the notice: in ALREADY_RECORDED the notice belongs to another delivery and annulling it must
        // not reopen this row (wave 3, R7)
        jdbc.sql("UPDATE pagoplux_rejected_notice SET resolved_at = now(), registered_event_id = CAST(:event AS uuid) WHERE id = :id")
                .param("id", quarantineId).param("event", registration.outcome() == RegisterOutcome.REGISTERED ? registration.eventId() : null).update();
        return registration;
    }

    /**
     * Enum: AnnulOutcome
     *
     * Outcome of {@link #annulRegistered}.
     */
    public enum AnnulOutcome {
        /** The notice was deleted and its quarantine row was reopened. */
        ANNULLED,
        /** The notice does not exist (e.g. another person annulled it earlier). */
        NOT_FOUND,
        /** The notice exists but is not a hand-registered one that is still open and without an order: it is matched, closed or a real webhook notice. */
        NOT_ANNULLABLE,
        /** It is a hand-registered, open notice, but no quarantine row has it linked (it was registered with the image prior to V63): it is not touched. */
        NO_SOURCE
    }

    /**
     * Class: Annulment
     *
     * {@code quarantineId}: the quarantine row that was reopened; null except with {@link AnnulOutcome#ANNULLED}.
     */
    public record Annulment(AnnulOutcome outcome, UUID quarantineId) { }

    /**
     * Function: annulRegistered
     *
     * «Annul registration» (wave 3, R1, R2, R7 and R10): undoes a notice that «Register notice» created, to register it again with the
     * correct data (correcting is annulling and registering again: the {@code id_transaccion} and the amount are the idempotency key). It
     * deletes the notice and reopens the quarantine row that created it ({@code resolved_at} and {@code registered_event_id} null), keeping
     * its reception date: it goes back to the inbox pinned at the top. All in a single transaction.
     *
     * Lock order (R10), the same as {@link #registerFromQuarantine}: first the quarantine row that has it linked ({@code FOR UPDATE}; there
     * may be none) and then the notice ({@code FOR UPDATE}). This way two annulments at once, or an annulment and a registration, do not
     * cross locks; and annulling and matching ({@link #link}) are serialized on the notice's lock: either the notice is deleted and the
     * match returns {@code false}, or the match wins and here {@code intent_id} is seen ({@link AnnulOutcome#NOT_ANNULLABLE}); never a
     * notice with an order and the row reopened. The row is reopened BEFORE deleting the notice: the foreign key's
     * {@code ON DELETE SET NULL} would erase the link. The {@code DELETE} repeats the conditions in case the notice changed between the
     * read and the delete.
     *
     * Only the linked row is reopened: a row from a retry of the same transaction, resolved as {@code ALREADY_RECORDED}, has no link and
     * stays resolved (R7). The outcomes are checked in this order: nonexistent notice, non-annullable notice, and lastly without an origin
     * row (R2).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Annulment annulRegistered(UUID eventId) {
        Optional<UUID> source = jdbc.sql("SELECT id FROM pagoplux_rejected_notice WHERE registered_event_id = :event FOR UPDATE").param("event", eventId)
                .query(UUID.class).optional();
        Optional<Event> event = jdbc.sql("SELECT " + COLS + " FROM pagoplux_event WHERE id = :id FOR UPDATE").param("id", eventId).query(PagoPluxEventStore::map).optional();
        if (event.isEmpty()) return new Annulment(AnnulOutcome.NOT_FOUND, null);
        if (event.get().intentId() != null || !event.get().registeredManually()) return new Annulment(AnnulOutcome.NOT_ANNULLABLE, null);
        if (source.isEmpty()) return new Annulment(AnnulOutcome.NO_SOURCE, null);
        UUID quarantineId = source.get();
        jdbc.sql("UPDATE pagoplux_rejected_notice SET resolved_at = NULL, registered_event_id = NULL WHERE id = :id").param("id", quarantineId).update();
        int deleted = jdbc.sql("DELETE FROM pagoplux_event WHERE id = :id AND " + IN_INBOX + " AND starts_with(note, CAST(:registered AS text))")
                .param("id", eventId).param("registered", REGISTERED_PREFIX).update();
        // with the notice locked it cannot happen; if it did, undo the row's reopening rather than leave it reopened with its notice alive
        if (deleted != 1) throw new IllegalStateException("No se pudo borrar el aviso registrado " + eventId + " que se había comprobado anulable");
        return new Annulment(AnnulOutcome.ANNULLED, quarantineId);
    }

    /**
     * Enum: QuarantineDiscard
     *
     * Outcome of {@link #discardQuarantine}.
     */
    public enum QuarantineDiscard {
        /** The row was resolved with the note. */
        DISCARDED,
        /** The quarantine row does not exist. */
        NOT_FOUND,
        /** The row was already resolved (registered, discarded or closed by hand): it is not touched and its note is not overwritten. */
        ALREADY_RESOLVED
    }

    /**
     * Function: discardQuarantine
     *
     * «Discard quarantine row» (wave 3, R4): closes with a note an unresolved row that does not correspond to a real charge. Of any state
     * ({@code PAGADO}, other or null) and reason. A single conditional statement ({@code resolved_at IS NULL}): two discards at once close
     * the row once and the second finds it resolved. It never creates a notice or touches orders. If it updated nothing, a read
     * distinguishes {@code NOT_FOUND} from {@code ALREADY_RESOLVED}. The note (1 to 500 characters, no control characters) is validated by
     * the caller; here only a missing or empty one is rejected (otherwise the row would be resolved without a trace) and the table's
     * {@code CHECK} sets the cap. It is a person's free text: it is only stored, not exposed.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public QuarantineDiscard discardQuarantine(UUID quarantineId, String note) {
        // without a note the row would be resolved without leaving a trace of why (the CHECK admits null): it is rejected before executing
        // SQL
        if (note == null || note.isEmpty()) throw new IllegalArgumentException("El descarte de una fila de cuarentena exige una nota");
        int updated = jdbc.sql("UPDATE pagoplux_rejected_notice SET resolved_at = now(), discard_note = :note WHERE id = :id AND resolved_at IS NULL")
                .param("id", quarantineId).param("note", note).update();
        if (updated == 1) return QuarantineDiscard.DISCARDED;
        boolean exists = jdbc.sql("SELECT id FROM pagoplux_rejected_notice WHERE id = :id").param("id", quarantineId).query(UUID.class).optional().isPresent();
        return exists ? QuarantineDiscard.ALREADY_RESOLVED : QuarantineDiscard.NOT_FOUND;
    }

    /**
     * Function: quarantined
     *
     * The unresolved quarantine rows (R8: one registered with {@link #registerFromQuarantine} leaves the list; the table keeps it). First
     * those with state {@value #PINNED_STATE} (R7: money received that was never applied), then the others, and within each group the most
     * recent first. This way, with {@code limit}, the {@code PAGADO} ones are the last to be lost. A row without a state (null) is NOT
     * {@code PAGADO}: {@code state = 'PAGADO'} is null for it and {@code DESC} puts nulls first, hence the {@code COALESCE}.
     */
    @Transactional(readOnly = true)
    public List<Quarantined> quarantined(int limit) {
        return jdbc.sql("SELECT id, received_at, reason, failing_fields, transaction_id, state, amount_cents, body_size FROM pagoplux_rejected_notice"
                        + " WHERE resolved_at IS NULL ORDER BY COALESCE(state = :pinned, false) DESC, received_at DESC, id LIMIT :limit")
                .param("pinned", PINNED_STATE)
                .param("limit", limit)
                .query((rs, n) -> {
                    String fields = rs.getString("failing_fields");
                    return new Quarantined(rs.getObject("id", UUID.class), PaymentIntentStore.ts(rs, "received_at"), Reason.read(rs.getString("reason")),
                            fields == null ? List.of() : List.of(fields.split(",")), rs.getString("transaction_id"), rs.getString("state"),
                            rs.getObject("amount_cents", Integer.class), rs.getInt("body_size"));
                }).list();
    }
}
