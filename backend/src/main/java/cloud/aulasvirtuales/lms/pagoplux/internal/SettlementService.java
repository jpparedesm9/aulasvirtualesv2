package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.PaidIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.IntentView;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Annulment;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Registration;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: SettlementService
 *
 * Casa los avisos de PagoPlux con los pedidos y los liquida (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.4 y §4.5). El
 * reclamo del navegador ({@link #claim}) y el aviso del procesador ({@link #onEvent}) llegan en cualquier orden y liquida el segundo: cada
 * uno deja su parte firme (la transacción asignada al pedido, el aviso guardado) antes de buscar la del otro, así que al menos uno de los
 * dos ve al otro; si los dos se ven, {@link PaymentIntentStore#startSettling} deja pasar a uno solo. El navegador nunca concede acceso:
 * solo un aviso {@code PAGADO} con el monto del pedido (y su identificación, si {@code app.pagoplux.require-identification-match}) liquida.
 *
 * *Sin transacción exterior* ({@code NEVER}): los consumidores ({@code membership}) abren la suya con el contexto de RLS de la
 * institución, y cada paso del almacén es una transacción corta propia. Liquidar: (1) {@code startSettling}; (2) {@code fulfill} del
 * consumidor, fuera de toda transacción; (3) {@code markPaid} y cierre del aviso. Si {@code fulfill} lanza un {@code DomainException}
 * 4xx (conflicto de negocio permanente, Ruling 9), el pedido pasa a {@code REVIEW} con el código como nota, el aviso se cierra y el
 * llamador sigue por el camino normal (webhook 200), sin reintentos. Cualquier otro fallo es transitorio: el pedido queda
 * {@code SETTLING} con la clase de la excepción como nota y la excepción sube (el webhook responde 500 y PagoPlux reintenta);
 * {@link #retryStuck} lo completa después. Todo es idempotente y se puede repetir: el aviso cerrado no se reprocesa y {@code fulfill} lo
 * es por {@code (provider, external_ref)}.
 */
@Service
@Transactional(propagation = Propagation.NEVER)
public class SettlementService {
    private static final Logger log = LoggerFactory.getLogger(SettlementService.class);

    /** Único estado del aviso que liquida (spec §4.5); se compara sin espacios alrededor y sin distinguir mayúsculas ({@link #isPaid}). */
    static final String PAID_STATE = "PAGADO";
    /** Del estado de un aviso que no liquida, el log lleva a lo sumo esto y solo {@code [A-Za-z0-9_ -]} (lo envía el procesador). */
    private static final int MAX_STATE_IN_LOG = 32;
    /** Candidatos que la bandeja ofrece para vincular cada aviso sin casar. */
    static final int INBOX_CANDIDATES = 20;
    /** Hasta cuándo se reintenta un aviso sin cerrar (la misma ventana que el casado sin reclamo). */
    private static final Duration RETRY_WINDOW = Duration.ofHours(24);
    /** Avisos sin cerrar que reintenta cada pasada. */
    private static final int RETRY_BATCH = 100;
    /** Del estado de un aviso que no liquida se anota a lo sumo esto (lo envía el procesador). */
    private static final int MAX_STATE_IN_NOTE = 40;

    /**
     * Class: Settlement
     *
     * Resultado de vincular un aviso a un pedido desde la bandeja del portal: el estado en que quedó el pedido.
     */
    public record Settlement(UUID intentId, UUID eventId, String status) { }

    private final PaymentIntentStore intents;
    private final PagoPluxEventStore events;
    private final ObjectProvider<PaymentPurposeHandler> handlers;
    private final PagoPluxProperties props;

    SettlementService(PaymentIntentStore intents, PagoPluxEventStore events, ObjectProvider<PaymentPurposeHandler> handlers, PagoPluxProperties props) {
        this.intents = intents;
        this.events = events;
        this.handlers = handlers;
        this.props = props;
    }

    /**
     * Function: claim
     *
     * Reclamo del navegador tras pagar ({@code onAuthorize}): asigna el {@code id_transaccion} al pedido y, si el aviso ya llegó, liquida.
     * 422 sin transacción; 404 si el pedido no existe o es de otra institución (no se distinguen); 409 si la transacción ya es de otro
     * pedido (este queda en {@code REVIEW}; el dueño no se toca) o si el pedido no admite el reclamo (ya tiene otra transacción, o se
     * está liquidando o está pagado con otra). Un reclamo repetido es inocuo. Si la liquidación falla aquí, el pedido queda {@code SETTLING}
     * para el reintento y se responde su estado: el navegador solo consulta.
     *
     * Parameters:
     *
     *    tenantId      - Institución del solicitante; el pedido debe pertenecerle.
     *    intentId      - Pedido de pago que reclama.
     *    transactionId - {@code id_transaccion} de PagoPlux, normalizado con {@link TransactionIds#normalize}.
     *
     * Returns:
     *
     *    La vista del pedido con su estado actual.
     *
     * Throws:
     *
     *    DomainException - 422 si falta la transacción; 404 si el pedido no existe o es de otra institución; 409 si la transacción es de
     *    otro pedido o el pedido no admite el reclamo.
     */
    public IntentView claim(UUID tenantId, UUID intentId, String transactionId) {
        String tx = TransactionIds.normalize(transactionId);
        if (tx == null) throw new DomainException(ErrorCode.VALIDATION, "transactionId");
        intents.byId(intentId).filter(i -> i.tenantId().equals(tenantId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        switch (intents.claim(intentId, tx)) {
            case TRANSACTION_TAKEN -> {
                intents.markReview(intentId, "El id_transaccion reclamado ya pertenece a otro pedido");
                log.warn("Pedido PagoPlux {}: reclamó una transacción de otro pedido; queda en revisión", intentId);
                throw new DomainException(ErrorCode.CONFLICT);
            }
            case NOT_CLAIMABLE -> throw new DomainException(ErrorCode.CONFLICT);
            case CLAIMED, SAME_CLAIM -> settleWithStoredNotice(tx);
        }
        return view(intentId);
    }

    /**
     * Function: onEvent
     *
     * Un aviso guardado ({@code pagoplux_event.id}), nuevo o repetido sin cerrar: lo casa con el pedido dueño de su transacción o, sin
     * dueño, con el único candidato (spec §4.5), y liquida. Un aviso ya cerrado o inexistente no hace nada. Un conflicto permanente del consumidor lo deja en revisión sin error; si
     * {@code fulfill} falla de otro modo, la
     * excepción sube.
     *
     * Parameters:
     *
     *    eventId - Id del aviso guardado.
     *
     * Throws:
     *
     *    RuntimeException - Si {@code fulfill} falla de forma transitoria: el pedido queda {@code SETTLING} y el webhook responde 500.
     */
    public void onEvent(UUID eventId) {
        Optional<Event> e = events.byId(eventId);
        if (e.isEmpty()) {
            log.warn("Aviso PagoPlux {} inexistente: nada que liquidar", eventId);
            return;
        }
        process(e.get());
    }

    /**
     * Function: retryStuck
     *
     * Reintento de la tarea programada: completa los pedidos {@code SETTLING} sin movimiento desde hace {@code settling-retry-after} (su
     * {@code fulfill} falló o la réplica cayó a medias) y reprocesa los avisos guardados y sin cerrar de esa antigüedad (de las últimas
     * 24 h), incluidos los que quedaron sin casar. El fallo de uno se registra (solo la clase) y no detiene el resto.
     */
    public void retryStuck() {
        Instant now = Instant.now();
        Instant older = now.minus(props.settlingRetryAfter());
        for (Intent i : intents.stuckSettling(older)) {
            try {
                if (!intents.retakeSettling(i.id(), older)) continue;   // otro reintento lo acaba de tomar
                Optional<Event> e = i.transactionId() == null ? Optional.empty() : events.byTransaction(i.transactionId(), PAID_STATE);
                if (e.isEmpty()) {
                    intents.noteSettling(i.id(), "Sin aviso " + PAID_STATE + " para su transacción");
                    log.warn("Pedido PagoPlux {} en liquidación sin aviso {}: requiere revisión", i.id(), PAID_STATE);
                    continue;
                }
                fulfill(i, e.get());
            } catch (RuntimeException ex) {
                log.warn("Reintento de la liquidación del pedido PagoPlux {} fallido ({})", i.id(), ex.getClass().getSimpleName());
            }
        }
        for (Event e : events.unprocessed(older, now.minus(RETRY_WINDOW), RETRY_BATCH)) {
            try {
                process(e);
            } catch (RuntimeException ex) {
                log.warn("Reintento del aviso PagoPlux {} fallido ({})", e.id(), ex.getClass().getSimpleName());
            }
        }
    }

    /**
     * Function: linkFromInbox
     *
     * Vincular a pedido desde la bandeja del portal (spec §8): un aviso {@code PAGADO} sin casar (o ya casado con este mismo pedido) se
     * asigna al pedido y se liquida. Revalida el monto; 404 si falta el aviso o el pedido; 409 si el aviso no es {@code PAGADO}, el monto
     * difiere, el aviso ya es de otro pedido o la transacción no se puede asignar. La identificación no se vuelve a exigir: la decide el
     * superadministrador ({@code actor}, que el controlador audita). Si {@code fulfill} falla, la excepción sube y el pedido queda
     * {@code SETTLING} para el reintento.
     *
     * Contra «Anular registro» (ola 3, R6): el casado ({@link PagoPluxEventStore#link}) devuelve {@code false} si el aviso ya no existe
     * porque otra persona lo anuló entre su lectura y este punto, y entonces es 409 *antes de liquidar nada*: jamás se liquida
     * desde un aviso borrado. Residual aceptado: el pedido ya tiene la transacción asignada y queda {@code CLAIMED} (aparece en «Pedidos
     * atascados»; «Enviar a revisión» y «Liberar» lo resuelven).
     *
     * Parameters:
     *
     *    eventId  - Aviso {@code PAGADO} de la bandeja.
     *    intentId - Pedido con el que se vincula.
     *    actor    - Superadministrador que decide; solo se registra su id.
     *
     * Returns:
     *
     *    El pedido, el aviso y el estado en que quedó el pedido.
     *
     * Throws:
     *
     *    DomainException - 404 si falta el aviso o el pedido; 409 si el aviso no es {@code PAGADO}, el monto difiere, el aviso ya es de
     *    otro pedido o la transacción no se puede asignar.
     */
    public Settlement linkFromInbox(UUID eventId, UUID intentId, UUID actor) {
        Event e = events.byId(eventId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        Intent i = intents.byId(intentId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!isPaid(e.state()) || e.amountCents() != i.amountCents()) throw new DomainException(ErrorCode.CONFLICT);
        if (e.intentId() != null && !e.intentId().equals(intentId)) throw new DomainException(ErrorCode.CONFLICT);
        switch (intents.assignTransaction(intentId, e.transactionId())) {
            case TRANSACTION_TAKEN, NOT_CLAIMABLE -> throw new DomainException(ErrorCode.CONFLICT);
            case CLAIMED, SAME_CLAIM -> { }
        }
        if (!events.link(e.id(), intentId)) throw new DomainException(ErrorCode.CONFLICT);   // anulado mientras tanto (ola 3, R6): no se liquida
        log.info("Aviso PagoPlux {} vinculado al pedido {} desde la bandeja por {}", eventId, intentId, actor);
        settle(intents.byId(intentId).orElseThrow(), e, false);
        return new Settlement(intentId, eventId, intents.byId(intentId).orElseThrow().status());
    }

    /**
     * Function: discardFromInbox
     *
     * Descartar con nota desde la bandeja (spec §8): cierra el aviso sin liquidar nada. 404 si no existe; 409 si no se puede descartar,
     * sin tocarlo: no está en la bandeja (ya casado con un pedido o ya cerrado) o es un aviso registrado a mano y aún abierto (ola 3, R3:
     * cerrarlo dejaba su clave {@code (id_transaccion, PAGADO)} ocupada y sin cobro aplicado; ese se deshace con
     * {@link #annulRegisteredFromInbox}). El 404 sale de la lectura previa ({@code byId}); el 409 de que {@code discard} no actualizó nada,
     * sea cual sea la causa. La nota la valida el controlador; aquí no se registra (puede llevar texto libre).
     *
     * Parameters:
     *
     *    eventId - Aviso a descartar.
     *    note    - Nota ya validada por el controlador.
     *    actor   - Superadministrador que lo descarta.
     *
     * Throws:
     *
     *    DomainException - 404 si el aviso no existe; 409 si no se puede descartar.
     */
    public void discardFromInbox(UUID eventId, String note, UUID actor) {
        events.byId(eventId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!events.discard(eventId, note)) throw new DomainException(ErrorCode.CONFLICT);
        log.info("Aviso PagoPlux {} descartado desde la bandeja por {}", eventId, actor);
    }

    /**
     * Function: releaseFromInbox
     *
     * Liberar la transacción de un pedido en revisión (reclamo ajeno, ver {@link PaymentIntentStore#releaseTransaction}): el aviso vuelve
     * a la bandeja sin casar y se puede vincular al pedido correcto con {@link #linkFromInbox}. 404 si el pedido no existe; 409 si no
     * está en {@code REVIEW} o no tiene transacción (nunca libera uno en liquidación o pagado).
     *
     * Parameters:
     *
     *    intentId - Pedido en {@code REVIEW} cuya transacción se libera.
     *    actor    - Superadministrador que lo libera.
     *
     * Throws:
     *
     *    DomainException - 404 si el pedido no existe; 409 si no está en {@code REVIEW} o no tiene transacción.
     */
    public void releaseFromInbox(UUID intentId, UUID actor) {
        intents.byId(intentId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (intents.releaseTransaction(intentId).isEmpty()) throw new DomainException(ErrorCode.CONFLICT);
        log.info("Pedido PagoPlux {}: transacción liberada desde la bandeja por {}; su aviso vuelve sin casar", intentId, actor);
    }

    /**
     * Function: sendToReviewFromInbox
     *
     * «Enviar a revisión» desde la bandeja (ola 2, R6): un pedido {@code CLAIMED} atascado (reclamado hace más de
     * {@code app.pagoplux.stuck-claimed-after}, la misma condición con que la bandeja lo lista) pasa a {@code REVIEW} con la nota de la
     * persona ({@link PaymentIntentStore#sendClaimedToReview}); así deja de bloquear nuevos pagos de su referencia y ya se puede liberar su
     * transacción ({@link #releaseFromInbox}). 404 si el pedido no existe; 409 si no es un {@code CLAIMED} atascado: un {@code SETTLING}
     * o un {@code PAID} (el aviso llegó justo antes) nunca retroceden, y tampoco uno aún dentro del plazo o ya en revisión. Conserva la
     * transacción: un aviso {@code PAGADO} posterior aún lo liquida. La nota la valida el controlador; aquí no se registra (puede llevar
     * texto libre).
     *
     * Parameters:
     *
     *    intentId - Pedido {@code CLAIMED} atascado.
     *    note     - Nota de la persona, ya validada por el controlador.
     *    actor    - Superadministrador que decide.
     *
     * Throws:
     *
     *    DomainException - 404 si el pedido no existe; 409 si no es un {@code CLAIMED} atascado.
     */
    public void sendToReviewFromInbox(UUID intentId, String note, UUID actor) {
        intents.byId(intentId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!intents.sendClaimedToReview(intentId, Instant.now().minus(props.stuckClaimedAfter()), note)) throw new DomainException(ErrorCode.CONFLICT);
        log.info("Pedido PagoPlux {} enviado a revisión desde la bandeja por {}", intentId, actor);
    }

    /**
     * Function: registerFromQuarantine
     *
     * «Registrar aviso» desde la bandeja (ola 2): una fila de cuarentena {@code PAGADO} sin resolver se convierte en un aviso abierto y
     * sin casar ({@link PagoPluxEventStore#registerFromQuarantine}); liquidar sigue exigiendo {@link #linkFromInbox}. 404 si la fila no
     * existe; 409 si ya está resuelta o su estado no es {@code PAGADO}. Si ya había un aviso de esa transacción, no se duplica
     * ({@code ALREADY_RECORDED}). Los tres datos los valida el controlador; el log lleva solo ids (la nota y el importe son de la persona).
     *
     * Parameters:
     *
     *    quarantineId  - Fila de cuarentena {@code PAGADO} sin resolver.
     *    transactionId - Transacción del aviso que se crea.
     *    amountCents   - Importe en centavos.
     *    note          - Nota de la persona.
     *    actor         - Superadministrador que registra.
     *
     * Returns:
     *
     *    El resultado del registro ({@code REGISTERED} o {@code ALREADY_RECORDED}) y el id del aviso.
     *
     * Throws:
     *
     *    DomainException - 404 si la fila no existe; 409 si ya está resuelta o su estado no es {@code PAGADO}.
     */
    public Registration registerFromQuarantine(UUID quarantineId, String transactionId, int amountCents, String note, UUID actor) {
        Registration r = events.registerFromQuarantine(quarantineId, transactionId, amountCents, note);
        switch (r.outcome()) {
            case NOT_FOUND -> throw new DomainException(ErrorCode.NOT_FOUND);
            case NOT_REGISTRABLE -> throw new DomainException(ErrorCode.CONFLICT);
            case REGISTERED, ALREADY_RECORDED ->
                    log.info("Fila de cuarentena PagoPlux {} registrada como aviso {} por {} ({})", quarantineId, r.eventId(), actor, r.outcome());
        }
        return r;
    }

    /**
     * Function: annulRegisteredFromInbox
     *
     * «Anular registro» desde la bandeja (ola 3, R1, R2 y R7): deshace un aviso que «Registrar aviso» creó, borrándolo y reabriendo la fila
     * de cuarentena de la que salió ({@link PagoPluxEventStore#annulRegistered}), para registrarlo de nuevo con los datos correctos. 404
     * si el aviso no existe (también el que pierde la carrera contra otra anulación: ya no está); 409 si no se puede anular y sigue intacto:
     * lo tiene casado un pedido, está cerrado, es un aviso real del webhook, o no se encuentra su fila de origen (se registró con la imagen
     * anterior a V63; ahí vale la receta SQL de {@code docs/deploy.md} §54.9). Nunca liquida ni toca un pedido. El log lleva solo ids.
     *
     * Parameters:
     *
     *    eventId - Aviso registrado a mano que se anula.
     *    actor   - Superadministrador que anula.
     *
     * Returns:
     *
     *    El resultado de la anulación con la fila de cuarentena reabierta.
     *
     * Throws:
     *
     *    DomainException - 404 si el aviso no existe; 409 si no se puede anular.
     */
    public Annulment annulRegisteredFromInbox(UUID eventId, UUID actor) {
        Annulment a = events.annulRegistered(eventId);
        switch (a.outcome()) {
            case NOT_FOUND -> throw new DomainException(ErrorCode.NOT_FOUND);
            case NOT_ANNULLABLE, NO_SOURCE -> throw new DomainException(ErrorCode.CONFLICT);
            case ANNULLED -> log.info("Aviso PagoPlux {} registrado a mano anulado desde la bandeja por {}; su fila de cuarentena {} se reabre", eventId, actor,
                    a.quarantineId());
        }
        return a;
    }

    /**
     * Function: discardQuarantineFromInbox
     *
     * «Descartar fila de cuarentena» desde la bandeja (ola 3, R4): cierra con una nota una fila sin resolver que no corresponde a un cobro
     * real ({@link PagoPluxEventStore#discardQuarantine}); nunca crea un aviso ni toca pedidos. 404 si la fila no existe; 409 si ya estaba
     * resuelta (registrada, descartada o cerrada a mano: el segundo de dos operadores, o un doble clic), sin pisar su nota. La nota
     * (1 a 500 caracteres, sin control) la valida el controlador ANTES de llamar aquí, también antes de buscar la fila; aquí no se registra
     * (es texto libre de una persona): el log lleva solo ids.
     *
     * Parameters:
     *
     *    quarantineId - Fila de cuarentena sin resolver.
     *    note         - Nota de 1 a 500 caracteres, ya validada.
     *    actor        - Superadministrador que descarta.
     *
     * Throws:
     *
     *    DomainException - 404 si la fila no existe; 409 si ya estaba resuelta.
     */
    public void discardQuarantineFromInbox(UUID quarantineId, String note, UUID actor) {
        switch (events.discardQuarantine(quarantineId, note)) {
            case NOT_FOUND -> throw new DomainException(ErrorCode.NOT_FOUND);
            case ALREADY_RESOLVED -> throw new DomainException(ErrorCode.CONFLICT);
            case DISCARDED -> log.info("Fila de cuarentena PagoPlux {} descartada desde la bandeja por {}", quarantineId, actor);
        }
    }

    /**
     * Function: inboxCandidates
     *
     * Pedidos que la bandeja ofrece para vincular un aviso sin casar (spec §8): los del casado automático ({@link
     * PaymentIntentStore#inboxCandidates}: mismo monto, abiertos, sin otra transacción, creados antes del pago y dentro de su ventana) sin
     * exigir la identificación, que decide el superadministrador; a lo sumo {@value #INBOX_CANDIDATES}, el más reciente primero.
     *
     * Parameters:
     *
     *    e - Aviso sin casar.
     *
     * Returns:
     *
     *    Los pedidos candidatos.
     */
    public List<Intent> inboxCandidates(Event e) {
        return intents.inboxCandidates(e.amountCents(), paidAt(e), e.transactionId(), INBOX_CANDIDATES);
    }

    /**
     * Function: isPaid
     *
     * ¿Es el estado de éxito? Sin espacios alrededor y sin distinguir mayúsculas.
     *
     * Parameters:
     *
     *    state - Estado del aviso tal como lo envió el procesador.
     *
     * Returns:
     *
     *    Verdadero si es {@value #PAID_STATE}.
     */
    static boolean isPaid(String state) { return state != null && PAID_STATE.equalsIgnoreCase(state.strip()); }

    /**
     * Function: forLog
     *
     * El estado para el log: solo {@code [A-Za-z0-9_ -]} y a lo sumo {@value #MAX_STATE_IN_LOG} caracteres.
     *
     * Parameters:
     *
     *    state - Estado del aviso.
     *
     * Returns:
     *
     *    El estado saneado, o cadena vacía.
     */
    static String forLog(String state) {
        String clean = sanitized(state, MAX_STATE_IN_LOG);
        return clean == null ? "" : clean;
    }

    /**
     * Function: sanitized
     *
     * Un valor del procesador apto para el log o la cuarentena: solo {@code [A-Za-z0-9_ -]}, sin espacios alrededor y a lo sumo {@code max}
     * caracteres (recorre solo lo necesario: un valor de 10 000 caracteres no se copia entero); {@code null} si es nulo o no queda nada.
     *
     * Parameters:
     *
     *    raw - Valor enviado por el procesador.
     *    max - Máximo de caracteres a conservar.
     *
     * Returns:
     *
     *    El valor saneado, o {@code null}.
     */
    static String sanitized(String raw, int max) {
        if (raw == null) return null;
        StringBuilder out = new StringBuilder(Math.min(raw.length(), max));
        for (int i = 0; i < raw.length() && out.length() < max; i++) {
            char c = raw.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == ' ' || c == '-') out.append(c);
        }
        String clean = out.toString().strip();
        return clean.isEmpty() ? null : clean;
    }

    /**
     * Function: settleWithStoredNotice
     *
     * Tras un reclamo: si el aviso {@code PAGADO} de esa transacción ya está guardado y sin cerrar, lo procesa (el reclamo llegó segundo).
     */
    private void settleWithStoredNotice(String tx) {
        try {
            events.byTransaction(tx, PAID_STATE).filter(e -> e.processedAt() == null).ifPresent(this::process);
        } catch (RuntimeException ex) {
            // el pedido queda SETTLING (o como estaba) para el reintento; el navegador solo consulta su estado
            log.warn("Liquidación tras el reclamo de la transacción PagoPlux fallida ({})", ex.getClass().getSimpleName());
        }
    }

    private void process(Event e) {
        // «Registrar aviso» (ola 2, R1): el aviso que una persona creó desde la cuarentena no trae clientID, así que no hay con qué comprobar la
        // identificación, y el reintento o un reclamo posterior lo liquidarían (o lo mandarían a REVIEW) sin que nadie lo vea. Solo «Vincular a
        // pedido» lo liquida, y esa vía no pasa por aquí (la identificación la decide el superadministrador).
        if (e.registeredManually()) return;
        if (e.processedAt() != null) return;
        if (!isPaid(e.state())) {
            // el vocabulario real de estados se confirma con el sandbox (Task 17): un estado de éxito con otro texto no debe quedar solo en la nota
            log.warn("Aviso PagoPlux {} con estado «{}»: no liquida", e.id(), forLog(e.state()));
            intents.byTransactionId(e.transactionId()).ifPresent(i -> events.link(e.id(), i.id()));   // constancia, sin liquidar
            events.markProcessed(e.id(), "Estado " + abbreviate(e.state()) + ": no liquida");
            return;
        }
        Optional<Intent> owner = intents.byTransactionId(e.transactionId());
        if (owner.isEmpty()) owner = autoMatch(e);
        if (owner.isEmpty()) return;   // sin casar: queda en la bandeja (intent_id y processed_at nulos)
        Intent i = owner.get();
        if (!i.id().equals(e.intentId())) events.link(e.id(), i.id());
        settle(i, e, true);
    }

    /**
     * Function: autoMatch
     *
     * Casado sin reclamo (pestaña cerrada tras pagar): solo con exactamente un candidato ({@link PaymentIntentStore#candidates}: mismo
     * monto e identificación, creado antes del pago y no más de 24 h antes, sin otra transacción). El conjunto no se reduce porque un
     * candidato caduque o pase a revisión, así que reevaluarlo en el reintento o en una repetición nunca vuelve casable un aviso ambiguo.
     * Un único candidato caducado sí se casa: el dinero recibido siempre se asienta. Sin {@code fecha} legible rige la hora de recepción.
     */
    private Optional<Intent> autoMatch(Event e) {
        if (e.clientIdHash() == null) return Optional.empty();
        List<Intent> candidates = intents.candidates(e.amountCents(), e.clientIdHash(), paidAt(e), e.transactionId());
        if (candidates.size() != 1) {
            log.debug("Aviso PagoPlux {} sin casar: {} candidatos", e.id(), candidates.size());
            return Optional.empty();
        }
        UUID candidate = candidates.get(0).id();
        return switch (intents.assignTransaction(candidate, e.transactionId())) {
            case CLAIMED, SAME_CLAIM -> intents.byId(candidate);
            // un reclamo se adelantó con esta transacción para otro pedido: ese es el dueño
            case TRANSACTION_TAKEN -> intents.byTransactionId(e.transactionId());
            // el candidato ya tiene otra transacción o empezó a liquidarse: no se fuerza
            case NOT_CLAIMABLE -> Optional.empty();
        };
    }

    /**
     * Function: settle
     *
     * Las condiciones del spec §4.5 y, si se cumplen, la liquidación; quien no obtiene {@code startSettling} no hace nada más.
     */
    private void settle(Intent i, Event e, boolean checkIdentification) {
        if (e.amountCents() != i.amountCents()) {
            review(i, e, "Monto del aviso (" + e.amountCents() + " centavos) distinto del pedido (" + i.amountCents() + ")");
            return;
        }
        if (checkIdentification && props.requireIdentificationMatch() && !Objects.equals(e.clientIdHash(), i.payerIdHash())) {
            review(i, e, "La identificación del aviso no coincide con la del pedido");
            return;
        }
        if (!intents.startSettling(i.id())) {
            // ya pagado: el aviso se cierra; si otro lo está liquidando, ese lo cerrará (o el reintento)
            if (intents.byId(i.id()).map(x -> "PAID".equals(x.status())).orElse(false)) events.markProcessed(e.id(), null);
            return;
        }
        fulfill(i, e);
    }

    /**
     * Function: review
     *
     * Desajuste: el pedido pasa a revisión (nunca deshace uno en liquidación o pagado) y el aviso se cierra con el motivo. Sin acceso.
     */
    private void review(Intent i, Event e, String note) {
        intents.markReview(i.id(), note);
        events.markProcessed(e.id(), "REVIEW: " + note);
        log.warn("Pedido PagoPlux {} en revisión: {}", i.id(), note);
    }

    /**
     * Function: fulfill
     *
     * Pasos (2) y (3) con el pedido ya en {@code SETTLING}.
     */
    private void fulfill(Intent i, Event e) {
        Instant paidAt = paidAt(e);
        UUID payment;
        try {
            PaymentPurposeHandler handler = handlers.orderedStream().filter(h -> h.supports(i.purpose())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Nadie atiende el propósito " + i.purpose()));
            payment = handler.fulfill(new PaidIntent(i.id(), i.tenantId(), i.payerUserId(), i.purpose(), i.purposeRef(), i.amountCents(), e.transactionId(),
                    e.voucher(), paidAt));
            if (payment == null) throw new IllegalStateException("fulfill no devolvió el pago");
        } catch (RuntimeException ex) {
            if (ex instanceof DomainException d && d.code().status().is4xxClientError()) {
                conflict(i, e, d);
                return;
            }
            try {
                intents.noteSettling(i.id(), ex.getClass().getName());   // solo la clase: el mensaje podría llevar datos
            } catch (RuntimeException noteFailure) {
                ex.addSuppressed(noteFailure);
            }
            log.warn("Liquidación del pedido PagoPlux {} fallida ({}); queda SETTLING para el reintento", i.id(), ex.getClass().getSimpleName());
            throw ex;
        }
        if (!intents.markPaid(i.id(), payment, paidAt)) log.warn("Pedido PagoPlux {} liquidado pero ya no estaba en SETTLING", i.id());
        events.markProcessed(e.id(), null);
        log.info("Pedido PagoPlux {} pagado: institución {}, propósito {}, {} centavos", i.id(), i.tenantId(), i.purpose(), i.amountCents());
    }

    /**
     * Function: conflict
     *
     * Conflicto de negocio permanente del consumidor (un {@link DomainException} 4xx, Ruling 9; p. ej. 409 {@code BILLING_STATE}): el
     * dinero está recibido pero el efecto no se puede aplicar sin una persona. El pedido pasa de {@code SETTLING} a {@code REVIEW} con
     * solo el código (nunca el mensaje ni sus argumentos), el aviso se cierra y no hay más reintentos; quien llamó sigue por el camino
     * normal (el webhook responde 200: el aviso quedó registrado y PagoPlux no debe repetirlo). El pedido aparece en la bandeja de revisión.
     */
    private void conflict(Intent i, Event e, DomainException ex) {
        String code = ex.code().name();
        if (!intents.reviewSettling(i.id(), code)) {
            // ya no estaba en liquidación (un reintento simultáneo lo cerró): no se toca el aviso, el reintento decide
            log.warn("Pedido PagoPlux {}: conflicto {} del consumidor, pero ya no estaba en liquidación", i.id(), code);
            return;
        }
        events.markProcessed(e.id(), "REVIEW: conflicto " + code + " del consumidor");
        log.warn("Pedido PagoPlux {} en revisión: el consumidor de {} rechazó el efecto ({}); dinero recibido, decide el portal", i.id(), i.purpose(), code);
    }

    /**
     * Function: paidAt
     *
     * {@code paid_at} del aviso, o su hora de recepción si la {@code fecha} no se pudo leer.
     */
    private static Instant paidAt(Event e) { return e.paidAt() != null ? e.paidAt() : e.receivedAt(); }

    private IntentView view(UUID intentId) {
        Intent i = intents.byId(intentId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return new IntentView(i.id(), i.status(), i.purpose(), i.note());
    }

    private static String abbreviate(String s) { return s.length() <= MAX_STATE_IN_NOTE ? s : s.substring(0, MAX_STATE_IN_NOTE) + "…"; }
}
