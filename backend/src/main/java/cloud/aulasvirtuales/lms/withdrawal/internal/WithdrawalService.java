package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SecretBox;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: WithdrawalService
 *
 * Lifecycle of a withdrawal (spec C §3). Each write is a short transaction whose first statement is the institution's lock; it re-reads the
 * state under the lock, decides and writes the row, its entries and its event at once. What is not database work (validating and encrypting
 * the destination) goes before opening it; notices go after the commit and never throw (WithdrawalNotifier). A repeated transition is a
 * no-op. The institution's routes check that the withdrawal is theirs (the store's methods filter only by id) and answer 404 if not.
 */
@Service
public class WithdrawalService {

    private static final Logger log = LoggerFactory.getLogger(WithdrawalService.class);
    /**
     * Constant: REQUESTS_PER_DAY
     *
     * Requests per institution in 24 h, counting cancelled and rejected ones (R12).
     */
    static final int REQUESTS_PER_DAY = 5;
    /** Commitment shown to the institution: «processed within 24 h» (spec C §1). */
    public static final int PROCESSING_HOURS = 24;
    static final String TENANT_USER = "TENANT_USER";
    static final String PLATFORM_USER = "PLATFORM_USER";

    /**
     * Class: Summary
     *
     * Balance, minimum, commission and open withdrawal that the institution sees.
     */
    public record Summary(long availableCents, long pendingCents, long minCents, int commissionPct, int processingHours, Withdrawal open) { }

    /**
     * Class: Result
     *
     * The re-read row and whether the call changed anything (an idempotent repetition neither notifies nor audits).
     */
    public record Result(Withdrawal withdrawal, boolean changed) { }

    private final WithdrawalStore store;
    private final WithdrawalLedgerStore ledger;
    private final TenantBalance balance;
    private final WithdrawalSettings settings;
    private final Destinations destinations;
    private final SecretBox box;
    private final WithdrawalNotifier notifier;
    private final PlatformSettings platformSettings;
    private final TransactionTemplate tx;

