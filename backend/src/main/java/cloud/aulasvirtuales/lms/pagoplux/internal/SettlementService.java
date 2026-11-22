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
 * Matches PagoPlux notices with orders and settles them (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.4 and §4.5). The
 * browser's claim ({@link #claim}) and the processor's notice ({@link #onEvent}) arrive in any order and the second one settles: each one
 * leaves its part firm (the transaction assigned to the order, the stored notice) before looking for the other's, so at least one of the
 * two sees the other; if both see each other, {@link PaymentIntentStore#startSettling} lets only one through. The browser never grants
 * access: only a {@code PAGADO} notice with the order's amount (and its identification, if
 * {@code app.pagoplux.require-identification-match}) settles.
 *
 * *No outer transaction* ({@code NEVER}): the consumers ({@code membership}) open their own with the institution's RLS context, and each
 * store step is a short transaction of its own. Settling: (1) {@code startSettling}; (2) the consumer's {@code fulfill}, outside any
 * transaction; (3) {@code markPaid} and closing the notice. If {@code fulfill} throws a 4xx {@code DomainException} (permanent business
 * conflict, Ruling 9), the order moves to {@code REVIEW} with the code as the note, the notice is closed and the caller continues along the
 * normal path (webhook 200), without retries. Any other failure is transient: the order stays {@code SETTLING} with the exception's class
 * as the note and the exception propagates (the webhook answers 500 and PagoPlux retries); {@link #retryStuck} completes it later.
 * Everything is idempotent and can be repeated: a closed notice is not reprocessed and {@code fulfill} is so by
 * {@code (provider, external_ref)}.
 */
@Service
@Transactional(propagation = Propagation.NEVER)
public class SettlementService {
    private static final Logger log = LoggerFactory.getLogger(SettlementService.class);

    /** The only notice state that settles (spec §4.5); it is compared without surrounding spaces and case-insensitively ({@link #isPaid}). */
    static final String PAID_STATE = "PAGADO";
    /** Of the state of a notice that does not settle, the log carries at most this much and only {@code [A-Za-z0-9_ -]} (it is sent by the processor). */
    private static final int MAX_STATE_IN_LOG = 32;
    /** Candidates that the inbox offers for linking each unmatched notice. */
    static final int INBOX_CANDIDATES = 20;
    /** Until when an unclosed notice is retried (the same window as the match without a claim). */
    private static final Duration RETRY_WINDOW = Duration.ofHours(24);
    /** Unclosed notices that each pass retries. */
    private static final int RETRY_BATCH = 100;
    /** Of the state of a notice that does not settle, at most this much is noted (it is sent by the processor). */
    private static final int MAX_STATE_IN_NOTE = 40;

    /**
     * Class: Settlement
     *
     * Result of linking a notice to an order from the portal's inbox: the state in which the order ended up.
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
     * Browser claim after paying ({@code onAuthorize}): assigns the {@code id_transaccion} to the order and, if the notice already arrived,
     * settles. 422 without a transaction; 404 if the order does not exist or belongs to another institution (they are not distinguished);
     * 409 if the transaction already belongs to another order (this one stays in {@code REVIEW}; the owner is not touched) or if the order
     * does not admit the claim (it already has another transaction, or is being settled or is paid with another). A repeated claim is
     * harmless. If the settlement fails here, the order stays {@code SETTLING} for the retry and its state is answered: the browser only
     * queries.
     *
     * Parameters:
     *
     *    tenantId      - Requester's institution; the order must belong to it.
     *    intentId      - Payment order that claims.
     *    transactionId - PagoPlux {@code id_transaccion}, normalized with {@link TransactionIds#normalize}.
     *
     * Returns:
     *
     *    The order's view with its current state.
     *
     * Throws:
     *
     *    DomainException - 422 if the transaction is missing; 404 if the order does not exist or belongs to another institution; 409 if the
     *    transaction belongs to another order or the order does not admit the claim.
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
     * A stored notice ({@code pagoplux_event.id}), new or a repeated unclosed one: it matches it with the order that owns its transaction
     * or, without an owner, with the single candidate (spec §4.5), and settles. An already closed or nonexistent notice does nothing. A
     * permanent consumer conflict leaves it in review without an error; if {@code fulfill} fails otherwise, the exception propagates.
     *
     * Parameters:
     *
     *    eventId - Id of the stored notice.
     *
     * Throws:
     *
     *    RuntimeException - If {@code fulfill} fails transiently: the order stays {@code SETTLING} and the webhook answers 500.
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
     * Scheduled task retry: completes the {@code SETTLING} orders with no movement for {@code settling-retry-after} (their {@code fulfill}
     * failed or the replica went down halfway) and reprocesses the stored, unclosed notices of that age (from the last 24 h), including
     * those left unmatched. The failure of one is logged (class only) and does not stop the rest.
     */
    public void retryStuck() {
        Instant now = Instant.now();
        Instant older = now.minus(props.settlingRetryAfter());
        for (Intent i : intents.stuckSettling(older)) {
            try {
                if (!intents.retakeSettling(i.id(), older)) continue;   // another retry has just taken it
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
     * Link to order from the portal's inbox (spec §8): an unmatched {@code PAGADO} notice (or one already matched with this same order) is
     * assigned to the order and settled. It revalidates the amount; 404 if the notice or the order is missing; 409 if the notice is not
     * {@code PAGADO}, the amount differs, the notice already belongs to another order or the transaction cannot be assigned. The
     * identification is not required again: it is decided by the superadministrator ({@code actor}, which the controller audits). If
     * {@code fulfill} fails, the exception propagates and the order stays {@code SETTLING} for the retry.
     *
     * Against «Annul registration» (wave 3, R6): the match ({@link PagoPluxEventStore#link}) returns {@code false} if the notice no longer
     * exists because another person annulled it between its read and this point, and then it is 409 *before settling anything*: it never
     * settles from a deleted notice. Accepted residual: the order already has the transaction assigned and stays {@code CLAIMED} (it
     * appears in «Stuck orders»; «Send to review» and «Release» resolve it).
     *
     * Parameters:
     *
     *    eventId  - {@code PAGADO} notice from the inbox.
     *    intentId - Order it is linked with.
     *    actor    - Superadministrator who decides; only their id is logged.
     *
     * Returns:
     *
     *    The order, the notice and the state in which the order ended up.
     *
     * Throws:
     *
     *    DomainException - 404 if the notice or the order is missing; 409 if the notice is not {@code PAGADO}, the amount differs, the
     *    notice already belongs to another order or the transaction cannot be assigned.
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
        if (!events.link(e.id(), intentId)) throw new DomainException(ErrorCode.CONFLICT);   // annulled in the meantime (wave 3, R6): it is not settled
        log.info("Aviso PagoPlux {} vinculado al pedido {} desde la bandeja por {}", eventId, intentId, actor);
        settle(intents.byId(intentId).orElseThrow(), e, false);
        return new Settlement(intentId, eventId, intents.byId(intentId).orElseThrow().status());
    }

    /**
     * Function: discardFromInbox
     *
     * Discard with a note from the inbox (spec §8): closes the notice without settling anything. 404 if it does not exist; 409 if it cannot
     * be discarded, without touching it: it is not in the inbox (already matched with an order or already closed) or it is a
     * hand-registered notice that is still open (wave 3, R3: closing it left its key {@code (id_transaccion, PAGADO)} occupied and with no
     * charge applied; that one is undone with {@link #annulRegisteredFromInbox}). The 404 comes from the prior read ({@code byId}); the 409
     * from {@code discard} having updated nothing, whatever the cause. The note is validated by the controller; it is not logged here (it
     * may carry free text).
     *
     * Parameters:
     *
     *    eventId - Notice to discard.
     *    note    - Note already validated by the controller.
     *    actor   - Superadministrator who discards it.
     *
     * Throws:
     *
     *    DomainException - 404 if the notice does not exist; 409 if it cannot be discarded.
     */
    public void discardFromInbox(UUID eventId, String note, UUID actor) {
        events.byId(eventId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!events.discard(eventId, note)) throw new DomainException(ErrorCode.CONFLICT);
        log.info("Aviso PagoPlux {} descartado desde la bandeja por {}", eventId, actor);
    }

    /**
     * Function: releaseFromInbox
     *
     * Release the transaction of an order in review (foreign claim, see {@link PaymentIntentStore#releaseTransaction}): the notice goes
     * back to the inbox unmatched and can be linked to the correct order with {@link #linkFromInbox}. 404 if the order does not exist; 409
     * if it is not in {@code REVIEW} or has no transaction (it never releases one that is settling or paid).
     *
     * Parameters:
     *
     *    intentId - Order in {@code REVIEW} whose transaction is released.
     *    actor    - Superadministrator who releases it.
     *
     * Throws:
     *
     *    DomainException - 404 if the order does not exist; 409 if it is not in {@code REVIEW} or has no transaction.
     */
    public void releaseFromInbox(UUID intentId, UUID actor) {
        intents.byId(intentId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (intents.releaseTransaction(intentId).isEmpty()) throw new DomainException(ErrorCode.CONFLICT);
        log.info("Pedido PagoPlux {}: transacción liberada desde la bandeja por {}; su aviso vuelve sin casar", intentId, actor);
    }

    /**
     * Function: sendToReviewFromInbox
     *
     * «Send to review» from the inbox (wave 2, R6): a stuck {@code CLAIMED} order (claimed more than
     * {@code app.pagoplux.stuck-claimed-after} ago, the same condition with which the inbox lists it) moves to {@code REVIEW} with the
     * person's note ({@link PaymentIntentStore#sendClaimedToReview}); this way it stops blocking new payments for its reference and its
     * transaction can now be released ({@link #releaseFromInbox}). 404 if the order does not exist; 409 if it is not a stuck
     * {@code CLAIMED}: a {@code SETTLING} or a {@code PAID} (the notice arrived just before) never go back, nor does one still within the
     * deadline or already in review. It keeps the transaction: a later {@code PAGADO} notice still settles it. The note is validated by the
     * controller; it is not logged here (it may carry free text).
     *
     * Parameters:
     *
     *    intentId - Stuck {@code CLAIMED} order.
     *    note     - Person's note, already validated by the controller.
     *    actor    - Superadministrator who decides.
     *
     * Throws:
     *
     *    DomainException - 404 if the order does not exist; 409 if it is not a stuck {@code CLAIMED}.
     */
    public void sendToReviewFromInbox(UUID intentId, String note, UUID actor) {
        intents.byId(intentId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!intents.sendClaimedToReview(intentId, Instant.now().minus(props.stuckClaimedAfter()), note)) throw new DomainException(ErrorCode.CONFLICT);
        log.info("Pedido PagoPlux {} enviado a revisión desde la bandeja por {}", intentId, actor);
    }

    /**
     * Function: registerFromQuarantine
     *
     * «Register notice» from the inbox (wave 2): an unresolved {@code PAGADO} quarantine row becomes an open, unmatched notice
     * ({@link PagoPluxEventStore#registerFromQuarantine}); settling still requires {@link #linkFromInbox}. 404 if the row does not exist;
     * 409 if it is already resolved or its state is not {@code PAGADO}. If a notice for that transaction already existed, it is not
     * duplicated ({@code ALREADY_RECORDED}). The three data are validated by the controller; the log carries only ids (the note and the
     * amount are the person's).
     *
     * Parameters:
     *
     *    quarantineId  - Unresolved {@code PAGADO} quarantine row.
     *    transactionId - Transaction of the notice being created.
     *    amountCents   - Amount in cents.
     *    note          - Person's note.
     *    actor         - Superadministrator who registers.
     *
     * Returns:
     *
     *    The registration result ({@code REGISTERED} or {@code ALREADY_RECORDED}) and the notice id.
     *
     * Throws:
     *
     *    DomainException - 404 if the row does not exist; 409 if it is already resolved or its state is not {@code PAGADO}.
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
     * «Annul registration» from the inbox (wave 3, R1, R2 and R7): undoes a notice that «Register notice» created, deleting it and
     * reopening the quarantine row it came from ({@link PagoPluxEventStore#annulRegistered}), to register it again with the correct data.
     * 404 if the notice does not exist (also the one that loses the race against another annulment: it is no longer there); 409 if it
     * cannot be annulled and stays intact: an order has it matched, it is closed, it is a real webhook notice, or its origin row is not
     * found (it was registered with the image prior to V63; there the SQL recipe in {@code docs/deploy.md} §54.9 applies). It never settles
     * or touches an order. The log carries only ids.
     *
     * Parameters:
     *
     *    eventId - Hand-registered notice being annulled.
     *    actor   - Superadministrator who annuls.
     *
     * Returns:
     *
     *    The annulment result with the reopened quarantine row.
     *
     * Throws:
     *
     *    DomainException - 404 if the notice does not exist; 409 if it cannot be annulled.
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
     * «Discard quarantine row» from the inbox (wave 3, R4): closes with a note an unresolved row that does not correspond to a real charge
     * ({@link PagoPluxEventStore#discardQuarantine}); it never creates a notice or touches orders. 404 if the row does not exist; 409 if it
     * was already resolved (registered, discarded or closed by hand: the second of two operators, or a double click), without overwriting
     * its note. The note (1 to 500 characters, no control characters) is validated by the controller BEFORE calling here, also before
     * looking up the row; it is not logged here (it is a person's free text): the log carries only ids.
     *
     * Parameters:
     *
     *    quarantineId - Unresolved quarantine row.
     *    note         - Note of 1 to 500 characters, already validated.
     *    actor        - Superadministrator who discards.
     *
     * Throws:
     *
     *    DomainException - 404 if the row does not exist; 409 if it was already resolved.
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
     * Orders that the inbox offers for linking an unmatched notice (spec §8): those of the automatic match
     * ({@link PaymentIntentStore#inboxCandidates}: same amount, open, without another transaction, created before the payment and within
     * its window) without requiring the identification, which the superadministrator decides; at most {@value #INBOX_CANDIDATES}, most
     * recent first.
     *
     * Parameters:
     *
     *    e - Unmatched notice.
     *
     * Returns:
     *
     *    The candidate orders.
     */
    public List<Intent> inboxCandidates(Event e) {
        return intents.inboxCandidates(e.amountCents(), paidAt(e), e.transactionId(), INBOX_CANDIDATES);
    }

    /**
     * Function: isPaid
     *
     * Is it the success state? Without surrounding spaces and case-insensitively.
     *
     * Parameters:
     *
     *    state - Notice state as the processor sent it.
     *
     * Returns:
     *
     *    True if it is {@value #PAID_STATE}.
     */
    static boolean isPaid(String state) { return state != null && PAID_STATE.equalsIgnoreCase(state.strip()); }

    /**
     * Function: forLog
     *
     * The state for the log: only {@code [A-Za-z0-9_ -]} and at most {@value #MAX_STATE_IN_LOG} characters.
     *
     * Parameters:
     *
     *    state - Notice state.
     *
     * Returns:
     *
     *    The sanitized state, or an empty string.
     */
    static String forLog(String state) {
        String clean = sanitized(state, MAX_STATE_IN_LOG);
        return clean == null ? "" : clean;
    }

    /**
     * Function: sanitized
     *
     * A processor value fit for the log or quarantine: only {@code [A-Za-z0-9_ -]}, without surrounding spaces and at most {@code max}
     * characters (it walks only what is needed: a 10,000-character value is not copied whole); {@code null} if it is null or nothing
     * remains.
     *
     * Parameters:
     *
     *    raw - Value sent by the processor.
     *    max - Maximum characters to keep.
     *
     * Returns:
     *
     *    The sanitized value, or {@code null}.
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
     * After a claim: if the {@code PAGADO} notice of that transaction is already stored and unclosed, it processes it (the claim arrived
     * second).
     */
    private void settleWithStoredNotice(String tx) {
        try {
            events.byTransaction(tx, PAID_STATE).filter(e -> e.processedAt() == null).ifPresent(this::process);
        } catch (RuntimeException ex) {
            // the order stays SETTLING (or as it was) for the retry; the browser only queries its state
            log.warn("Liquidación tras el reclamo de la transacción PagoPlux fallida ({})", ex.getClass().getSimpleName());
        }
    }

    private void process(Event e) {
        // «Register notice» (wave 2, R1): the notice a person created from quarantine carries no clientID, so there is nothing to check the
        // identification against, and the retry or a later claim would settle it (or send it to REVIEW) without anyone seeing it. Only
        // «Link to order» settles it, and that path does not go through here (the identification is decided by the superadministrator).
        if (e.registeredManually()) return;
        if (e.processedAt() != null) return;
        if (!isPaid(e.state())) {
            // the real vocabulary of states is confirmed with the sandbox (Task 17): a success state with other text must not be left only
            // in the note
            log.warn("Aviso PagoPlux {} con estado «{}»: no liquida", e.id(), forLog(e.state()));
            intents.byTransactionId(e.transactionId()).ifPresent(i -> events.link(e.id(), i.id()));   // a record, without settling
            events.markProcessed(e.id(), "Estado " + abbreviate(e.state()) + ": no liquida");
            return;
        }
        Optional<Intent> owner = intents.byTransactionId(e.transactionId());
        if (owner.isEmpty()) owner = autoMatch(e);
        if (owner.isEmpty()) return;   // unmatched: it stays in the inbox (intent_id and processed_at null)
        Intent i = owner.get();
        if (!i.id().equals(e.intentId())) events.link(e.id(), i.id());
        settle(i, e, true);
    }

    /**
     * Function: autoMatch
     *
     * Match without a claim (tab closed after paying): only with exactly one candidate ({@link PaymentIntentStore#candidates}: same amount
     * and identification, created before the payment and no more than 24 h before, without another transaction). The set does not shrink
     * because a candidate expires or moves to review, so re-evaluating it on the retry or on a repetition never makes an ambiguous notice
     * matchable. A single expired candidate is matched: money received is always recorded. Without a readable {@code fecha} the reception
     * time applies.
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
            // a claim got there first with this transaction for another order: that one is the owner
            case TRANSACTION_TAKEN -> intents.byTransactionId(e.transactionId());
            // the candidate already has another transaction or started settling: it is not forced
            case NOT_CLAIMABLE -> Optional.empty();
        };
    }

    /**
     * Function: settle
     *
     * The conditions of spec §4.5 and, if they are met, the settlement; whoever does not obtain {@code startSettling} does nothing more.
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
            // already paid: the notice is closed; if another is settling it, that one will close it (or the retry)
            if (intents.byId(i.id()).map(x -> "PAID".equals(x.status())).orElse(false)) events.markProcessed(e.id(), null);
            return;
        }
        fulfill(i, e);
    }

    /**
     * Function: review
     *
     * Mismatch: the order moves to review (it never undoes one that is settling or paid) and the notice is closed with the reason. No
     * access.
     */
    private void review(Intent i, Event e, String note) {
        intents.markReview(i.id(), note);
        events.markProcessed(e.id(), "REVIEW: " + note);
        log.warn("Pedido PagoPlux {} en revisión: {}", i.id(), note);
    }

    /**
     * Function: fulfill
     *
     * Steps (2) and (3) with the order already in {@code SETTLING}.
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
                intents.noteSettling(i.id(), ex.getClass().getName());   // class only: the message could carry data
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
     * Permanent business conflict from the consumer (a 4xx {@link DomainException}, Ruling 9; e.g. 409 {@code BILLING_STATE}): the money is
     * received but the effect cannot be applied without a person. The order moves from {@code SETTLING} to {@code REVIEW} with only the
     * code (never the message or its arguments), the notice is closed and there are no more retries; the caller continues along the normal
     * path (the webhook answers 200: the notice was recorded and PagoPlux must not repeat it). The order appears in the review inbox.
     */
    private void conflict(Intent i, Event e, DomainException ex) {
        String code = ex.code().name();
        if (!intents.reviewSettling(i.id(), code)) {
            // it was no longer in settlement (a simultaneous retry closed it): the notice is not touched, the retry decides
            log.warn("Pedido PagoPlux {}: conflicto {} del consumidor, pero ya no estaba en liquidación", i.id(), code);
            return;
        }
        events.markProcessed(e.id(), "REVIEW: conflicto " + code + " del consumidor");
        log.warn("Pedido PagoPlux {} en revisión: el consumidor de {} rechazó el efecto ({}); dinero recibido, decide el portal", i.id(), i.purpose(), code);
    }

    /**
     * Function: paidAt
     *
     * The notice's {@code paid_at}, or its reception time if the {@code fecha} could not be read.
     */
    private static Instant paidAt(Event e) { return e.paidAt() != null ? e.paidAt() : e.receivedAt(); }

    private IntentView view(UUID intentId) {
        Intent i = intents.byId(intentId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return new IntentView(i.id(), i.status(), i.purpose(), i.note());
    }

    private static String abbreviate(String s) { return s.length() <= MAX_STATE_IN_NOTE ? s : s.substring(0, MAX_STATE_IN_NOTE) + "…"; }
}
