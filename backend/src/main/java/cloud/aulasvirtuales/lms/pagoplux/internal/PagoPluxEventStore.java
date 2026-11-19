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
 * Avisos recibidos del procesador ({@code pagoplux_event}, tabla global sin {@code tenant_id}; spec §4.3). El aviso no trae id de evento:
 * {@code UNIQUE (transaction_id, state)} es la idempotencia. Nunca guarda el cuerpo crudo ni la identificación en claro. Cada escritura es
 * una transacción corta propia (como {@code PayPalEventStore}): la fila existe aunque el procesamiento falle después y el webhook
 * responda 500.
 */
@Component
public class PagoPluxEventStore {

    public record Event(UUID id, String transactionId, String state, int amountCents, String clientIdHash, String cardIssuer, String cardType, String tipoPago,
                        String voucher, Instant paidAt, Instant receivedAt, UUID intentId, Instant processedAt, String note) {
        /**
         * Un aviso que una persona registró desde la cuarentena ({@link PagoPluxEventStore#registerFromQuarantine}) y que sigue abierto: solo
         * una persona lo liquida, desde la bandeja. Cerrado (liquidado o descartado) deja de serlo: su nota pasa a ser otra.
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

    /** {@code true} si el aviso es nuevo; la repetición de un mismo (id_transaccion, estado) no inserta ni modifica nada. Sin {@code receivedAt} rige {@code now()}. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean insertIfAbsent(Event e) { return insert(e); }

    /** El {@code INSERT} de {@link #insertIfAbsent}, sin transacción propia: lo reutiliza {@link #registerFromQuarantine} dentro de la suya. */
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
     * Avisos sin cerrar recibidos antes de {@code olderThan} y después de {@code since}, el más reciente primero: los que la liquidación no
     * llegó a cerrar (caída a medias) y los que quedaron sin casar, para reintentarlos.
     */
    @Transactional(readOnly = true)
    public List<Event> unprocessed(Instant olderThan, Instant since, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM pagoplux_event WHERE processed_at IS NULL AND received_at < :older AND received_at > :since"
                        + " ORDER BY received_at DESC LIMIT :limit")
                .param("older", PaymentIntentStore.odt(olderThan)).param("since", PaymentIntentStore.odt(since)).param("limit", limit)
                .query(PagoPluxEventStore::map).list();
    }

    /** Casa el aviso con el pedido (queda constancia aunque el pedido no llegue a liquidarse). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void link(UUID eventId, UUID intentId) {
        jdbc.sql("UPDATE pagoplux_event SET intent_id = :intent WHERE id = :id").param("id", eventId).param("intent", intentId).update();
    }

    /** Cierra el aviso: {@code processed_at = now()} y la nota (puede ser nula) con el desenlace. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markProcessed(UUID eventId, String note) {
        jdbc.sql("UPDATE pagoplux_event SET processed_at = now(), note = CAST(:note AS text) WHERE id = :id").param("id", eventId).param("note", note).update();
    }

    /** Prefijo de la nota de un aviso descartado desde la bandeja. */
    public static final String DISCARDED_PREFIX = "DESCARTADO: ";

    /** Prefijo de la nota de un aviso registrado a mano desde la cuarentena (ola 2, R1); {@link Event#registeredManually} lo reconoce por él. */
    public static final String REGISTERED_PREFIX = "REGISTRADO: ";

    /** Un aviso de la bandeja: sin pedido y sin cerrar. La misma condición para listarla ({@link #unmatched}) y para descartar ({@link #discard}). */
    private static final String IN_INBOX = "intent_id IS NULL AND processed_at IS NULL";

    /**
     * Descarta desde la bandeja: cierra el aviso con la nota del superadministrador ({@value #DISCARDED_PREFIX} + nota). Solo un aviso de
     * la bandeja (sin pedido y sin cerrar): uno casado o ya cerrado tiene su desenlace (pago, revisión, estado que no liquida o un
     * descarte anterior) y no se toca. {@code false} si no existe o no está en la bandeja; el llamador distingue con {@link #byId}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean discard(UUID eventId, String note) {
        return jdbc.sql("UPDATE pagoplux_event SET processed_at = now(), note = :note WHERE id = :id AND " + IN_INBOX)
                .param("id", eventId).param("note", DISCARDED_PREFIX + note).update() == 1;
    }

    /** Bandeja de avisos sin casar: sin pedido y sin cerrar, el último recibido primero. */
    @Transactional(readOnly = true)
    public List<Event> unmatched(int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM pagoplux_event WHERE " + IN_INBOX + " ORDER BY received_at DESC LIMIT :limit")
                .param("limit", limit).query(PagoPluxEventStore::map).list();
    }

    /**
     * Un aviso guardado con estado distinto de {@value SettlementService#PAID_STATE} para la lista «Avisos con otro estado» de la bandeja.
     * Solo lo que la lista muestra: ni el hash de la identificación, ni el comprobante, ni la tarjeta, ni la nota. {@code intentStatus}: el
     * estado del pedido con que se casó, o nulo si no se casó (o el pedido ya no existe).
     */
    public record OtherState(UUID id, Instant receivedAt, String transactionId, String state, int amountCents, String intentStatus) { }