    WithdrawalService(WithdrawalStore store, WithdrawalLedgerStore ledger, TenantBalance balance, WithdrawalSettings settings,
                      Destinations destinations, SecretBox box, WithdrawalNotifier notifier, PlatformSettings platformSettings,
                      PlatformTransactionManager txManager) {
        this.store = store;
        this.ledger = ledger;
        this.balance = balance;
        this.settings = settings;
        this.destinations = destinations;
        this.box = box;
        this.notifier = notifier;
        this.platformSettings = platformSettings;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Function: summary
     *
     * What the institution sees before withdrawing: available and pending balance, minimum, commission, processing hours and the open
     * withdrawal if there is one.
     */
    public Summary summary(UUID tenantId) {
        WithdrawalSettings.Values cfg = settings.current(tenantId);
        TenantBalance.Snapshot b = balance.of(tenantId);
        return new Summary(b.availableCents(), b.pendingCents(), cfg.minCents(), cfg.commissionPct(), PROCESSING_HOURS, store.openOf(tenantId).orElse(null));
    }

    /**
     * Function: history
     *
     * The institution's withdrawal history, paginated.
     */
    public List<Withdrawal> history(UUID tenantId, int page, int size) { return store.ofTenant(tenantId, page, size); }

    /**
     * Reserves the gross: the one-open rule, the daily limit, the balance read, the row, the entries and the event go in ONE transaction
     * under the institution's lock, so two requests never reserve together more than what is available (spec §8, E9).
     * {@code expectedCommissionPct} is the commission that the preview showed the institution: if it is no longer the current one it
     * answers WITHDRAWAL_TERMS_CHANGED (409, with the current commission and minimum) without reserving anything (F3). It is compared with
     * the same read of the settings with which the split is computed, so what is frozen is always what the institution confirmed.
     *
     * Parameters:
     *
     *    tenantId              - Institution that withdraws.
     *    userId                - User who requests.
     *    amountCents           - Gross requested, at least the current minimum and no more than what is available.
     *    expectedCommissionPct - Commission that the preview showed; it must be the current one.
     *    method                - Payment method (PayPal or bank account).
     *    input                 - Destination data, unvalidated; normalized and encrypted before opening the transaction.
     *
     * Returns:
     *
     *    The created withdrawal in state REQUESTED.
     *
     * Throws:
     *
     *    DomainException - {@code WITHDRAWAL_UNAVAILABLE} without a master key; {@code WITHDRAWAL_TERMS_CHANGED} (409) if the commission
     *    changed; {@code WITHDRAWAL_BELOW_MIN}; {@code WITHDRAWAL_OPEN} if there is already an open one; {@code RATE_LIMITED} after 5
     *    requests in 24 h; {@code WITHDRAWAL_INSUFFICIENT} if the amount exceeds what is available.
     */
    public Withdrawal request(UUID tenantId, UUID userId, long amountCents, BigDecimal expectedCommissionPct, WithdrawalMethod method,
                              Destinations.Input input) {
        if (!box.available()) throw new DomainException(ErrorCode.WITHDRAWAL_UNAVAILABLE);   // without a master key seal() would throw a 500
        Destination destination = destinations.normalize(method, input);
        WithdrawalSettings.Values cfg = settings.current(tenantId);
        if (expectedCommissionPct == null || expectedCommissionPct.compareTo(BigDecimal.valueOf(cfg.commissionPct())) != 0) {
            throw new DomainException(ErrorCode.WITHDRAWAL_TERMS_CHANGED, cfg.commissionPct())
                    .withProperty("commissionPct", cfg.commissionPct()).withProperty("minCents", cfg.minCents());
        }
        if (amountCents < cfg.minCents()) {
            throw new DomainException(ErrorCode.WITHDRAWAL_BELOW_MIN, Money.usd(cfg.minCents())).withProperty("minCents", cfg.minCents());
        }
        WithdrawalMath.Split split = WithdrawalMath.split(amountCents, cfg.commissionPct());
        UUID id = UUID.randomUUID();
        byte[] sealed = box.seal(context(tenantId, id), destinations.toJson(destination));   // CPU work, outside the transaction
        Withdrawal draft = new Withdrawal(id, tenantId, userId, WithdrawalStatus.REQUESTED, split.grossCents(), BigDecimal.valueOf(split.commissionPct()),
                split.commissionCents(), split.netCents(), method, Destinations.hint(destination), null, null, null, null, null, null, null, null);
        Withdrawal created = tx.execute(s -> {
            store.lockTenant(tenantId);
            if (store.openOf(tenantId).isPresent()) throw new DomainException(ErrorCode.WITHDRAWAL_OPEN);
            Instant now = Instant.now();
            List<Instant> recent = store.requestTimesSince(tenantId, now.minus(Duration.ofHours(24)));
            if (recent.size() >= REQUESTS_PER_DAY) {
                Instant oldestCounted = recent.get(recent.size() - REQUESTS_PER_DAY);
                long retry = Math.max(1, Duration.between(now, oldestCounted.plus(Duration.ofHours(24))).toSeconds());
                throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", retry);
            }
            long available = balance.of(tenantId).availableCents();   // under the lock: no other request of the institution writes at the same time
            if (amountCents > available) {
                throw new DomainException(ErrorCode.WITHDRAWAL_INSUFFICIENT, Money.usd(Math.max(0, available))).withProperty("availableCents", available);
            }
            store.insert(draft, sealed);
            ledger.reserve(draft);
            store.event(id, tenantId, "REQUESTED", TENANT_USER, userId, null);
            return store.byId(id).orElseThrow();
        });
        notifier.requested(created);   // after the commit: a notice never undoes the reservation
        return created;
    }

    /**
     * Function: cancel
     *
     * Only from REQUESTED (spec §3); returns the gross with an ADJUSTMENT. One already cancelled is a no-op; another institution's, 404.
     *
     * Parameters:
     *
     *    tenantId     - Requester's institution.
     *    userId       - User who cancels.
     *    withdrawalId - Withdrawal to cancel.
     *
     * Returns:
     *
     *    The re-read row and whether the call changed anything.
     *
     * Throws:
     *
     *    DomainException - 404 if it does not exist or belongs to another institution; {@code WITHDRAWAL_STATE} if it is no longer in
     *    REQUESTED.
     */
    public Result cancel(UUID tenantId, UUID userId, UUID withdrawalId) {
        return tx.execute(s -> {
            store.lockTenant(tenantId);
            Withdrawal w = store.byId(withdrawalId).filter(x -> x.tenantId().equals(tenantId))
                    .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (w.status() == WithdrawalStatus.CANCELLED) return new Result(w, false);
            if (w.status() != WithdrawalStatus.REQUESTED || !store.cancel(w.id())) throw state();
            ledger.release(w, "cancelado por la institución");
            store.event(w.id(), tenantId, "CANCELLED", TENANT_USER, userId, null);
            return new Result(store.byId(w.id()).orElseThrow(), true);
        });
    }

    /**
     * Function: approve
     *
     * REQUESTED → APPROVED. Approving does not move balance (R5): the gross was already reserved on request; but it is refused if the
     * available balance is negative. Marking as paid never depends on the balance.
     *
     * Parameters:
     *
     *    withdrawalId - Withdrawal to approve.
     *    actor        - Superadministrator who approves.
     *
     * Returns:
     *
     *    The re-read row; {@code changed} is false if it was already approved.
     *
     * Throws:
     *
     *    DomainException - {@code WITHDRAWAL_STATE} if it is not in REQUESTED; {@code WITHDRAWAL_BALANCE_NEGATIVE} if the available balance
     *    is negative.
     */
    public Result approve(UUID withdrawalId, UUID actor) {
        Result r = locked(withdrawalId, w -> {
            if (w.status() == WithdrawalStatus.APPROVED) return new Result(w, false);
            if (w.status() != WithdrawalStatus.REQUESTED) throw state();
            // The balance is revalidated under the lock: a refund or dispute after the request could have left it negative (the reservation
            // is already deducted).
            long available = balance.of(w.tenantId()).availableCents();
            if (available < 0) throw new DomainException(ErrorCode.WITHDRAWAL_BALANCE_NEGATIVE, Money.usd(available)).withProperty("availableCents", available);
            if (!store.approve(w.id(), actor)) throw state();
            store.event(w.id(), w.tenantId(), "APPROVED", PLATFORM_USER, actor, null);
            return reread(w.id());
        });
        if (r.changed()) notifier.approved(r.withdrawal());
        return r;
    }

    /**
     * Function: reject
     *
     * REQUESTED or APPROVED → REJECTED with a reason; returns the frozen gross with an ADJUSTMENT (only once: the state is re-read under
     * the lock, the UPDATE is conditional and the unique {@code (withdrawal_id, kind)} backs it). From APPROVED it is the «payment
     * failure».
     *
     * Parameters:
     *
     *    withdrawalId - Withdrawal to reject.
     *    actor        - Superadministrator who rejects.
     *    reason       - Reason, 1 to 500 characters after trimming.
     *
     * Returns:
     *
     *    The re-read row; {@code changed} is false if it was already rejected.
     *
     * Throws:
     *
     *    DomainException - 422 if the reason is missing or too long; {@code WITHDRAWAL_STATE} if it is no longer open.
     */
    public Result reject(UUID withdrawalId, UUID actor, String reason) {
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty() || why.length() > 500) throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "reason");
        Result r = locked(withdrawalId, w -> {
            if (w.status() == WithdrawalStatus.REJECTED) return new Result(w, false);
            if (!w.status().open() || !store.reject(w.id(), actor, why)) throw state();
            ledger.release(w, "rechazado");
            store.event(w.id(), w.tenantId(), "REJECTED", PLATFORM_USER, actor, why);
            return reread(w.id());
        });
        if (r.changed()) notifier.rejected(r.withdrawal());
        return r;
    }

    /**
     * Function: markPaid
     *
     * APPROVED → PAID with the external payment's reference; it does not touch the ledger (the reservation already recorded WITHDRAWAL).
     * Repeating with the same reference is a no-op; with another, 409. A reference already used by another withdrawal is 409 (the global
     * unique index backs it across institutions, which do not share a lock: if another institution confirms it between the query and the
     * UPDATE, the unique index fires and also answers 409, F8). The reference is normalized before validating and comparing it (trimmed and
     * upper-cased, F4): «abc-123» and «ABC-123» are the same; it is stored normalized.
     *
     * Parameters:
     *
     *    withdrawalId - Withdrawal paid.
     *    actor        - Superadministrator who marks it.
     *    reference    - External payment reference, 1 to 120 characters.
     *
     * Returns:
     *
     *    The re-read row; {@code changed} is false on a repetition with the same reference.
     *
     * Throws:
     *
     *    DomainException - 422 if the reference is not valid; {@code WITHDRAWAL_STATE} if it is not APPROVED or is already paid with
     *    another reference; 409 if the reference is already used by another withdrawal.
     */
    public Result markPaid(UUID withdrawalId, UUID actor, String reference) {
        String ref = reference == null ? "" : reference.strip().toUpperCase(Locale.ROOT);
        if (ref.isEmpty() || ref.length() > 120) throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "reference");
        Result r;
        try {
            r = locked(withdrawalId, w -> {
                if (w.status() == WithdrawalStatus.PAID) {
                    if (ref.equals(w.paidReference())) return new Result(w, false);
                    throw state();
                }
                if (w.status() != WithdrawalStatus.APPROVED) throw state();
                if (store.referenceTaken(ref)) throw referenceTaken();
                if (!store.markPaid(w.id(), actor, ref)) throw state();
                store.event(w.id(), w.tenantId(), "PAID", PLATFORM_USER, actor, ref);
                return reread(w.id());
            });
        } catch (DuplicateKeyException e) {
            // Outside the already rolled-back transaction: after the error, the connection does not accept more statements in that
            // transaction.
            if (String.valueOf(e.getMessage()).contains("withdrawal_paid_reference")) throw referenceTaken();
            throw e;
        }
        if (r.changed()) notifier.paid(r.withdrawal());
        return r;
    }

    /**
     * Function: locked
     *
     * Reads the institution without a lock (only to know what to lock: a withdrawal never changes institution), opens the transaction,
     * takes the institution's lock as the first statement and re-reads the row already under it before deciding. This way an institution's
     * cancellation and a portal transition on the same withdrawal are serialized: the second sees the state the first left.
     */
    private Result locked(UUID withdrawalId, Function<Withdrawal, Result> body) {
        UUID tenantId = store.byId(withdrawalId).map(Withdrawal::tenantId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return tx.execute(s -> {
            store.lockTenant(tenantId);
            return body.apply(store.byId(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)));
        });
    }

    /**
     * Function: reread
     *
     * Re-reads the row after a transition and returns it with {@code changed} true.
     */
    private Result reread(UUID withdrawalId) { return new Result(store.byId(withdrawalId).orElseThrow(), true); }

    private static DomainException referenceTaken() {
        return new DomainException(ErrorCode.CONFLICT).withMessageKey("error.withdrawal.reference-taken");
    }

    /**
     * Enum: DestinationIssue
     *
     * Why there is no plain destination (F1). It never carries the exception text.
     */
    public enum DestinationIssue {
        /** This process has no {@code SETTINGS_MASTER_KEY}. */
        WITHDRAWAL_UNAVAILABLE,
        /** {@code open()} failed: another master key, another context or the value was altered. */
        DESTINATION_UNREADABLE
    }

    /**
     * Class: DestinationRead
     *
     * Result of decrypting the destination: the destination or the reason why it could not be (one of the two is null).
     */
    public record DestinationRead(Destination destination, DestinationIssue issue) {
        public boolean readable() { return destination != null; }

        @Override
        public String toString() { return "DestinationRead[" + (issue == null ? "readable" : issue) + ", redacted]"; }
    }

    /**
     * Function: destination
     *
     * Decrypted destination, WITHOUT auditing: package-private on purpose so that the web layer only reaches it through
     * {@link #readDestination}, which records every read. The encryption context includes the institution and the withdrawal: a value
     * copied to another row or another institution does not open. A destination that cannot be opened is not a 500 (F1): it is a typed
     * result, so the portal still sees the withdrawal and can reject it and release the gross. The log only names the withdrawal and the
     * exception's class, never its text or the data.
     */
    DestinationRead destination(UUID withdrawalId) {
        Withdrawal w = store.byId(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        byte[] sealed = store.destinationOf(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!box.available()) {
            log.warn("Withdrawal destination not readable: no master key (withdrawal={})", withdrawalId);
            return new DestinationRead(null, DestinationIssue.WITHDRAWAL_UNAVAILABLE);
        }
        try {
            return new DestinationRead(destinations.fromJson(box.open(context(w.tenantId(), withdrawalId), sealed)), null);
        } catch (RuntimeException e) {   // GCM: IllegalStateException; an unexpected JSON: Jackson exception
            log.warn("Withdrawal destination not readable (withdrawal={}, cause={})", withdrawalId, e.getClass().getSimpleName());
            return new DestinationRead(null, DestinationIssue.DESTINATION_UNREADABLE);
        }
    }

    /**
     * Function: readDestination
     *
     * Plain-text read of the destination by a portal person (spec §10 E5, F7): decrypts and, before returning it, leaves the read in
     * {@code withdrawal_event} (DESTINATION_READ) and in {@code platform_audit} in ONE short transaction, without the destination. If
     * either of the two writes fails, the caller receives the error and never the data. An attempt that could not decrypt is also recorded,
     * with detail {@code unreadable} or {@code unavailable} (F1). Only for the portal (PLATFORM_ADMIN on the platform host); {@code actor}
     * is always the authenticated person.
     *
     * Parameters:
     *
     *    withdrawalId - Withdrawal whose destination is read.
     *    actor        - Authenticated portal person; never null.
     *
     * Returns:
     *
     *    The destination or the reason why it could not be decrypted.
     *
     * Throws:
     *
     *    DomainException - {@code FORBIDDEN} if there is no actor; 404 if the withdrawal does not exist.
     */
    public DestinationRead readDestination(UUID withdrawalId, UUID actor) {
        if (actor == null) throw new DomainException(ErrorCode.FORBIDDEN);
        Withdrawal w = store.byId(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        DestinationRead read = destination(withdrawalId);
        String issue = read.issue() == null ? null : read.issue() == DestinationIssue.WITHDRAWAL_UNAVAILABLE ? "unavailable" : "unreadable";
        tx.executeWithoutResult(s -> {
            store.event(w.id(), w.tenantId(), "DESTINATION_READ", PLATFORM_USER, actor, issue);
            platformSettings.recordAudit(actor, "withdrawal.destination.read", null,
                    "withdrawal=" + w.id() + " tenant=" + w.tenantId() + (issue == null ? "" : " " + issue));
        });
        return read;
    }

    public TenantBalance.Snapshot balanceOf(UUID tenantId) { return balance.of(tenantId); }

    /**
     * Function: context
     *
     * Authenticated data of the destination's encryption (Q4): it binds the value to its institution and its withdrawal.
     */
    static String context(UUID tenantId, UUID withdrawalId) { return "withdrawal:" + tenantId + ":" + withdrawalId; }

    private static DomainException state() { return new DomainException(ErrorCode.WITHDRAWAL_STATE); }
}
