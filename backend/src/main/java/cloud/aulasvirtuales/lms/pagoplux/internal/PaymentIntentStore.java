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
 * Pedidos de pago ({@code payment_intent}, tabla global sin RLS; spec §4.2 y §4.5). Las transiciones de estado que la liquidación decide
 * fuera de toda transacción ({@link #startSettling}, {@link #markPaid}, {@link #markReview}) son una transacción corta propia
 * ({@code REQUIRES_NEW}, como {@code PayPalEventStore}): quedan firmes aunque la transacción del llamador se deshaga después, p. ej. con
 * el 409 que sigue a un reclamo repetido. El resto escribe con {@code REQUIRED}.
 */
@Component
public class PaymentIntentStore {

    /**
     * Class: Intent
     *
     * Una fila de {@code payment_intent}. {@code status} es uno de {@code PENDING}, {@code CLAIMED}, {@code SETTLING}, {@code PAID},
     * {@code EXPIRED} o {@code REVIEW}; {@code payerIdHash} es el HMAC de la identificación (nunca el número); {@code paymentRef} es el
     * {@code billing_payment.id} una vez pagado.
     */
    public record Intent(UUID id, UUID tenantId, UUID payerUserId, String purpose, String purposeRef, int amountCents, int base0Cents, int base12Cents,
                         String description, String payerIdHash, String status, String transactionId, UUID paymentRef, Instant expiresAt, Instant claimedAt,
                         Instant paidAt, Instant createdAt, Instant updatedAt, String note) { }

    /**
     * Enum: ClaimResult
     *
     * Resultado de reclamar un {@code id_transaccion} para un pedido.
     */
    public enum ClaimResult {
        /** El pedido pasó a {@code CLAIMED} con esa transacción. */
        CLAIMED,
        /** El pedido ya tenía esa misma transacción (reclamo repetido, o el aviso ya la había asignado): no se toca nada. */
        SAME_CLAIM,
        /** La transacción pertenece a otro pedido (spec §4.5: el servicio deja este pedido en {@code REVIEW} y responde 409). */
        TRANSACTION_TAKEN,
        /** El pedido no existe, o su estado o su transacción no admiten el reclamo. */
        NOT_CLAIMABLE
    }

    private static final String COLS = "id, tenant_id, payer_user_id, purpose, purpose_ref, amount_cents, base0_cents, base12_cents, description, payer_id_hash,"
            + " status, transaction_id, payment_ref, expires_at, claimed_at, paid_at, created_at, updated_at, note";
    /**
     * Constant: MATCH_WINDOW
     *
     * Cuánto antes del pago pudo crearse el pedido que se casa sin reclamo (spec §4.5).
     */
    private static final Duration MATCH_WINDOW = Duration.ofHours(24);
    /**
     * Pedidos con que se puede casar un aviso (spec §4.5): abiertos (los estados que acepta {@link #assignTransaction}), sin transacción o
     * con la del propio aviso, del mismo monto, creados antes del pago y no más de {@link #MATCH_WINDOW} antes. Una sola definición para el
     * casado automático ({@link #candidates}, que además exige la identificación) y para la bandeja ({@link #inboxCandidates}).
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
     * Alta del pedido con el estado y las fechas que trae el registro; sin {@code createdAt}/{@code updatedAt} rigen los valores por defecto de la tabla.
     *
     * Parameters:
     *
     *    i - El pedido a guardar.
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
     * Reclama el {@code id_transaccion} para el pedido (spec §4.5): lo asigna si el pedido sigue {@code PENDING} o {@code EXPIRED} y aún no
     * tiene transacción. Un {@code id_transaccion} pertenece a un solo pedido: si ya es de otro, {@code TRANSACTION_TAKEN}; si es de este
     * mismo pedido (en cualquier estado, incluso ya pagado), {@code SAME_CLAIM}. Los reclamos de una misma transacción se serializan con un
     * cerrojo de aviso de la base, de modo que el perdedor de una carrera recibe {@code TRANSACTION_TAKEN} y no un fallo del índice único.
     * Una transacción nula o en blanco es un error del llamador ({@link IllegalArgumentException}; el servicio responde antes 422).
     *
     * Parameters:
     *
     *    id            - Pedido que reclama.
     *    transactionId - {@code id_transaccion} de PagoPlux.
     *
     * Returns:
     *
     *    {@code CLAIMED}, {@code SAME_CLAIM}, {@code TRANSACTION_TAKEN} o {@code NOT_CLAIMABLE}.
     *
     * Throws:
     *
     *    IllegalArgumentException - Si la transacción es nula o está en blanco.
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
     * Asigna el {@code id_transaccion} de un aviso a un pedido que aún no tiene ninguno, sin reclamo del navegador: el casado automático
     * (spec §4.5) y la vinculación desde la bandeja del portal. Acepta {@code PENDING} (pasa a {@code CLAIMED}, así un pedido con
     * transacción ya no caduca), {@code CLAIMED} sin transacción, {@code EXPIRED} y {@code REVIEW} (estos conservan su estado: liquidarlos es
     * decisión del servicio). Mismas respuestas y mismo cerrojo que {@link #claim}: {@code CLAIMED} si la asignó, {@code SAME_CLAIM} si ya era
     * suya, {@code TRANSACTION_TAKEN} si es de otro pedido y {@code NOT_CLAIMABLE} si el pedido no existe, ya tiene otra o se está liquidando
     * o está pagado.
     *
     * Parameters:
     *
     *    id            - Pedido al que se asigna.
     *    transactionId - {@code id_transaccion} del aviso.
     *
     * Returns:
     *
     *    El mismo {@link ClaimResult} que {@link #claim}.
     *
     * Throws:
     *
     *    IllegalArgumentException - Si la transacción es nula o está en blanco.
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
     * Serializa las asignaciones de una misma transacción con un cerrojo de aviso de la transacción en curso (el perdedor de una carrera
     * ve al ganador y no choca con el índice único) y responde si ya tiene dueño. Una transacción vacía es un error del llamador.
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
     * Quien obtiene {@code true} es el único que liquida el pedido (spec §4.5): pasa a {@code SETTLING} desde un estado abierto, incluidos
     * {@code EXPIRED} y {@code REVIEW} (el dinero recibido siempre se asienta). Ya {@code SETTLING} o {@code PAID} devuelve {@code false}.
     *
     * Parameters:
     *
     *    id - Pedido a liquidar.
     *
     * Returns:
     *
     *    Verdadero si este llamador obtuvo el derecho a liquidar.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean startSettling(UUID id) {
        return jdbc.sql("UPDATE payment_intent SET status = 'SETTLING', updated_at = now() WHERE id = :id AND status IN ('PENDING','CLAIMED','EXPIRED','REVIEW')")
                .param("id", id).update() == 1;
    }

    /**
     * Function: markPaid
     *
     * {@code SETTLING → PAID} con el pago resultante; {@code false} si el pedido no estaba en liquidación. La nota se conserva como historial.
     *
     * Parameters:
     *
     *    id         - Pedido liquidado.
     *    paymentRef - {@code billing_payment.id} que devolvió {@code fulfill}.
     *    paidAt     - Hora del pago.
     *
     * Returns:
     *
     *    Verdadero si el pedido estaba en {@code SETTLING}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markPaid(UUID id, UUID paymentRef, Instant paidAt) {
        return jdbc.sql("UPDATE payment_intent SET status = 'PAID', payment_ref = :payment, paid_at = :paid, updated_at = now() WHERE id = :id AND status = 'SETTLING'")
                .param("id", id).param("payment", paymentRef).param("paid", odt(paidAt)).update() == 1;
    }

    /**
     * Function: markReview
     *
     * Pasa a revisión con el motivo; conserva el {@code id_transaccion} (un aviso válido posterior aún puede liquidarlo). Nunca deshace un
     * pedido {@code SETTLING} o {@code PAID}: ahí no hace nada.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markReview(UUID id, String note) {
        jdbc.sql("UPDATE payment_intent SET status = 'REVIEW', note = CAST(:note AS text), updated_at = now() WHERE id = :id AND status IN ('PENDING','CLAIMED','EXPIRED','REVIEW')")
                .param("id", id).param("note", note).update();
    }

    /**
     * Constant: MANUAL_REVIEW_PREFIX
     *
     * Prefijo de la nota que deja {@link #sendClaimedToReview}: una revisión que pidió una persona de la plataforma, no un desajuste automático.
     */
    public static final String MANUAL_REVIEW_PREFIX = "REVISIÓN MANUAL: ";

    /**
     * Function: sendClaimedToReview
     *
     * «Enviar a revisión» desde la bandeja (ola 2, R6): un pedido {@code CLAIMED} reclamado antes de {@code claimedBefore} (la misma
     * condición con que {@link #stuck} lo lista: el reclamo o, sin él, la creación) pasa a {@code REVIEW} con la nota que escribió la
     * persona precedida de {@value #MANUAL_REVIEW_PREFIX}. Un solo {@code UPDATE} condicional: si el aviso llega justo antes y el pedido ya
     * está {@code SETTLING} o {@code PAID}, o aún no cumple el plazo, o ya está en revisión, no toca nada y devuelve {@code false}; nunca
     * degrada una liquidación. Conserva el {@code id_transaccion} y el reclamo: un aviso {@code PAGADO} posterior aún lo liquida
     * ({@link #startSettling} admite {@code REVIEW}), y desde revisión se puede liberar la transacción ({@link #releaseTransaction}). Al
     * salir de {@code CLAIMED} deja de bloquear nuevos pagos de su referencia ({@link #inProgress}).
     *
     * Parameters:
     *
     *    id            - Pedido {@code CLAIMED}.
     *    claimedBefore - Solo pasa si se reclamó antes de este instante.
     *    note          - Nota de la persona; se guarda con el prefijo {@value #MANUAL_REVIEW_PREFIX}.
     *
     * Returns:
     *
     *    Verdadero si el pedido pasó a {@code REVIEW}.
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
     * Anota el último error de una liquidación a medias sin cambiar el estado (sigue {@code SETTLING} para el reintento). Solo la clase
     * de la excepción, nunca su mensaje: podría llevar datos. No toca un pedido en otro estado.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void noteSettling(UUID id, String note) {
        jdbc.sql("UPDATE payment_intent SET note = CAST(:note AS text), updated_at = now() WHERE id = :id AND status = 'SETTLING'")
                .param("id", id).param("note", note).update();
    }

    /**
     * Function: reviewSettling
     *
     * {@code SETTLING → REVIEW} cuando el consumidor rechazó el efecto con un conflicto de negocio permanente (spec §4.5, Ruling 9): el
     * dinero está recibido y decide una persona desde la bandeja. {@code note} es solo el código del error. Conserva la transacción.
     * {@code false} si el pedido no estaba en liquidación. Distinto de {@link #markReview}, que nunca degrada un {@code SETTLING}.
     *
     * Parameters:
     *
     *    id   - Pedido en liquidación.
     *    note - Código del error del consumidor.
     *
     * Returns:
     *
     *    Verdadero si estaba en {@code SETTLING} y pasó a {@code REVIEW}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reviewSettling(UUID id, String note) {
        return jdbc.sql("UPDATE payment_intent SET status = 'REVIEW', note = CAST(:note AS text), updated_at = now() WHERE id = :id AND status = 'SETTLING'")
                .param("id", id).param("note", note).update() == 1;
    }

    /**
     * Function: retakeSettling
     *
     * Retoma un {@code SETTLING} sin movimiento desde antes de {@code olderThan} para reintentar su liquidación: quien obtiene {@code true}
     * reintenta, y como renueva {@code updated_at}, un segundo reintento simultáneo no lo vuelve a tomar.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean retakeSettling(UUID id, Instant olderThan) {
        return jdbc.sql("UPDATE payment_intent SET updated_at = now() WHERE id = :id AND status = 'SETTLING' AND updated_at < :older")
                .param("id", id).param("older", odt(olderThan)).update() == 1;
    }

    /**
     * Function: expireOlderThan
     *
     * Caduca los {@code PENDING} cuyo plazo ya venció (un pedido reclamado o en liquidación espera su aviso). Devuelve cuántos.
     *
     * Parameters:
     *
     *    now - Instante de referencia: caducan los de {@code expires_at} menor o igual.
     *
     * Returns:
     *
     *    Cuántos pedidos pasaron a {@code EXPIRED}.
     */
    @Transactional
    public int expireOlderThan(Instant now) {
        return jdbc.sql("UPDATE payment_intent SET status = 'EXPIRED', updated_at = now() WHERE status = 'PENDING' AND expires_at <= :now").param("now", odt(now)).update();
    }

    /**
     * Function: stuckSettling
     *
     * Los {@code SETTLING} sin movimiento desde antes de {@code olderThan}: la liquidación quedó a medias y hay que reintentarla.
     */
    @Transactional(readOnly = true)
    public List<Intent> stuckSettling(Instant olderThan) {
        return jdbc.sql("SELECT " + COLS + " FROM payment_intent WHERE status = 'SETTLING' AND updated_at < :older ORDER BY updated_at").param("older", odt(olderThan))
                .query(PaymentIntentStore::map).list();
    }

    /**
     * Function: candidates
     *
     * Los pedidos con que casar un aviso sin reclamo (spec §4.5): mismo monto e identificación, creados antes del pago y no más de 24 h
     * antes, en toda la base (sin filtrar por institución: dos instituciones con el mismo pagador e importe son una ambigüedad real), sin
     * transacción o con la de este mismo aviso, en {@code PENDING}, {@code CLAIMED}, {@code EXPIRED} o {@code REVIEW}. El conjunto es
     * monótono: caducar o pasar a revisión no saca a un pedido de él; solo sale el que tomó OTRA transacción (o se liquida, con ella). Así un
     * aviso ambiguo nunca se vuelve casable porque otro candidato caducó (el reintento y las repeticiones lo reevalúan durante 24 h). Solo el
     * servicio decide si hay uno solo.
     *
     * Parameters:
     *
     *    amountCents   - Monto del aviso en centavos.
     *    payerIdHash   - HMAC de la identificación del aviso.
     *    paidAt        - Hora del pago.
     *    transactionId - Transacción del aviso.
     *
     * Returns:
     *
     *    Los candidatos, el más antiguo primero.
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
     * Los pedidos que la bandeja del portal ofrece para vincular un aviso sin casar: los mismos que {@link #candidates} pero de cualquier
     * pagador (el superadministrador decide la identificación), el más reciente primero y a lo sumo {@code limit}.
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
     * Pedidos atascados para la bandeja (solo lectura): {@code CLAIMED} reclamados antes de {@code claimedBefore} (el aviso no llega y un
     * pedido reclamado no caduca) y {@code SETTLING} reclamados (o creados, si no tienen reclamo) antes de {@code settlingBefore} (la
     * liquidación falla una y otra vez; el reintento renueva {@code updated_at}, así que no sirve de referencia). El más antiguo primero.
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
     * Como {@link #createdLastHour} pero de un solo {@code (propósito, referencia)} de la institución: el tope por referencia.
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
     * El pedido en curso más reciente de un {@code (propósito, referencia)} de la institución: {@code CLAIMED} o {@code SETTLING}, creado
     * dentro de la ventana de casado ({@link #MATCH_WINDOW}, 24 h). {@code PENDING} no cuenta (un Paybox cerrado sin pagar se reintenta) y
     * un reclamado más antiguo tampoco (aparece en {@link #stuck}). Solo lectura: no toca ningún tope.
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
     * Instantes de creación (más antiguo primero, hasta {@code limit}) de los pedidos de la institución con alguno de esos propósitos en la
     * última hora: el tope por institución y hora cuenta filas, así vale entre réplicas (como el de checkouts de PayPal).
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
     * Nota que deja {@link #releaseTransaction} en el pedido liberado.
     */
    public static final String RELEASED_NOTE = "RELEASED";

    /**
     * Function: releaseTransaction
     *
     * Libera desde la bandeja la transacción de un pedido en {@code REVIEW} (reclamo ajeno: tomó el {@code id_transaccion} de otro
     * pagador y el aviso se cerró en revisión con él). En UNA transacción propia: el pedido pierde la transacción y sigue {@code REVIEW}
     * con la nota {@value #RELEASED_NOTE}, y los avisos {@code PAGADO} de esa transacción casados con él se reabren ({@code processed_at} e
     * {@code intent_id} nulos) para volver a la bandeja sin casar; los de otro estado quedan cerrados (no son dinero que vincular). Atómico a propósito: liberar el pedido sin reabrir el aviso lo dejaría
     * cerrado y casado con un pedido que ya no tiene su transacción, sin forma de vincularlo. Nunca toca un pedido {@code SETTLING} ni
     * {@code PAID}. Devuelve la transacción liberada; vacío si el pedido no existe, no está en {@code REVIEW} o no tiene transacción.
     *
     * Parameters:
     *
     *    id - Pedido en revisión.
     *
     * Returns:
     *
     *    La transacción liberada, o vacío.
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
     * Bandeja de revisión: lo último que cambió primero.
     */
    @Transactional(readOnly = true)
    public List<Intent> inReview(int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM payment_intent WHERE status = 'REVIEW' ORDER BY updated_at DESC LIMIT :limit").param("limit", limit)
                .query(PaymentIntentStore::map).list();
    }
}