    /**
     * Avisos con estado distinto de {@value SettlementService#PAID_STATE} (el único que liquida; el de éxito se guarda canonizado a él)
     * recibidos desde {@code since}, el más reciente primero. Son los que se cierran fuera de la bandeja (constancia sin liquidar) y que
     * antes solo dejaban un WARN. Solo lectura: nada de lo que lista se puede tratar desde aquí.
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
     * Motivo (código fijo) de un aviso autenticado pero inaceptable que va a cuarentena (ola 1, R1). {@link #UNKNOWN} es solo de lectura
     * (ola 2, R10): un motivo que la tabla guarda y esta versión no conoce (p. ej. el que escribió una versión posterior durante un
     * despliegue gradual) se lee como {@code UNKNOWN} en vez de romper toda la lista; nunca se guarda ({@link #quarantine} lo rechaza y el
     * {@code CHECK} de la tabla tampoco lo admite).
     */
    public enum Reason {
        EMPTY_BODY, BODY_TOO_LARGE, NOT_JSON, NOT_AN_OBJECT, INVALID_FIELDS, UNKNOWN;

        /** El motivo que guarda la tabla como texto; {@link #UNKNOWN} (y no una excepción) si es nulo o no es de esta versión. */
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
     * Una fila de cuarentena ({@code pagoplux_rejected_notice}). Sin el cuerpo ni valores libres: {@code transactionId} y {@code state},
     * si se pudieron leer, saneados; {@code failingFields}, los nombres de los campos que fallan (vacío si el cuerpo no llegó a leerse).
     */
    public record Quarantined(UUID id, Instant receivedAt, Reason reason, List<String> failingFields, String transactionId, String state, Integer amountCents,
                              int bodySize) { }

    /**
     * El estado ({@value}) de la fila de cuarentena que la bandeja fija arriba (ola 2, R7): un aviso de pago ilegible, dinero recibido que
     * nunca se aplicó. Es el estado exacto que el webhook guarda canonizado ({@link SettlementService#PAID_STATE}); un estado nulo no lo es.
     */
    public static final String PINNED_STATE = SettlementService.PAID_STATE;

    /** Topes de lo que se guarda de un aviso en cuarentena (los mismos que comprueba la tabla). */
    static final int QUARANTINE_MAX_STATE = 32;

    /**
     * Guarda en cuarentena un aviso autenticado pero inaceptable, en su propia transacción corta. Sanea lo que recibe (aunque el llamador
     * ya lo haya hecho): {@code transactionId} y {@code state} quedan con solo {@code [A-Za-z0-9_ -]} y a lo sumo {@value TransactionIds#MAX}
     * y {@value #QUARANTINE_MAX_STATE} caracteres, o nulos si no queda nada; un importe no positivo no se guarda. No toca avisos ni pedidos.
     *
     * @return el id de la fila
     * @throws IllegalArgumentException si {@code reason} es {@link Reason#UNKNOWN} (solo de lectura): antes de tocar la base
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

    /** Desenlace de {@link #registerFromQuarantine}. */
    public enum RegisterOutcome {
        /** Se creó el aviso y la fila quedó resuelta. */
        REGISTERED,
        /** Ya existía un aviso {@code PAGADO} de esa transacción: no se duplica y la fila queda resuelta igualmente. */
        ALREADY_RECORDED,
        /** La fila de cuarentena no existe. */
        NOT_FOUND,
        /** La fila ya estaba resuelta o su estado no es {@code PAGADO} (nulo incluido). */
        NOT_REGISTRABLE
    }

    /** {@code eventId}: el aviso creado ({@code REGISTERED}) o el que ya existía ({@code ALREADY_RECORDED}); nulo en los otros dos desenlaces. */
    public record Registration(RegisterOutcome outcome, UUID eventId) { }

    /**
     * «Registrar aviso» (ola 2, R1 a R4): convierte una fila de cuarentena sin resolver y con estado {@value SettlementService#PAID_STATE}
     * (dinero recibido que nunca se aplicó) en un aviso abierto y sin casar, que «Vincular a pedido» liquida. Todo en una sola transacción:
     * la fila se bloquea ({@code FOR UPDATE}) hasta el final, así que dos registros a la vez no crean dos avisos (el segundo la encuentra
     * ya resuelta); el aviso se inserta con {@code ON CONFLICT DO NOTHING} y la fila se marca resuelta en ambos casos.
     *
     * <p>El aviso lleva el id y el importe que tecleó la persona, la nota con {@value #REGISTERED_PREFIX}, {@code paid_at} igual a la
     * recepción de la fila (la mejor aproximación del pago), {@code received_at} ahora y nada más: ni identificación, ni tarjeta, ni
     * comprobante, ni pedido; la liquidación automática lo ignora ({@link Event#registeredManually}). El llamador valida los tres datos.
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
            // la primera entrega sí llegó (o la registró otra fila de la misma transacción): se conserva tal cual
            UUID existing = jdbc.sql("SELECT id FROM pagoplux_event WHERE transaction_id = :tx AND state = :state").param("tx", transactionId)
                    .param("state", SettlementService.PAID_STATE).query(UUID.class).single();
            registration = new Registration(RegisterOutcome.ALREADY_RECORDED, existing);
        }
        jdbc.sql("UPDATE pagoplux_rejected_notice SET resolved_at = now() WHERE id = :id").param("id", quarantineId).update();
        return registration;
    }

    /**
     * Las filas de cuarentena sin resolver (R8: una registrada con {@link #registerFromQuarantine} sale de la lista; la tabla la conserva).
     * Primero las de estado {@value #PINNED_STATE} (R7: dinero recibido que nunca se aplicó), después las demás, y en cada grupo la más
     * reciente primero. Así, con {@code limit}, las {@code PAGADO} son las últimas en perderse. Una fila sin estado (nulo) NO es
     * {@code PAGADO}: {@code state = 'PAGADO'} vale nulo para ella y {@code DESC} pone los nulos primero, de ahí el {@code COALESCE}.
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
