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
 * Avisos recibidos del procesador ({@code pagoplux_event}, tabla global sin {@code tenant_id}; spec §4.3). El aviso no trae id de evento:
 * {@code UNIQUE (transaction_id, state)} es la idempotencia. Nunca guarda el cuerpo crudo ni la identificación en claro. Cada escritura es
 * una transacción corta propia (como {@code PayPalEventStore}): la fila existe aunque el procesamiento falle después y el webhook
 * responda 500.
 */
@Component
public class PagoPluxEventStore {

    /**
     * Class: Event
     *
     * Una fila de {@code pagoplux_event}: el aviso del procesador con su importe, el HMAC de la identificación ({@code clientIdHash}), el pedido
     * con el que se casó ({@code intentId}, nulo si está sin casar) y su cierre ({@code processedAt} y {@code note}). {@code paidAt} es la
     * {@code fecha} del aviso, nula si no se pudo leer; {@code receivedAt} es la hora de recepción.
     */
    public record Event(UUID id, String transactionId, String state, int amountCents, String clientIdHash, String cardIssuer, String cardType, String tipoPago,
                        String voucher, Instant paidAt, Instant receivedAt, UUID intentId, Instant processedAt, String note) {
        /**
         * Function: registeredManually
         *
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

    /**
     * Function: insertIfAbsent
     *
     * {@code true} si el aviso es nuevo; la repetición de un mismo (id_transaccion, estado) no inserta ni modifica nada. Sin {@code receivedAt} rige {@code now()}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean insertIfAbsent(Event e) { return insert(e); }

    /**
     * Function: insert
     *
     * El {@code INSERT} de {@link #insertIfAbsent}, sin transacción propia: lo reutiliza {@link #registerFromQuarantine} dentro de la suya.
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
     * El aviso de una transacción con un estado dado (la clave de idempotencia {@code (id_transaccion, estado)}).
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

    /**
     * Function: link
     *
     * Casa el aviso con el pedido (queda constancia aunque el pedido no llegue a liquidarse). {@code true} si el aviso existía y quedó casado;
     * {@code false} si ya no existe (p. ej. {@link #annulRegistered} lo borró mientras tanto): el llamador no debe seguir adelante con un aviso
     * que ya no está. Anular y casar se serializan en el bloqueo de la fila del aviso.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean link(UUID eventId, UUID intentId) {
        return jdbc.sql("UPDATE pagoplux_event SET intent_id = :intent WHERE id = :id").param("id", eventId).param("intent", intentId).update() == 1;
    }

    /**
     * Function: markProcessed
     *
     * Cierra el aviso: {@code processed_at = now()} y la nota (puede ser nula) con el desenlace.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markProcessed(UUID eventId, String note) {
        jdbc.sql("UPDATE pagoplux_event SET processed_at = now(), note = CAST(:note AS text) WHERE id = :id").param("id", eventId).param("note", note).update();
    }

    /**
     * Constant: DISCARDED_PREFIX
     *
     * Prefijo de la nota de un aviso descartado desde la bandeja.
     */
    public static final String DISCARDED_PREFIX = "DESCARTADO: ";

    /**
     * Constant: REGISTERED_PREFIX
     *
     * Prefijo de la nota de un aviso registrado a mano desde la cuarentena (ola 2, R1); {@link Event#registeredManually} lo reconoce por él.
     */
    public static final String REGISTERED_PREFIX = "REGISTRADO: ";

    /** Un aviso de la bandeja: sin pedido y sin cerrar. La misma condición para listarla ({@link #unmatched}) y para descartar ({@link #discard}). */
    private static final String IN_INBOX = "intent_id IS NULL AND processed_at IS NULL";

    /** Lo que {@link #discard} añade a {@link #IN_INBOX}: que no sea un aviso registrado a mano ({@value #REGISTERED_PREFIX}); lleva el parámetro {@code registered}. */
    private static final String NOT_REGISTERED = "(note IS NULL OR NOT starts_with(note, CAST(:registered AS text)))";

    /**
     * Function: discard
     *
     * Descarta desde la bandeja: cierra el aviso con la nota del superadministrador ({@value #DISCARDED_PREFIX} + nota). Solo un aviso de
     * la bandeja (sin pedido y sin cerrar): uno casado o ya cerrado tiene su desenlace (pago, revisión, estado que no liquida o un
     * descarte anterior) y no se toca. Tampoco uno registrado a mano y aún abierto ({@value #REGISTERED_PREFIX}, ola 3 R3): descartarlo lo
     * cerraba con su clave {@code (id_transaccion, PAGADO)} ocupada y sin cobro aplicado, y el aviso real de esa transacción no se guardaba;
     * lo que corresponde es {@link #annulRegistered}. {@code false} si no existe o no puede descartarse (ya casado, ya cerrado o
     * registrado a mano y abierto): no dice cuál de las causas; quien necesite distinguir «no existe» (404) lo comprueba antes con
     * {@link #byId}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean discard(UUID eventId, String note) {
        return jdbc.sql("UPDATE pagoplux_event SET processed_at = now(), note = :note WHERE id = :id AND " + IN_INBOX + " AND " + NOT_REGISTERED)
                .param("id", eventId).param("note", DISCARDED_PREFIX + note).param("registered", REGISTERED_PREFIX).update() == 1;
    }

    /**
     * Function: unmatched
     *
     * Bandeja de avisos sin casar: sin pedido y sin cerrar, el último recibido primero.
     */
    @Transactional(readOnly = true)
    public List<Event> unmatched(int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM pagoplux_event WHERE " + IN_INBOX + " ORDER BY received_at DESC LIMIT :limit")
                .param("limit", limit).query(PagoPluxEventStore::map).list();
    }

    /**
     * Class: OtherState
     *
     * Un aviso guardado con estado distinto de {@value SettlementService#PAID_STATE} para la lista «Avisos con otro estado» de la bandeja.
     * Solo lo que la lista muestra: ni el hash de la identificación, ni el comprobante, ni la tarjeta, ni la nota. {@code intentStatus}: el
     * estado del pedido con que se casó, o nulo si no se casó (o el pedido ya no existe).
     */
    public record OtherState(UUID id, Instant receivedAt, String transactionId, String state, int amountCents, String intentStatus) { }

    /**
     * Function: otherStates
     *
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
     * Enum: Reason
     *
     * Motivo (código fijo) de un aviso autenticado pero inaceptable que va a cuarentena (ola 1, R1). {@link #UNKNOWN} es solo de lectura
     * (ola 2, R10): un motivo que la tabla guarda y esta versión no conoce (p. ej. el que escribió una versión posterior durante un
     * despliegue gradual) se lee como {@code UNKNOWN} en vez de romper toda la lista; nunca se guarda ({@link #quarantine} lo rechaza y el
     * {@code CHECK} de la tabla tampoco lo admite).
     */
    public enum Reason {
        EMPTY_BODY, BODY_TOO_LARGE, NOT_JSON, NOT_AN_OBJECT, INVALID_FIELDS, UNKNOWN;

        /**
         * Function: read
         *
         * El motivo que guarda la tabla como texto; {@link #UNKNOWN} (y no una excepción) si es nulo o no es de esta versión.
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
     * Una fila de cuarentena ({@code pagoplux_rejected_notice}). Sin el cuerpo ni valores libres: {@code transactionId} y {@code state},
     * si se pudieron leer, saneados; {@code failingFields}, los nombres de los campos que fallan (vacío si el cuerpo no llegó a leerse).
     */
    public record Quarantined(UUID id, Instant receivedAt, Reason reason, List<String> failingFields, String transactionId, String state, Integer amountCents,
                              int bodySize) { }

    /**
     * Constant: PINNED_STATE
     *
     * El estado ({@value}) de la fila de cuarentena que la bandeja fija arriba (ola 2, R7): un aviso de pago ilegible, dinero recibido que
     * nunca se aplicó. Es el estado exacto que el webhook guarda canonizado ({@link SettlementService#PAID_STATE}); un estado nulo no lo es.
     */
    public static final String PINNED_STATE = SettlementService.PAID_STATE;

    /**
     * Constant: QUARANTINE_MAX_STATE
     *
     * Topes de lo que se guarda de un aviso en cuarentena (los mismos que comprueba la tabla).
     */
    static final int QUARANTINE_MAX_STATE = 32;

    /**
     * Function: quarantine
     *
     * Guarda en cuarentena un aviso autenticado pero inaceptable, en su propia transacción corta. Sanea lo que recibe (aunque el llamador
     * ya lo haya hecho): {@code transactionId} y {@code state} quedan con solo {@code [A-Za-z0-9_ -]} y a lo sumo {@value TransactionIds#MAX}
     * y {@value #QUARANTINE_MAX_STATE} caracteres, o nulos si no queda nada; un importe no positivo no se guarda. No toca avisos ni pedidos.
     *
     * Parameters:
     *
     *    reason        - Motivo del rechazo; no puede ser {@link Reason#UNKNOWN}.
     *    failingFields - Nombres de los campos que fallan.
     *    transactionId - Id de transacción legible, si lo hay.
     *    state         - Estado legible, si lo hay.
     *    amountCents   - Importe legible, si lo hay.
     *    bodySize      - Tamaño del cuerpo en bytes.
     *
     * Returns:
     *
     *    El id de la fila.
     *
     * Throws:
     *
     *    IllegalArgumentException - Si {@code reason} es {@link Reason#UNKNOWN} (solo de lectura): antes de ejecutar SQL.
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
     * Desenlace de {@link #registerFromQuarantine}.
     */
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

    /**
     * Class: Registration
     *
     * {@code eventId}: el aviso creado ({@code REGISTERED}) o el que ya existía ({@code ALREADY_RECORDED}); nulo en los otros dos desenlaces.
     */
    public record Registration(RegisterOutcome outcome, UUID eventId) { }

    /**
     * Function: registerFromQuarantine
     *
     * «Registrar aviso» (ola 2, R1 a R4): convierte una fila de cuarentena sin resolver y con estado {@value SettlementService#PAID_STATE}
     * (dinero recibido que nunca se aplicó) en un aviso abierto y sin casar, que «Vincular a pedido» liquida. Todo en una sola transacción:
     * la fila se bloquea ({@code FOR UPDATE}) hasta el final, así que dos registros a la vez no crean dos avisos (el segundo la encuentra
     * ya resuelta); el aviso se inserta con {@code ON CONFLICT DO NOTHING} y la fila se marca resuelta en ambos casos.
     *
     * El aviso lleva el id y el importe que tecleó la persona, la nota con {@value #REGISTERED_PREFIX}, {@code paid_at} igual a la
     * recepción de la fila (la mejor aproximación del pago), {@code received_at} ahora y nada más: ni identificación, ni tarjeta, ni
     * comprobante, ni pedido; la liquidación automática lo ignora ({@link Event#registeredManually}). El llamador valida los tres datos.
     *
     * Con {@code REGISTERED} la fila guarda además el enlace al aviso que creó ({@code registered_event_id}, V63), que es lo que permite
     * {@link #annulRegistered}; con {@code ALREADY_RECORDED} no (el aviso es de otra entrega y anularlo no debe reabrir esta fila).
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
        // el enlace solo si esta fila CREÓ el aviso: en ALREADY_RECORDED el aviso es de otra entrega y anularlo no debe reabrir esta fila (ola 3, R7)
        jdbc.sql("UPDATE pagoplux_rejected_notice SET resolved_at = now(), registered_event_id = CAST(:event AS uuid) WHERE id = :id")
                .param("id", quarantineId).param("event", registration.outcome() == RegisterOutcome.REGISTERED ? registration.eventId() : null).update();
        return registration;
    }

    /**
     * Enum: AnnulOutcome
     *
     * Desenlace de {@link #annulRegistered}.
     */
    public enum AnnulOutcome {
        /** Se borró el aviso y se reabrió su fila de cuarentena. */
        ANNULLED,
        /** El aviso no existe (p. ej. otra persona lo anuló antes). */
        NOT_FOUND,
        /** El aviso existe pero no es uno registrado a mano que siga abierto y sin pedido: lo tiene casado, está cerrado o es un aviso real del webhook. */
        NOT_ANNULLABLE,
        /** Es un aviso registrado a mano y abierto, pero ninguna fila de cuarentena lo tiene enlazado (se registró con la imagen anterior a V63): no se toca. */
        NO_SOURCE
    }

    /**
     * Class: Annulment
     *
     * {@code quarantineId}: la fila de cuarentena que se reabrió; nulo salvo con {@link AnnulOutcome#ANNULLED}.
     */
    public record Annulment(AnnulOutcome outcome, UUID quarantineId) { }

    /**
     * Function: annulRegistered
     *
     * «Anular registro» (ola 3, R1, R2, R7 y R10): deshace un aviso que «Registrar aviso» creó, para registrarlo de nuevo con los datos
     * correctos (corregir es anular y registrar otra vez: el {@code id_transaccion} y el importe son la clave de idempotencia). Borra el
     * aviso y reabre la fila de cuarentena que lo creó ({@code resolved_at} y {@code registered_event_id} nulos), conservando su fecha de
     * recepción: vuelve a la bandeja fijada arriba. Todo en una sola transacción.
     *
     * Orden de bloqueos (R10), el mismo de {@link #registerFromQuarantine}: primero la fila de cuarentena que lo tiene enlazado
     * ({@code FOR UPDATE}; puede no haberla) y después el aviso ({@code FOR UPDATE}). Así dos anulaciones a la vez, o una anulación y un
     * registro, no cruzan bloqueos; y anular y casar ({@link #link}) se serializan en el bloqueo del aviso: o el aviso se borra y el
     * casado devuelve {@code false}, o el casado gana y aquí se ve {@code intent_id} ({@link AnnulOutcome#NOT_ANNULLABLE}); nunca un aviso
     * con pedido y la fila reabierta. La fila se reabre ANTES de borrar el aviso: el {@code ON DELETE SET NULL} de la clave foránea
     * borraría el enlace. El {@code DELETE} repite las condiciones por si el aviso cambiara entre la lectura y el borrado.
     *
     * Solo se reabre la fila enlazada: una fila de un reintento de la misma transacción, resuelta como {@code ALREADY_RECORDED}, no
     * tiene enlace y sigue resuelta (R7). Los desenlaces se comprueban por este orden: aviso inexistente, aviso no anulable, y por último
     * sin fila de origen (R2).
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
        // con el aviso bloqueado no puede ocurrir; si ocurriera, deshacer la reapertura de la fila antes que dejarla reabierta con su aviso vivo
        if (deleted != 1) throw new IllegalStateException("No se pudo borrar el aviso registrado " + eventId + " que se había comprobado anulable");
        return new Annulment(AnnulOutcome.ANNULLED, quarantineId);
    }

    /**
     * Enum: QuarantineDiscard
     *
     * Desenlace de {@link #discardQuarantine}.
     */
    public enum QuarantineDiscard {
        /** La fila quedó resuelta con la nota. */
        DISCARDED,
        /** La fila de cuarentena no existe. */
        NOT_FOUND,
        /** La fila ya estaba resuelta (registrada, descartada o cerrada a mano): no se toca ni se pisa su nota. */
        ALREADY_RESOLVED
    }

    /**
     * Function: discardQuarantine
     *
     * «Descartar fila de cuarentena» (ola 3, R4): cierra con una nota una fila sin resolver que no corresponde a un cobro real. De cualquier
     * estado ({@code PAGADO}, otro o nulo) y motivo. Una sola sentencia condicional ({@code resolved_at IS NULL}): dos descartes a la vez
     * cierran la fila una vez y el segundo la encuentra resuelta. Nunca crea un aviso ni toca pedidos. Si no actualizó nada, una lectura
     * distingue {@code NOT_FOUND} de {@code ALREADY_RESOLVED}. La nota (1 a 500 caracteres, sin control) la valida el llamador; aquí solo se
     * rechaza la ausente o vacía (si no, la fila quedaría resuelta sin rastro) y el {@code CHECK} de la tabla pone el tope. Es texto libre de una persona: solo se guarda, no se expone.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public QuarantineDiscard discardQuarantine(UUID quarantineId, String note) {
        // sin nota la fila quedaría resuelta sin dejar rastro de por qué (el CHECK admite nulo): se rechaza antes de ejecutar SQL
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
