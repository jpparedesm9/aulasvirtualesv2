package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalStatus;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.SaleRecovery;
import cloud.aulasvirtuales.lms.billing.SaleCharges;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.MembershipChanged;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: MemberSubscriptionService
 *
 * Lifecycle of the member's subscription (spec B §4.3), with A's rules: PayPal is read or called ALWAYS outside the transaction; each write
 * re-reads the row under its lock ({@code membership:sub:} plus the row id) inside a short transaction opened under the row's institution
 * (it touches {@code app_user} with RLS); notices and {@link MembershipChanged} go out after the commit. An unapproved PENDING is closed
 * locally without requesting the cancellation (PayPal only cancels ACTIVE/SUSPENDED). A cancellation is recorded first (marked and with its
 * origin and reason) and then requested from PayPal; if PayPal does not confirm it, it stays pending and billing's fast tick retries it
 * ({@link #retryPendingCancels}). PagoPlux prepaid ones ({@link MemberSource#PAGOPLUX}) do not go through PayPal at any step: the sweep
 * expires them at the end of what was paid, warns 7 days before (with an invitation to renew if it was not cancelled) and their
 * cancellation marks the row without cutting the access already paid.
 */
@Service
public class MemberSubscriptionService implements Memberships {

    private static final Logger log = LoggerFactory.getLogger(MemberSubscriptionService.class);
    static final Duration PENDING_MAX_AGE = Duration.ofHours(24);
    /**
     * Constant: PAGOPLUX_PENDING_MAX_AGE
     *
     * Age at which the sweep abandons a PagoPlux PENDING (Ruling 11). More than PayPal's {@link #PENDING_MAX_AGE}: an anonymous quote is
     * valid for 24 h ({@link #PENDING_MAX_AGE}, which still fixes {@link MembershipPagoPluxPurpose}), the order started at the end of that
     * window expires 2 h later and the settlement can still take a while after the charge. Closing the row earlier (and deleting the
     * account created by the sign-up) would leave a charge without a row to apply to.
     */
    static final Duration PAGOPLUX_PENDING_MAX_AGE = Duration.ofHours(48);
    static final Duration EXPIRING_LEAD = Duration.ofDays(3);
    /**
     * Constant: PREPAID_EXPIRING_LEAD
     *
     * Lead time of the «ends on…» notice of a PagoPlux prepaid (only once; PayPal keeps {@link #EXPIRING_LEAD}, only for the marked ones).
     * Without a cancellation requested it is the renewal reminder ({@link MembershipNotificationTypes#PREPAID_EXPIRING}); with one, the
     * same notice PayPal gives to cancelled ones ({@link MembershipNotificationTypes#EXPIRING}).
     */
    static final Duration PREPAID_EXPIRING_LEAD = Duration.ofDays(7);
    static final int MAX_PER_TICK = 200;
    /**
     * Constant: MAX_CANCEL_RETRIES_PER_TICK
     *
     * Cancellations pending confirmation in PayPal that are retried per pass of the fast tick.
     */
    static final int MAX_CANCEL_RETRIES_PER_TICK = 500;
    /**
     * Constant: RENEWAL_WINDOW
     *
     * A legitimate charge with the cancellation requested is the renewal if it was charged at or after this lead time before the end of the
     * period.
     */
    static final Duration RENEWAL_WINDOW = Duration.ofDays(15);
    /**
     * Constant: MAX_CONSECUTIVE_PAYPAL_FAILURES
     *
     * Consecutive PayPal failures after which a pass of the fast tick stops (with PayPal down, 500 rows × 15 s would be hours).
     */
    static final int MAX_CONSECUTIVE_PAYPAL_FAILURES = 5;
    /**
     * Constant: KEEP_RETURN_PATH
     *
     * Member page to which PayPal returns after approving (or abandoning) a «keep» successor.
     */
    static final String KEEP_RETURN_PATH = "/profile/membership";
    /**
     * Constant: KEEP_MIN_LEFT
     *
     * The minimum that must remain for the cancelled one to be kept: PayPal only accepts a future start and the approval takes a few
     * minutes (with the start already past, PayPal would charge on approval, on top of days already paid).
     */
    static final Duration KEEP_MIN_LEFT = Duration.ofMinutes(10);
    /** Rows per sweep pass; only tests change it (no other Spring context). */
    private volatile int sweepLimit = MAX_PER_TICK;
    /** Notes stored alongside the PayPal event when a charge cannot be recorded (P5). */
    static final String TENANT_MISMATCH = "institución del pago y de la membresía no coinciden: no se asienta";
    static final String SALE_OF_ANOTHER = "venta ya registrada para otra suscripción: no se asienta";
    static final String NOTHING_TO_REFUND = "sin importe por reembolsar: no se asienta";
    /** Event note for a late charge (spec §4.1.3). */
    static final String LATE_CHARGE = "cobro tardío: se reembolsa entero";
    /** Event note for an orphan charge (R1): a sale on a closed row that never had a period or cancellation; it is treated as late. */
    static final String ORPHAN_CHARGE = "cobro huérfano (membresía cerrada sin periodo): se reembolsa entero";
    /** Reason for the PayPal cancellation of a subscription that charges but whose local row is not in force (it is retired by the reconciliation or the orphan charge). */
    private static final String NOT_IN_FORCE = "Membresía no vigente";

    /** Result of a write: the resulting row and the notice (if applicable) that is emitted after the commit. */
    private record Outcome(MemberSub sub, Runnable notice) { }

    /** First step of a cancellation: the write and whether it recorded the request ({@code false}: it was already requested, closed or not applicable). */
    private record Requested(Outcome outcome, boolean written) { }

    private final MemberSubscriptionStore subs;
    private final PayPalGateway paypal;
    private final SaleRecovery sales;
    private final BillingTerms terms;
    private final MembershipPayments payments;
    private final LedgerService ledger;
    private final UserAccounts accounts;
    private final MembershipNotifier notifier;
    private final ApplicationEventPublisher events;
    private final TenantLookup tenants;
    private final TransactionTemplate tx;
    private final TransactionTemplate newTx;
    private final MembershipOfferStore offers;

    MemberSubscriptionService(MemberSubscriptionStore subs, PayPalGateway paypal, BillingTerms terms, MembershipPayments payments, LedgerService ledger,
                              UserAccounts accounts, MembershipNotifier notifier, ApplicationEventPublisher events, TenantLookup tenants,
                              PlatformTransactionManager txManager, SaleRecovery sales, MembershipOfferStore offers) {
        this.sales = sales;
        this.offers = offers;
        this.subs = subs; this.paypal = paypal; this.terms = terms; this.payments = payments; this.ledger = ledger;
        this.accounts = accounts; this.notifier = notifier; this.events = events; this.tenants = tenants;
        this.tx = new TransactionTemplate(txManager);
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ------------------------------------------------------------------ Memberships

    /** In force if ANY of its open ones is in effect (the cancelled one until its end and, with «keep», its successor from its approval). */
    @Override
    public boolean isActiveMember(UUID tenantId, UUID userId) {
        Instant now = Instant.now();
        Duration grace = grace();
        return subs.openAllOf(tenantId, userId).stream().anyMatch(s -> inForce(s, now, grace));
    }

    @Override
    public List<UUID> activeMemberIds(UUID tenantId) {
        Instant now = Instant.now();
        Duration grace = grace();
        return subs.activeOrPastDue(tenantId).stream().filter(s -> inForce(s, now, grace)).map(MemberSub::userId).distinct().toList();
    }

    /**
     * Function: inForce
     *
     * Validity with a hard cap even if the sweep is delayed (lesson from A): FREE/MANUAL ACTIVE without an end or until its end; PAYPAL
     * ACTIVE until the end plus the grace (without cancellation) or until the end (with the cancellation requested, confirmed or not);
     * PAST_DUE until the end plus the grace, or until the end if it has the cancellation requested (after the cancellation there is no
     * grace). A «keep» successor that has not started yet ({@link #notStarted}) is not in force: until its start the cancelled one covers
     * it, and so a cancellation of the successor still pending in PayPal never gives access when the cancelled one has already ended (e.g.
     * due to a refund). From its start, the usual rule.
     */
    static boolean inForce(MemberSub s, Instant now, Duration grace) {
        Instant end = s.currentPeriodEnd();
        return switch (s.status()) {
            case ACTIVE -> {
                if (notStarted(s, now)) yield false;   // successor not started: until its start the cancelled one covers it
                if (end == null) yield true;
                boolean renewable = s.source() == MemberSource.PAYPAL && !cancelRequested(s);
                yield !now.isAfter(renewable ? end.plus(grace) : end);
            }
            case PAST_DUE -> end != null && !now.isAfter(cancelRequested(s) ? end : end.plus(grace));
            case PENDING, CANCELLED, EXPIRED -> false;
        };
    }

    /** Does it have the cancellation requested? Also those marked before the cancellation was recorded (without cancellation data: unknown origin). */
    static boolean cancelRequested(MemberSub s) { return s.cancelAtPeriodEnd() || s.cancellation() != null; }

    // ------------------------------------------------------------------ sign-up

    /**
     * Function: attachPayPal
     *
     * Creates in PayPal the subscription of a PENDING row already committed in the DB ({@code custom_id} = row id, informational only:
     * routing is by the PayPal id). If PayPal fails, the row is closed and the PENDING account (if it is one) is deleted before rethrowing.
     * If writing the id failed afterwards, the subscription stays APPROVAL_PENDING without a delivered link: it cannot charge.
     */
    public PayPalGateway.RemoteSubscription attachPayPal(MemberSub pending, String planId, String hostname) {
        String base = "https://" + hostname + "/unirse";
        return attachPayPal(pending, planId, null, base + "/retorno?sub=" + pending.id(), base + "?cancelado=1");
    }

    /**
     * Function: attachSuccessor
     *
     * «Keep my subscription» (spec §4.3): like {@link #attachPayPal(MemberSub, String, String)} for a successor, with the first charge at
     * {@code startTime} (the end of what was already paid). The person has a session: PayPal returns them to «My membership» with the
     * successor's id ({@value #KEEP_RETURN_PATH}{@code ?sub=} plus the id), which the page reconciles with the usual public return.
     */
    public PayPalGateway.RemoteSubscription attachSuccessor(MemberSub successor, String planId, Instant startTime, String hostname) {
        String base = "https://" + hostname + KEEP_RETURN_PATH;
        return attachPayPal(successor, planId, startTime, base + "?sub=" + successor.id(), base + "?cancelado=1");
    }

    private PayPalGateway.RemoteSubscription attachPayPal(MemberSub pending, String planId, Instant startTime, String returnUrl, String cancelUrl) {
        PayPalGateway.RemoteSubscription created;
        try {
            created = paypal.createSubscription(planId, pending.id().toString(), startTime, returnUrl, cancelUrl);
            if (created == null || created.id() == null || created.id().isBlank() || created.approveUrl() == null) {
                log.warn("PayPal creó la suscripción de la membresía {} sin id o sin enlace de aprobación", pending.id());
                throw new DomainException(ErrorCode.PAYPAL_ERROR);
            }
        } catch (RuntimeException e) {
            try {
                emit(write(pending.tenantId(), () -> {
                    MemberSub fresh = locked(pending);
                    return fresh.status() == SubscriptionStatus.PENDING ? closeNow(fresh) : new Outcome(fresh, null);
                }));
            } catch (RuntimeException cleanup) {   // the sweep will close it after 24 h; PayPal's original failure is rethrown
                log.warn("No se pudo cerrar la membresía {} tras fallar PayPal ({})", pending.id(), cleanup.getClass().getSimpleName());
                e.addSuppressed(cleanup);
            }
            throw e;
        }
        write(pending.tenantId(), () -> {
            subs.lock(pending.id());
            subs.attachPayPal(pending.id(), created.id(), planId);
            return null;
        });
        return created;
    }

    /**
     * Person with a session who joins a price-0 membership: ACTIVE instantly (R15). 409 BILLING_STATE if they already have an open one.
     */
    public MemberSub grantFree(UUID tenantId, UUID userId) {
        return emit(write(tenantId, () -> {
            Instant now = Instant.now();
            MemberSub s = new MemberSub(UUID.randomUUID(), tenantId, userId, 0, SubscriptionStatus.ACTIVE, MemberSource.FREE, null, null, now, null, false,
                    null, now, now);
            try {
                subs.insert(s);
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                throw new DomainException(ErrorCode.BILLING_STATE);
            }
            changed(s);
            return new Outcome(s, () -> { notifier.welcome(s); notifier.memberJoined(s); });
        }));
    }

    /**
     * Function: confirmFree
     *
     * Email confirmation of a free sign-up: consumes the link, activates the PENDING account and the PENDING FREE subscription in a single
     * transaction. Without an open PENDING FREE subscription: 401 TOKEN_INVALID (and the consumption is rolled back).
     */
    public MemberSub confirmFree(UUID tenantId, Supplier<UUID> consumeToken) {
        return emit(write(tenantId, () -> {
            UUID userId = consumeToken.get();
            MemberSub s = subs.openOf(tenantId, userId).filter(x -> x.status() == SubscriptionStatus.PENDING && x.source() == MemberSource.FREE)
                    .orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
            MemberSub fresh = locked(s);
            if (fresh.status() != SubscriptionStatus.PENDING) throw new DomainException(ErrorCode.TOKEN_INVALID);
            MemberSub u = fresh.with(SubscriptionStatus.ACTIVE, Instant.now(), null, false);
            subs.update(u);
            activateAccount(u.userId());
            changed(u);
            return new Outcome(u, () -> { notifier.welcome(u); notifier.memberJoined(u); });
        }));
    }

    // ------------------------------------------------------------------ reconciliation

    /**
     * Function: reconcile
     *
     * Reads PayPal (outside any transaction) and applies its state. Idempotent. A terminal row is also read: if PayPal charges, it is
     * cancelled there.
     */
    public MemberSub reconcile(MemberSub s) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (cur.source() != MemberSource.PAYPAL || cur.paypalSubscriptionId() == null) return cur;
        return apply(cur, paypal.getSubscription(cur.paypalSubscriptionId()));
    }

    MemberSub apply(MemberSub s, PayPalGateway.RemoteSubscription remote) {
        PayPalStatus status = PayPalStatus.of(remote.status());
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (!cur.status().open()) {
            if (status.cancellable()) retireStranded(cur);
            return cur;
        }
        Outcome o = switch (status) {
            case ACTIVE -> activate(cur, remote);
            case SUSPENDED -> write(cur.tenantId(), () -> pastDue(cur));
            case CANCELLED, EXPIRED -> write(cur.tenantId(), () -> remoteEnded(cur));
            default -> new Outcome(cur, null);   // APPROVAL_PENDING, APPROVED and unknown: it stays as it is
        };
        return emit(o);
    }

    /**
     * Function: retireStranded
     *
     * Terminal here but PayPal charges (e.g. a closed PENDING that was approved late): it is cancelled there (best effort, logged).
     */
    private void retireStranded(MemberSub cur) {
        log.warn("La membresía {} no está vigente aquí pero PayPal la tiene activa: se cancela en PayPal", cur.id());
        tryCancel(cur, NOT_IN_FORCE);
    }

    /**
     * Function: periodFrozenByCancel
     *
     * Cancellation rule when reconciling: with the cancellation requested, the row's period does not move even if PayPal reports another
     * (what was paid ends where it was). A row without a period (PENDING) does take it from PayPal. The only exception, a legitimate charge
     * executed before the request, does not go through here: it is extended by {@link #recordSale} with the sale, in the same transaction
     * as its entries.
     */
    private static boolean periodFrozenByCancel(MemberSub fresh) {
        return cancelRequested(fresh) && fresh.currentPeriodEnd() != null;
    }

    private Outcome activate(MemberSub s, PayPalGateway.RemoteSubscription remote) {
        // cancellation requested but PayPal keeps charging: the cancellation is retried (outside the transaction) and, if it confirms it,
        // it is noted
        boolean stopped = cancelRequested(s) && tryCancel(s, "Baja pedida");
        return write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            if (!fresh.status().open()) return new Outcome(fresh, null);
            Instant now = Instant.now();
            if (stopped) {
                subs.confirmCancel(fresh.id(), now);
                fresh = reread(fresh);
            }
            Instant start;
            Instant end;
            if (periodFrozenByCancel(fresh)) {   // PayPal reports the next charge, which must not occur: the period does not move
                start = fresh.currentPeriodStart();
                end = fresh.currentPeriodEnd();
            } else if (fresh.succeedsId() != null) {
                // successor: its local start is the end of the cancelled one (no gap even if PayPal returns another instant) and, until its
                // first recorded sale, its end is its start: never a period that was not charged, whether or not PayPal's next charge comes
                start = fresh.currentPeriodStart() != null ? fresh.currentPeriodStart() : successorStart(fresh, remote, now);
                end = charged(fresh) ? (remote.nextBillingTime() != null ? remote.nextBillingTime() : plusMonth(start)) : start;
            } else {
                start = remote.startTime() != null ? remote.startTime() : fresh.currentPeriodStart() != null ? fresh.currentPeriodStart() : now;
                end = remote.nextBillingTime() != null ? remote.nextBillingTime() : plusMonth(start);
            }
            boolean first = fresh.status() == SubscriptionStatus.PENDING;
            boolean recovered = fresh.status() == SubscriptionStatus.PAST_DUE;
            MemberSub u = fresh.with(SubscriptionStatus.ACTIVE, start, end, fresh.cancelAtPeriodEnd());
            subs.update(u);
            if (first) activateAccount(u.userId());
            if (first || recovered) changed(u);
            if (!first) return new Outcome(u, null);
            // an approved successor is not a sign-up: the member already was one (no welcome or «new member»), only the confirmation
            return new Outcome(u, u.succeedsId() != null ? () -> notifier.kept(u) : () -> { notifier.welcome(u); notifier.memberJoined(u); });
        });
    }

    public MemberSub markPastDue(MemberSub s) { return emit(write(s.tenantId(), () -> pastDue(s))); }

    private Outcome pastDue(MemberSub s) {
        MemberSub fresh = locked(s);
        if (fresh.status() != SubscriptionStatus.ACTIVE) return new Outcome(fresh, null);
        MemberSub u = fresh.with(SubscriptionStatus.PAST_DUE, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        return new Outcome(u, () -> notifier.paymentFailed(u));
    }

    /**
     * Function: remoteEnded
     *
     * PayPal cancelled or expired it: the cancellation is recorded in PayPal. With no cancellation requested it is recorded with origin
     * PAYPAL already confirmed (and the member is notified); with the cancellation pending, it is confirmed. With a paid period ahead it
     * keeps access until its end; otherwise, it expires. Inside a transaction.
     *
     * A PENDING with a credited sale that PayPal already ended is closed as always (with the sale credited, without a period and WITHOUT
     * refund: previous behavior, on purpose), but no longer silently: it is an already credited orphan (limit 5 of ADR 0135) that refunds
     * nothing else, and the notice, with ids only, is what leaves it in view (the query in {@code docs/deploy.md} §56 lists it).
     */
    private Outcome remoteEnded(MemberSub s) {
        MemberSub fresh = locked(s);
        if (!fresh.status().open()) return new Outcome(fresh, null);
        if (fresh.status() == SubscriptionStatus.PENDING) {   // PayPal already ended it: there is no reconciliation to activate it (without closeNow's guard)
            if (charged(fresh)) {
                log.warn("La membresía {} de la institución {} tiene una venta acreditada y PayPal terminó su suscripción: se cierra sin periodo y sin reembolso, "
                        + "revisar y reembolsar a mano (docs/deploy.md §56)", fresh.id(), fresh.tenantId());
            }
            return closePending(fresh);
        }
        Instant now = Instant.now();
        boolean first = !cancelRequested(fresh) && subs.requestCancel(fresh.id(), new Cancellation(now, CancelOrigin.PAYPAL, null, null, null, null, now));
        if (!first) subs.confirmCancel(fresh.id(), now);
        MemberSub u = reread(fresh);
        if (notStarted(u, now)) {   // successor cancelled from PayPal before its first charge: it goes back to «cancelled, access until…»
            Outcome closed = closeNotStarted(u);
            return new Outcome(closed.sub(), first ? () -> notifier.cancelled(u) : null);
        }
        if (periodAhead(u, now)) return new Outcome(u, first ? () -> notifier.cancelled(u) : null);
        return expireNow(u);
    }

    /**
     * Function: expireNow
     *
     * Expires the row (already under its lock): it loses access and the enrollments are suspended after the commit. With an approved
     * successor («keep») the member does not leave: no expiry or cancellation notices (the successor stays in force and the enrollment does
     * not change).
     */
    private Outcome expireNow(MemberSub fresh) {
        MemberSub u = fresh.with(SubscriptionStatus.EXPIRED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        changed(u);
        if (approvedSuccessor(u).isPresent()) return new Outcome(u, null);
        return new Outcome(u, () -> { notifier.expired(u); notifier.memberLeft(u); });
    }

    /**
     * Function: successorStart
     *
     * Local start of a successor on approval: the end of the cancelled one it takes over from (the {@code start_time} that was requested
     * from PayPal). If PayPal returns an earlier instant, that one is taken; a later one (rounding) never, because it would open a gap
     * without access. Without a readable cancelled one, PayPal's or now.
     */
    private Instant successorStart(MemberSub fresh, PayPalGateway.RemoteSubscription remote, Instant now) {
        Instant echoed = remote.startTime();
        Instant predecessorEnd = subs.byId(fresh.succeedsId()).map(MemberSub::currentPeriodEnd).orElse(null);
        if (predecessorEnd == null) return echoed != null ? echoed : now;
        return echoed != null && echoed.isBefore(predecessorEnd) ? echoed : predecessorEnd;
    }

    /** Does it already have a recorded (non-late) sale? The only thing that gives a successor a period. */
    private boolean charged(MemberSub s) { return payments.lastSale(s.id()).filter(p -> !p.lateCharge()).isPresent(); }

    /**
     * Function: approvedSuccessor
     *
     * The row's approved successor (ACTIVE or PAST_DUE), if there is one.
     */
    private Optional<MemberSub> approvedSuccessor(MemberSub s) {
        return subs.successorOf(s.id()).filter(x -> x.status() == SubscriptionStatus.ACTIVE || x.status() == SubscriptionStatus.PAST_DUE);
    }

    /**
     * Function: notStarted
     *
     * Approved successor that has never charged yet? Its first charge is its start ({@code start_time} in PayPal, which does not charge
     * earlier), so while the start is in the future there is nothing paid.
     */
    static boolean notStarted(MemberSub s, Instant now) {
        return s.succeedsId() != null && s.status() == SubscriptionStatus.ACTIVE && s.currentPeriodStart() != null && s.currentPeriodStart().isAfter(now);
    }

    /**
     * Function: closeNotStarted
     *
     * Closes (CANCELLED) a successor that never charged, with its cancellation already confirmed in PayPal (spec §4.3): the member is left
     * as before «keep» (the cancelled one keeps its date). Under the row lock; without notices (given by whoever cancels it).
     */
    private Outcome closeNotStarted(MemberSub fresh) {
        MemberSub u = fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
        subs.update(u);
        changed(u);
        return new Outcome(u, null);
    }

    /**
     * Function: closeNow
     *
     * Closes (CANCELLED) a PENDING that does not charge and deletes its account if it is still PENDING (it never became a member). Under
     * the row lock, ONLY on an open PENDING subscription of that same user and ONLY if this sign-up created the account
     * ({@code created_account}): an admin can put any account in PENDING and an account that already existed (sign-up with an abandoned
     * session) is never deleted (F4).
     *
     * And ONLY if it has not charged yet (R6): whoever decides to close read PayPal (APPROVAL_PENDING, or it does not exist) BEFORE locking
     * the row, and the first charge, legitimate, may have been recorded in the meantime. With a non-late sale ({@link #charged}) the row is
     * returned as is (PENDING, without a notice, with its account): PayPal already charges and the reconciliation that follows that sale,
     * or the next sweep, activates it. Callers that react to the returned row already account for a PENDING that could not be closed (the
     * one approved by PayPal that gets reconciled).
     */
    private Outcome closeNow(MemberSub fresh) {
        if (fresh.status() != SubscriptionStatus.PENDING) throw new IllegalStateException("closeNow sobre una suscripción no PENDING");
        if (charged(fresh)) {
            log.warn("La membresía {} de la institución {} ya tiene una venta registrada: no se cierra, la concilia PayPal", fresh.id(), fresh.tenantId());
            return new Outcome(fresh, null);
        }
        return closePending(fresh);
    }

    /**
     * Function: closePending
     *
     * The closure itself, without {@link #closeNow}'s guard: for whoever already knows from PayPal that the subscription ended
     * ({@link #remoteEnded}: CANCELLED or EXPIRED) and therefore will never activate it; leaving it PENDING would block it forever.
     */
    private Outcome closePending(MemberSub fresh) {
        MemberSub u = fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), false);
        subs.update(u);
        if (subs.createdAccount(fresh.id())) accounts.deleteIfPending(fresh.userId());
        return new Outcome(u, null);
    }

    // ------------------------------------------------------------------ charges and refunds (spec B §4.5)

    /**
     * Class: SaleRecorded
     *
     * Result of recording a sale: the event note and, if it was a newly registered late charge, its payment (to refund it). {@code orphan}:
     * it was one because it arrived at a closed row that never had a period or cancellation ({@link #isOrphanCharge}), not because of a
     * requested cancellation.
     */
    private record SaleRecorded(String note, boolean late, UUID latePaymentId, boolean orphan) {
        SaleRecorded(String note, boolean late, UUID latePaymentId) { this(note, late, latePaymentId, false); }
    }

    /**
     * Function: recordSale
     *
     * Membership payment and its entries (gross, fee and commission) in ONE transaction, under the row lock (the cancellation is recorded
     * under the same lock: the comparison with its date is exact). The sale and the entries are unique: a retry does not duplicate
     * anything. Afterwards it reconciles (extends the period; a PAST_DUE goes back to ACTIVE). The commission of the current plan and the
     * estimated fee are resolved before opening the transaction and fixed in the payment; if that query fails, it is rethrown without
     * writing anything. If PayPal does not respond when reconciling, it is rethrown: PayPal retries.
     *
     * With the cancellation requested (spec §4.1.3): a charge executed AFTER the request is late ({@link #refundLateCharge}); an earlier
     * one or one at the same instant is legitimate, is recorded as today and extends the period in the same transaction
     * ({@link #extendForLegitimateSale}), because the reconciliation of a row with the cancellation requested does not move it.
     *
     * A closed row that never had a period or cancellation ({@link #isOrphanCharge}: the PENDING closed by the sweep or the switch to
     * PagoPlux) cannot have a legitimate charge, so PayPal charged because the person approved late: the charge is treated as late through
     * the same path (no entries, full refund, PayPal cancellation with another reason), whatever its date says. The row is not reopened.
     *
     * Parameters:
     *
     *    s    - Member's subscription that the sale reached.
     *    sale - Already validated sale (id, amount in cents, charge time and PayPal fee), or {@code null} if it was not valid.
     *
     * Returns:
     *
     *    The note to store alongside the PayPal event ({@code null} = no note).
     */
    public String recordSale(MemberSub s, PayPalSubscriptionHandler.Sale sale) {
        if (sale == null) {
            log.warn("Venta de PayPal sin id o con importe no válido para la membresía {}", s.id());
            reconcile(s);
            return "invalid sale";
        }
        // the request date never changes once written and a closed row without a period or cancellation is not reopened nor receives a
        // cancellation: if it is already late or orphan, it will be under the lock (and the charges are not needed)
        MemberSub current = subs.byId(s.id()).orElse(s);
        boolean lateAlready = isLateCharge(current, sale, false) || isOrphanCharge(current);
        SaleCharges charges = lateAlready ? null : SaleCharges.of(sale.amountCents(), sale.feeCents(), terms.estimateProcessorFeeCents(sale.amountCents()),
                terms.commissionPct(s.tenantId()));
        SaleRecorded recorded;
        try {
            recorded = write(s.tenantId(), () -> {
                MemberSub fresh = locked(s);
                boolean orphan = isOrphanCharge(fresh);
                if (orphan || isLateCharge(fresh, sale, true)) {
                    Optional<UUID> late = payments.recordLateCharge(s.tenantId(), s.id(), sale.amountCents(), sale.saleId(), sale.paidAt());
                    String note = orphan ? ORPHAN_CHARGE : LATE_CHARGE;
                    return new SaleRecorded(late.isPresent() ? note : alreadyRecorded(s, sale).orElse(note), true, late.orElse(null), orphan);
                }
                Optional<UUID> inserted = payments.recordSale(s.tenantId(), s.id(), sale.amountCents(), sale.saleId(), sale.paidAt(), charges);
                // sale already recorded: if it is this subscription's, its entry went in with it; if it is another's (or a plan's), nothing
                // is touched
                if (inserted.isEmpty()) return new SaleRecorded(alreadyRecorded(s, sale).orElse(null), false, null);
                UUID paymentId = inserted.get();
                // P5: the ledger does not check that payment and institution match; it is verified against the payment row before recording
                if (!subs.paymentOwner(paymentId).map(o -> o.consistent(s.tenantId())).orElse(false)) throw new TenantMismatch();
                ledger.recordSale(s.tenantId(), paymentId, sale.amountCents(), charges, sale.paidAt());
                extendForLegitimateSale(fresh, sale.paidAt());
                return new SaleRecorded(null, false, null);
            });
        } catch (TenantMismatch e) {   // the entire payment was rolled back: neither charge nor entry
            log.warn("Venta de PayPal de la membresía {}: la institución del pago no coincide; no se asienta", s.id());
            return TENANT_MISMATCH;
        }
        if (recorded.late()) {
            if (recorded.latePaymentId() != null) {   // a resend does not refund or notify again: if the first one failed, the tick retries it
                if (recorded.orphan()) {
                    log.warn("Cobro huérfano: la venta {} llegó a la membresía {} de la institución {}, cerrada y sin haber tenido periodo; se reembolsa entero",
                            sale.saleId(), s.id(), s.tenantId());
                }
                refundLateCharge(s, recorded.latePaymentId(), recorded.orphan() ? NOT_IN_FORCE : "Baja pedida");
            }
            return recorded.note();
        }
        reconcile(s);
        return recorded.note();
    }

    /**
     * Function: isLateCharge
     *
     * Late charge? Only with PayPal's charge time: a sale without a readable date is treated as legitimate (the arrival time is never
     * compared, spec §4.1) and, with the cancellation requested, it is logged loudly ({@code warn}) for review.
     */
    private static boolean isLateCharge(MemberSub s, PayPalSubscriptionHandler.Sale sale, boolean warn) {
        if (!sale.paidAtKnown()) {
            if (warn && s.cancellation() != null) {
                log.warn("Venta {} de la membresía {} sin fecha de cobro legible con la baja pedida: se trata como legítima, revisar", sale.saleId(), s.id());
            }
            return false;
        }
        return Cancellation.isLateCharge(s.cancellation(), sale.paidAt());
    }

    /**
     * Function: isOrphanCharge
     *
     * Orphan charge? A sale on a closed row ({@code CANCELLED} or {@code EXPIRED}), without a cancellation requested and that never had a
     * period: it never was a member, and the first legitimate charge activates it and gives it a period. It is decided by the row's state,
     * not by the charge date (a sale without a readable date is one too). The three conditions at once: a row that did have a period, or a
     * cancellation, follows the usual rules ({@link #isLateCharge}, or the legitimate renewal that reopens an expired one).
     */
    private static boolean isOrphanCharge(MemberSub fresh) {
        return !fresh.status().open() && fresh.cancellation() == null && fresh.currentPeriodEnd() == null;
    }

    /**
     * Function: alreadyRecorded
     *
     * Note if the sale was already recorded in the payment of ANOTHER subscription (or of a plan); empty if it is this one's.
     */
    private Optional<String> alreadyRecorded(MemberSub s, PayPalSubscriptionHandler.Sale sale) {
        return subs.saleOwner(sale.saleId()).filter(o -> !s.id().equals(o.memberSubscriptionId())).map(o -> {
            log.warn("Venta de PayPal de la membresía {} ya registrada en el pago {} de otra suscripción", s.id(), o.paymentId());
            return SALE_OF_ANOTHER;
        });
    }

    /**
     * Function: extendForLegitimateSale
     *
     * Legitimate charge with the cancellation requested (inside the charge's transaction, under the lock and only if the sale was inserted
     * now): if it is the renewal (charged in the last {@link #RENEWAL_WINDOW} of the period or after its end), the period is extended by a
     * month from its end, as PayPal would do from its charge date. An earlier one is already reflected in the period (e.g. the first, whose
     * end was fixed by the activation) and does not move it. The cancellation stays requested and applies to the end of the new period.
     *
     * A charge that is kept always gives its period, whatever the order of the cancellation, its confirmation, the sweep and the sale (like
     * billing): EXPIRED with the cancellation confirmed and the period already past (expired because it was cancelled, e.g. by the sweep
     * before the sale arrived) is reopened ACTIVE, still marked, with the new period and {@link MembershipChanged}, only if that period is
     * still ahead. Never one that expired long ago (what it would pay has already ended) nor one expired by an institution refund (its
     * period was still ahead when it expired: the institution ended access on purpose).
     */
    private void extendForLegitimateSale(MemberSub fresh, Instant paidAt) {
        Instant end = fresh.currentPeriodEnd();
        if (!cancelRequested(fresh) || end == null || paidAt.isBefore(end.minus(RENEWAL_WINDOW))) return;
        Instant now = Instant.now();
        Instant newEnd = plusMonth(end);
        SubscriptionStatus status = fresh.status();
        if (status == SubscriptionStatus.EXPIRED) {
            boolean expiredByCancel = fresh.cancellation() != null && !fresh.cancellation().pending() && !end.isAfter(now);
            if (!expiredByCancel || !newEnd.isAfter(now)) return;
            status = SubscriptionStatus.ACTIVE;
            log.warn("Venta legítima de la membresía {} vencida tras su baja: se reabre hasta {}", fresh.id(), newEnd);
        } else if (status != SubscriptionStatus.ACTIVE && status != SubscriptionStatus.PAST_DUE) {
            return;
        }
        MemberSub u = fresh.with(status, end, newEnd, true);
        subs.update(u);
        if (fresh.status() == SubscriptionStatus.EXPIRED) changed(u);
    }

    /**
     * Function: refundLateCharge
     *
     * Newly registered late charge (no entries, period intact, no notice): outside any transaction it is fully refunded in PayPal (if that
     * fails, billing's fast tick retries it with the same key) and the cancellation is requested again, whatever state the row is in
     * (PayPal has just charged: if it no longer charges, {@link #cancelStrict} takes it as good); if it accepts and the cancellation was
     * pending, it is confirmed. {@code cancelReason} is the reason given to PayPal («Cancellation requested» after a cancellation;
     * {@link #NOT_IN_FORCE} for an orphan charge, whose row is already closed and has no cancellation to confirm). It never throws.
     */
    private void refundLateCharge(MemberSub s, UUID paymentId, String cancelReason) {
        log.warn("Cobro tardío {} de la membresía {}: se reembolsa entero", paymentId, s.id());
        payments.refundLateCharge(paymentId);
        try {
            MemberSub cur = subs.byId(s.id()).orElse(s);
            if (!chargedByPayPal(cur) || !tryCancel(cur, cancelReason)) return;   // unconfirmed: the fast tick retries it
            if (cur.status().open() && cur.cancellation() != null && cur.cancellation().pending()) emit(confirmed(cur));
        } catch (RuntimeException e) {
            log.warn("Cobro tardío de la membresía {}: no se pudo reintentar la baja ({})", s.id(), e.getClass().getSimpleName());
        }
    }

    /** Payment and institution do not match inside the charge's transaction: it rolls back the payment just inserted. */
    private static final class TenantMismatch extends RuntimeException {
        TenantMismatch() { super(null, null, false, false); }
    }

    // ------------------------------------------------------------------ prepaid with PagoPlux (spec 2026-11-18 §4.6 MEMBERSHIP)

    /** Value of {@code billing_payment.provider} for PagoPlux charges. */
    static final String PAGOPLUX = "PAGOPLUX";

    /**
     * Class: Prepaid
     *
     * Result of recording a prepaid charge: the payment and, if it was applied now, the row's change with its notice (after the commit).
     */
    private record Prepaid(UUID paymentId, Outcome outcome) { }

    /**
     * Function: activatePrepaid
     *
     * PagoPlux prepaid charge for the given {@code PAGOPLUX} row (the SPI's {@code fulfill}; the settlement calls it outside any
     * transaction). Returns the {@code billing_payment} id. In ONE transaction under the institution (RLS) and the row lock: the payment
     * (null {@code paypal_sale_id}, estimated PagoPlux fee and current plan's commission), its entries (sale, fee and commission) and the
     * row's change: a PENDING becomes ACTIVE with one month from the charge (never later than now), activates the PENDING account and
     * notifies like a sign-up; an ACTIVE (or PAST_DUE) is extended by a month from {@code max(end, now)} and the «ends on…» notice is
     * reset. If it had the cancellation requested, paying is renewing: the cancellation is removed
     * ({@link MemberSubscriptionStore#reopenRenewing}, which keeps the reason) unless another open one of the user already renews (index
     * {@code member_sub_one_renewing}): then the mark stays and the period is extended all the same. Always {@link MembershipChanged} after
     * the commit.
     *
     * Idempotent by {@code (PAGOPLUX, transactionId)}: decided by the payment's unique index (two overlapping calls also wait on the row
     * lock); if the payment already existed, its id is returned with no effect. A row that cannot receive the charge is a permanent
     * conflict that is thrown BEFORE writing anything (the settlement leaves the order under review): 404 {@code NOT_FOUND} if it does not
     * exist in that institution; 409 {@code BILLING_STATE} if it belongs to another source, is closed (CANCELLED/EXPIRED) or is a PENDING
     * whose account no longer exists. A suspended account is treated as in PayPal: the money is recorded and the row is activated, but the
     * account is not touched (it still cannot sign in); the same with a suspended institution.
     *
     * Parameters:
     *
     *    tenantId             - Row's institution.
     *    memberSubscriptionId - {@code PAGOPLUX} row that receives the charge.
     *    transactionId        - PagoPlux {@code id_transaccion}; with the provider, the idempotency key.
     *    amountCents          - Amount charged, positive.
     *    paidAt               - Payment time; if null or in the future, now.
     *
     * Returns:
     *
     *    The {@code billing_payment} id, new or the one already recorded.
     *
     * Throws:
     *
     *    DomainException - 422 {@code VALIDATION} if any datum is missing; 404 {@code NOT_FOUND} if the row does not exist in the
     *    institution; 409 {@code BILLING_STATE} if it belongs to another source, is closed or its account no longer exists.
     */
    public UUID activatePrepaid(UUID tenantId, UUID memberSubscriptionId, String transactionId, int amountCents, Instant paidAt) {
        if (tenantId == null) throw new DomainException(ErrorCode.VALIDATION, "tenantId");
        if (memberSubscriptionId == null) throw new DomainException(ErrorCode.VALIDATION, "ref");
        if (transactionId == null || transactionId.isBlank()) throw new DomainException(ErrorCode.VALIDATION, "transactionId");
        if (amountCents <= 0) throw new DomainException(ErrorCode.VALIDATION, "amountCents");
        // as in recordSale: fee and commission are resolved before opening the transaction; if they fail, nothing is written (and it is
        // retried)
        SaleCharges charges = SaleCharges.of(amountCents, null, terms.estimateFeeCents(PAGOPLUX, amountCents), terms.commissionPct(tenantId));
        Prepaid done = write(tenantId, () -> {
            subs.lock(memberSubscriptionId);
            MemberSub fresh = subs.byId(memberSubscriptionId).filter(s -> tenantId.equals(s.tenantId()))
                    .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (!acceptsPrepaid(fresh)) {
                // the retry of an already recorded charge whose row changed afterwards (e.g. expired) returns that payment, without
                // conflict
                Optional<UUID> recorded = payments.externalPaymentId(PAGOPLUX, transactionId);
                if (recorded.isPresent()) return new Prepaid(recorded.get(), null);
                throw new DomainException(ErrorCode.BILLING_STATE);
            }
            Instant now = Instant.now();
            Instant paid = paidAt != null ? paidAt : now;
            Optional<UUID> inserted = payments.recordExternalSale(PAGOPLUX, tenantId, fresh.id(), amountCents, transactionId, paid, charges);
            if (inserted.isEmpty()) return new Prepaid(payments.externalPaymentId(PAGOPLUX, transactionId).orElseThrow(), null);   // already recorded
            UUID paymentId = inserted.get();
            // P5, like recordSale: payment and institution must match before recording (otherwise everything is rolled back)
            if (!subs.paymentOwner(paymentId).map(o -> o.consistent(tenantId)).orElse(false)) throw new DomainException(ErrorCode.BILLING_STATE);
            ledger.recordSale(tenantId, paymentId, amountCents, charges, paid);
            return new Prepaid(paymentId, prepaidPeriod(fresh, paid.isAfter(now) ? now : paid, now));
        });
        if (done.outcome() != null) emit(done.outcome());
        return done.paymentId();
    }

    /**
     * Function: renewPrepaid
     *
     * «Renew» by a person with a session (spec 2026-11-18 §4.6 MEMBERSHIP and §7): the {@code PAGOPLUX} row that will be paid with
     * PagoPlux. Their ACTIVE prepaid if they have one (the charge extends it from {@code max(end, now)}, also if it already ended and the
     * sweep has not yet expired it), otherwise their PENDING prepaid, and if they have no open one it creates a PENDING at today's offer
     * price (e.g. after the previous one expired), without a new account (closing it never deletes it). 409 {@code MEMBERSHIP_EXISTS} if
     * they have an open one from another source (PayPal, free or manual, marked or not): paying separately would duplicate the period and
     * an unmarked one would violate {@code member_sub_one_renewing}.
     *
     * The creation, under the institution's sign-up lock (which recounts its hourly cap and looks at the open ones again: two tabs at the
     * same time receive the same row). No remote calls. The caller first checks PagoPlux and the sale.
     *
     * Parameters:
     *
     *    tenantId - Member's institution.
     *    userId   - Person with a session who renews.
     *
     * Returns:
     *
     *    The id of the {@code PAGOPLUX} row that will receive the charge.
     *
     * Throws:
     *
     *    DomainException - 409 {@code MEMBERSHIP_EXISTS} if they have an open one from another source; {@code RATE_LIMITED} if the
     *    institution reached the hourly sign-up cap.
     */
    public UUID renewPrepaid(UUID tenantId, UUID userId) {
        Optional<UUID> open = prepaidToPay(subs.openAllOf(tenantId, userId));
        if (open.isPresent()) return open.get();
        MemberSub pending = MemberSub.pending(tenantId, userId, offers.get(tenantId).priceCents(), MemberSource.PAGOPLUX);
        try {
            return write(tenantId, () -> {
                subs.lockJoins(tenantId);
                Optional<UUID> raced = prepaidToPay(subs.openAllOf(tenantId, userId));
                if (raced.isPresent()) return raced.get();
                if (subs.createdLastHour(tenantId) >= MembershipJoinService.JOINS_PER_TENANT_PER_HOUR) {
                    throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", 3600);
                }
                subs.insert(pending);   // the account already existed: closing this PENDING never deletes it
                return pending.id();
            });
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);   // another unmarked open one appeared at the same time
        }
    }

    /**
     * Function: prepaidToPay
     *
     * The open one that «Renew» pays (the ACTIVE prepaid and, if none, the PENDING prepaid); empty without open ones; 409 if any is from
     * another source.
     */
    private static Optional<UUID> prepaidToPay(List<MemberSub> open) {
        if (open.stream().anyMatch(s -> s.source() != MemberSource.PAGOPLUX)) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        return open.stream().filter(s -> s.status() == SubscriptionStatus.ACTIVE).findFirst()
                .or(() -> open.stream().filter(s -> s.status() == SubscriptionStatus.PENDING).findFirst())
                .map(MemberSub::id);
    }

    /**
     * Function: acceptsPrepaid
     *
     * Can the row (under its lock) receive a prepaid charge? PagoPlux and open; a PENDING, only if its account still exists.
     */
    private boolean acceptsPrepaid(MemberSub fresh) {
        if (fresh.source() != MemberSource.PAGOPLUX) return false;
        return switch (fresh.status()) {
            case ACTIVE, PAST_DUE -> true;
            case PENDING -> accounts.findById(fresh.userId()).isPresent();
            case CANCELLED, EXPIRED -> false;
        };
    }

    /**
     * Function: prepaidPeriod
     *
     * The row's change for an already recorded prepaid charge (inside the transaction and under the lock). {@code start}: the charge, never
     * later than now.
     */
    private Outcome prepaidPeriod(MemberSub fresh, Instant start, Instant now) {
        if (fresh.status() == SubscriptionStatus.PENDING) {
            MemberSub u = fresh.with(SubscriptionStatus.ACTIVE, start, plusMonth(start), false);
            subs.update(u);
            activateAccount(u.userId());
            changed(u);
            return new Outcome(u, () -> { notifier.welcome(u); notifier.memberJoined(u); });
        }
        Instant end = fresh.currentPeriodEnd();
        boolean running = end != null && end.isAfter(now);
        Instant periodStart = running && fresh.currentPeriodStart() != null ? fresh.currentPeriodStart() : now;
        MemberSub u = fresh.with(SubscriptionStatus.ACTIVE, periodStart, plusMonth(running ? end : now), fresh.cancelAtPeriodEnd()).withExpiringNotified(null);
        subs.update(u);
        // paying a cancelled one with a period ahead is renewing: the cancellation no longer stands. After the update (which does not
        // unmark a row with the cancellation requested). If another open one of the user already renews, removing the mark would violate
        // member_sub_one_renewing: it stays and the row ends at the end of the new period (the money is already recorded and the period,
        // extended).
        if (cancelRequested(fresh) && !subs.reopenRenewing(fresh.id())) {
            log.warn("Cobro prepago de la membresía {} con la baja pedida: otra abierta del usuario ya renueva, la baja se conserva", fresh.id());
        }
        changed(u);
        return new Outcome(u, null);
    }

    /**
     * Function: recordReversal
     *
     * Inside billing's transaction, with the payment row locked: negative entry limited to what remains to be refunded and idempotent by
     * the external reference (a resend leaves no note; a new one with nothing to refund does). The notice goes out after that commit and in
     * a NEW transaction under the institution: in {@code afterCommit} the resources of the finished transaction are still bound and a
     * REQUIRED one would join it (its writes would be lost).
     *
     * Parameters:
     *
     *    r - Refund or reversal with payment, institution, type, amount and external reference.
     *
     * Returns:
     *
     *    The note for the event: {@code TENANT_MISMATCH} if the payment's institution is not that of its membership,
     *    {@code NOTHING_TO_REFUND} if nothing remained to be refunded; {@code null} if it was recorded or was a resend.
     */
    public String recordReversal(PayPalSubscriptionHandler.Reversal r) {
        // P5: the institution comes from the payment row and must be that of the membership it points to; otherwise, nothing is recorded
        // (note on the event) and, without an entry, billing does not mark the payment REFUNDED either: it is left for review and an
        // ADJUSTMENT.
        if (!subs.paymentOwner(r.paymentId()).map(o -> o.consistent(r.tenantId())).orElse(false)) {
            log.warn("Reembolso del pago {}: la institución del pago no coincide con la de su membresía; no se asienta", r.paymentId());
            return TENANT_MISMATCH;
        }
        if (ledger.hasReference(r.kind(), r.externalRef())) return null;   // resend of the same refund
        MembershipPayments.PaymentCharges charges = payments.charges(r.paymentId()).orElseThrow(() -> new IllegalStateException("pago sin fila"));
        long debited = ledger.recordReversal(r.tenantId(), r.paymentId(), r.kind(), r.amountCents(), r.externalRef(), charges);
        if (debited == 0) return NOTHING_TO_REFUND;
        afterCommit(() -> {
            try {
                TenantContext.runAs(r.tenantId(), () -> newTx.executeWithoutResult(st -> notifier.refund(r.tenantId(), debited)));
            } catch (RuntimeException e) {
                log.warn("Aviso de reembolso no enviado para la institución {} ({})", r.tenantId(), e.getClass().getSimpleName());
            }
        });
        return null;
    }

    // ------------------------------------------------------------------ member cancellation

    /**
     * Function: cancelByMember
     *
     * The member's own «Cancel subscription» (origin SELF, optional reason): see {@link #requestCancel}. It never fails because PayPal
     * fails; repeating it does nothing. 404 without an open subscription; 409 BILLING_STATE if the open one is still awaiting approval in
     * PayPal.
     *
     * With «keep» (spec §4.3) the cancellation is the successor's, the most recent open one: if it has never charged it is closed
     * (CANCELLED) when PayPal confirms it and the member goes back to «cancelled, access until…»; if it is awaiting approval in PayPal it
     * is retired like an abandoned checkout (if PayPal already approved it, it is reconciled and its cancellation is requested).
     *
     * Parameters:
     *
     *    tenantId - Member's institution.
     *    userId   - Member who cancels.
     *    reason   - Optional reason.
     *
     * Returns:
     *
     *    The subscription after the cancellation.
     *
     * Throws:
     *
     *    DomainException - 404 if there is no open subscription; 409 {@code BILLING_STATE} if the open one is awaiting approval in PayPal.
     */
    public MemberSub cancelByMember(UUID tenantId, UUID userId, CancelReason reason) {
        List<MemberSub> open = subs.openAllOf(tenantId, userId);
        if (open.isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
        MemberSub s = open.get(open.size() - 1);
        if (s.succeedsId() != null && s.status() == SubscriptionStatus.PENDING) {
            try {
                s = abandonPending(s);
            } catch (DomainException e) {   // PayPal does not let it be read: never 502; it continues with the cancelled one and the sweep retires it later
                if (!paypalUnavailable(e)) throw e;
                log.warn("Baja del miembro: no se pudo retirar la sucesora {} ({}); se sigue con la cancelada", s.id(), e.getClass().getSimpleName());
                if (open.size() < 2) return s;
                s = open.get(open.size() - 2);
            }
            if (!s.status().open()) return s;
        }
        return requestCancel(s, CancelOrigin.SELF, reason, userId, null);
    }

    /**
     * Function: requestCancel
     *
     * Cancellation with the intent first (spec §4.1). In a short transaction under the row lock: if it is not open or already has the
     * cancellation requested, it is returned as is and without a notice; a PENDING of the member themselves (SELF) gives 409 BILLING_STATE
     * and one of another origin is left as it is; one that PayPal does not charge records the confirmed cancellation and expires instantly;
     * a PayPal one records it as pending. A PagoPlux prepaid records the cancellation as confirmed all the same (there is nothing to cancel
     * outside) but does NOT cut the access already paid: it is left marked and expires at the end of the period ({@link #isDue}); only if
     * the period already ended does it expire on the spot, like the others. Afterwards, outside the transaction, PayPal is asked and, if it
     * confirms, it is noted (and it expires if no paid period remains). If PayPal fails, the row stays open, marked and pending:
     * {@link #inForce} already treats it as ended at the end of the period and {@link #retryPendingCancels} retries it. Notices go out
     * after the commit and only once (only whoever recorded the request): to the member, «cancelled» if they keep access (origins SELF and
     * PAYPAL); to the administrators, «a member cancelled» with the reason (origin SELF).
     *
     * Parameters:
     *
     *    s      - Subscription to cancel.
     *    origin - Who originates it ({@link CancelOrigin}).
     *    reason - Optional reason; null is equivalent to none.
     *    actor  - User who requested it, or null if it was the system.
     *    note   - Internal note.
     *
     * Returns:
     *
     *    The resulting row, which may still be open (pending cancellation or with a paid period ahead) or may have expired.
     */
    public MemberSub requestCancel(MemberSub s, CancelOrigin origin, CancelReason reason, UUID actor, String note) {
        CancelReason r = reason == null ? CancelReason.NONE : reason;
        Requested req = write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            if (!fresh.status().open() || cancelRequested(fresh)) return new Requested(new Outcome(fresh, null), false);
            if (fresh.status() == SubscriptionStatus.PENDING) {
                if (origin == CancelOrigin.SELF) throw new DomainException(ErrorCode.BILLING_STATE);
                return new Requested(new Outcome(fresh, null), false);
            }
            Instant now = Instant.now();
            boolean atPayPal = chargedByPayPal(fresh);
            subs.requestCancel(fresh.id(), new Cancellation(now, origin, r.code(), r.text(), actor, note, atPayPal ? null : now));
            MemberSub marked = reread(fresh);
            // what a prepaid paid is not cut off (Review Focus 5): it expires at the end of the period, with no PayPal involved
            boolean paidAhead = marked.source() == MemberSource.PAGOPLUX && periodAhead(marked, now);
            return new Requested(atPayPal || paidAhead ? new Outcome(marked, null) : expireNow(marked), true);
        });
        MemberSub cur = emit(req.outcome());
        if (!req.written()) return cur;
        if (cur.status().open() && chargedByPayPal(cur)) {
            try {
                if (tryCancel(cur, "Baja pedida")) cur = emit(confirmed(cur));
            } catch (RuntimeException e) {   // the cancellation is already recorded: the fast tick retries it
                log.warn("Baja de la membresía {} registrada y pendiente de confirmar en PayPal ({})", cur.id(), e.getClass().getSimpleName());
            }
        }
        notifyCancelRequested(cur, origin, r);
        return cur;
    }

    /**
     * Function: endNowAfterRefund
     *
     * The institution refunded the last payment (spec §4.4): access ends on the spot. Under the row lock and inside the caller's
     * transaction (that of the refund entry), the open row expires and {@link MembershipChanged} goes out after the commit, without the
     * expiry or cancellation notices (the member receives the cancellation-by-the-institution one). The requested cancellation follows its
     * course: if PayPal has not confirmed it yet, {@link #retryPendingCancels} retries it even if the row has already expired.
     */
    public MemberSub endNowAfterRefund(MemberSub s) {
        return write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            if (fresh.status() != SubscriptionStatus.ACTIVE && fresh.status() != SubscriptionStatus.PAST_DUE) return fresh;
            MemberSub u = fresh.with(SubscriptionStatus.EXPIRED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
            subs.update(u);
            changed(u);
            return u;
        });
    }

    /**
     * Function: notifyCancelRequested
     *
     * Notices of a newly recorded cancellation, already outside the transaction. «Cancelled» only if they keep access: if it expired,
     * {@link #expireNow} notified.
     */
    private void notifyCancelRequested(MemberSub s, CancelOrigin origin, CancelReason reason) {
        // a successor closed without charging: the member continues with the cancelled one and its end date (that of the successor's start)
        boolean keepsAccess = (s.status().open() || (s.succeedsId() != null && s.status() == SubscriptionStatus.CANCELLED)) && periodAhead(s, Instant.now());
        emit(new Outcome(s, () -> {
            if (keepsAccess && (origin == CancelOrigin.SELF || origin == CancelOrigin.PAYPAL)) notifier.cancelled(s);
            if (origin == CancelOrigin.SELF) notifier.memberCancelled(s, reason);
            if (origin == CancelOrigin.USER_SUSPENDED) notifier.cancelledBySuspension(s);
            if (origin == CancelOrigin.TENANT_SUSPENDED) notifier.cancelledByTenantSuspension(s.tenantId(), List.of(s.userId()));
        }));
    }

    /**
     * Function: cancelForSuspendedUser
     *
     * Suspended account (spec §4.4): cuts off the charge of each of the user's open PayPal subscriptions in that institution (there may be
     * a successor). Those that already have the cancellation requested are left as they are; a PENDING (unapproved checkout) does not
     * charge and is closed locally as the sweep does with abandoned ones: if PayPal approves it late, the reconciliation cancels it there.
     * If its first charge already happened, {@link #closeNow} does not close it (R6): the reconciliation activates it and the next sweep
     * requests its cancellation like the others. A failure on one row is logged and it continues with the others; it never throws (it does
     * not undo the suspension).
     */
    public void cancelForSuspendedUser(UUID tenantId, UUID userId) {
        for (MemberSub s : subs.openAllOf(tenantId, userId)) {
            if (s.source() != MemberSource.PAYPAL) continue;
            try {
                cancelForSuspendedUser(s);
            } catch (RuntimeException e) {
                log.warn("Cuenta suspendida: no se pudo cortar el cobro de la membresía {} ({})", s.id(), e.getClass().getSimpleName());
            }
        }
    }

    private void cancelForSuspendedUser(MemberSub s) {
        if (s.status() != SubscriptionStatus.PENDING) {
            requestCancel(s, CancelOrigin.USER_SUSPENDED, CancelReason.NONE, null, null);
            return;
        }
        emit(write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            return fresh.status() == SubscriptionStatus.PENDING ? closeNow(fresh) : new Outcome(fresh, null);
        }));
    }

    /**
     * Function: cancelForSuspendedTenant
     *
     * Suspended institution (spec §4.5): records in a single statement the cancellation (origin TENANT_SUSPENDED, pending confirmation) of
     * all its memberships that PayPal charges and that did not have it yet, and notifies each marked member. It does not call PayPal: the
     * cancellation retry tick requests them (500 per pass). The rows keep their period: if the institution is reactivated before the end,
     * its members become current again without touching anything. PENDING ones are not marked: the sweep closes them
     * ({@link #cancelForSuspendedTenant(MemberSub)}). Returns how many it marked.
     */
    public int cancelForSuspendedTenant(UUID tenantId) {
        List<UUID> marked = subs.requestCancelForTenant(tenantId,
                new Cancellation(Instant.now(), CancelOrigin.TENANT_SUSPENDED, null, null, null, null, null));
        if (!marked.isEmpty()) {
            log.info("Institución {} suspendida: {} membresías con la baja pedida", tenantId, marked.size());
            notifier.cancelledByTenantSuspension(tenantId, marked.stream().distinct().toList());
        }
        return marked.size();
    }

    // ------------------------------------------------------------------ «Keep my subscription» (spec §4.3)

    /**
     * Function: keepable
     *
     * The cancelled one that can be kept among a member's open ones: the most recent ACTIVE or PAST_DUE with the cancellation requested and
     * at least {@link #KEEP_MIN_LEFT} of period ahead. Empty if any open ACTIVE or PAST_DUE one renews (without a cancellation requested:
     * there is already an approved successor or it never cancelled) or there is an approved successor not yet started, even if its
     * cancellation is pending in PayPal (never a successor of the successor). A PENDING successor does not prevent it: «keep» retires it
     * before creating another. A cancelled PagoPlux prepaid is never a candidate ({@code continue}: «keep» creates a PayPal successor, and
     * the prepaid is renewed by paying it again); one without a cancellation requested does count as «renews», like any unmarked open one,
     * and empties the result as usual.
     */
    static Optional<MemberSub> keepable(List<MemberSub> open, Instant now) {
        MemberSub found = null;
        for (MemberSub s : open) {
            if (s.source() == MemberSource.PAGOPLUX && cancelRequested(s)) continue;
            if (notStarted(s, now)) return Optional.empty();   // there is already an approved successor (or its cancellation is still pending in PayPal)
            if (s.status() != SubscriptionStatus.ACTIVE && s.status() != SubscriptionStatus.PAST_DUE) continue;
            if (!cancelRequested(s)) return Optional.empty();
            if (s.currentPeriodEnd() != null && s.currentPeriodEnd().isAfter(now.plus(KEEP_MIN_LEFT))) found = s;
        }
        return Optional.ofNullable(found);
    }

    /** The approved successor (ACTIVE or PAST_DUE) of the given subscription, if there is one. */
    public Optional<MemberSub> approvedSuccessorOf(MemberSub s) { return approvedSuccessor(s); }

    /**
     * Function: accountSuspended
     *
     * Account status through identity's public API, under the row's institution (app_user has RLS).
     */
    private boolean accountSuspended(MemberSub s) {
        return TenantContext.runAs(s.tenantId(), () -> accounts.findById(s.userId()).map(u -> u.status() == UserAccount.UserStatusView.SUSPENDED).orElse(false));
    }

    /**
     * Function: confirmed
     *
     * The cancellation is already recorded in PayPal: it is noted under the lock and, if no paid period remains ahead, the row expires.
     * Only after a confirmation from PayPal (cancellation accepted, or PayPal no longer charging).
     */
    private Outcome confirmed(MemberSub s) {
        return write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            subs.confirmCancel(fresh.id(), Instant.now());
            return endIfNothingPaidAhead(reread(fresh));
        });
    }

    /**
     * Function: endIfNothingPaidAhead
     *
     * With the cancellation already confirmed: a successor that never charged is closed ({@link #closeNotStarted}); without a paid period
     * ahead, the row expires on the spot (spec §4.1.4, no grace) if it is PAST_DUE (it no longer charged) or PayPal does not charge it. An
     * ACTIVE PayPal one whose period has just passed does not expire here (Ruling 15, like billing): PayPal may have charged the renewal
     * right before the cancellation and its sale may not have arrived yet; the sweep expires it ({@link #expireIfDue}) and, if the sale
     * arrives later, it is reopened by {@link #extendForLegitimateSale}. A PENDING does not expire here. Under the row lock.
     */
    private Outcome endIfNothingPaidAhead(MemberSub fresh) {
        Instant now = Instant.now();
        boolean confirmed = fresh.cancellation() != null && !fresh.cancellation().pending();
        if (!confirmed) return new Outcome(fresh, null);
        if (notStarted(fresh, now)) return closeNotStarted(fresh);
        boolean expirable = fresh.status() == SubscriptionStatus.PAST_DUE || (fresh.status() == SubscriptionStatus.ACTIVE && !chargedByPayPal(fresh));
        return expirable && !periodAhead(fresh, now) ? expireNow(fresh) : new Outcome(fresh, null);
    }

    // ------------------------------------------------------------------ fast retry of cancellations (billing tick, under its session lock)

    /**
     * Function: retryPendingCancels
     *
     * Retries the cancellations pending confirmation in PayPal, oldest first. For each one PayPal is read: if it no longer charges (or does
     * not know it) it is confirmed; if it keeps charging, the cancellation is requested and confirmed if PayPal accepts it. The failure of
     * one row is logged and the pass continues with the next. Only PayPal outages count ({@link PayPalGateway#outage}: no response,
     * 5xx...): after {@link #MAX_CONSECUTIVE_PAYPAL_FAILURES} consecutive ones the pass stops so as not to hold the tick's shared lock and
     * the rest waits for the next one. A rejection specific to one row (4xx) is logged and skipped without counting: it does not block the
     * newer ones.
     */
    public void retryPendingCancels() {
        int outages = 0;
        for (MemberSub s : subs.pendingCancels(MAX_CANCEL_RETRIES_PER_TICK)) {
            try {
                retryCancel(s);
                outages = 0;
            } catch (RuntimeException e) {
                if (!PayPalGateway.outage(e)) {   // PayPal rejects this row: it is skipped without counting (it does not block the others)
                    log.warn("Reintento de bajas: PayPal rechazó la de la membresía {} ({}); se salta", s.id(), e.getClass().getSimpleName());
                    continue;
                }
                log.warn("Reintento de bajas: membresía {} no procesada ({})", s.id(), e.getClass().getSimpleName());
                if (++outages >= MAX_CONSECUTIVE_PAYPAL_FAILURES) {
                    log.warn("Reintento de bajas: {} fallos seguidos de PayPal; el resto espera al siguiente tic", outages);
                    return;
                }
            }
        }
    }

    /**
     * Function: retryCancel
     *
     * Retries a pending cancellation: if PayPal no longer charges it (or does not know it) or accepts the cancellation, it is confirmed. If
     * PayPal fails, it throws (the caller distinguishes an outage from a row rejection). It does nothing if it is no longer pending.
     */
    private void retryCancel(MemberSub s) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        boolean retriable = cur.status().open() || cur.status() == SubscriptionStatus.EXPIRED;   // expired by a refund: PayPal still charges
        if (!retriable || cur.cancellation() == null || !cur.cancellation().pending() || !chargedByPayPal(cur)) return;
        PayPalStatus remote = null;
        try {
            remote = PayPalStatus.of(paypal.getSubscription(cur.paypalSubscriptionId()).status());
        } catch (DomainException e) {
            if (!notFound(e)) throw e;
        }
        if (remote != null && !remote.notCharging()) cancelStrict(cur, "Baja pedida");
        emit(confirmed(cur));
    }

    // ------------------------------------------------------------------ sweep (under billing's session lock, without an outer transaction)

    public void sweep() {
        Instant now = Instant.now();
        Duration grace = grace();
        for (MemberSub s : subs.openForSweep(sweepLimit)) {
            try {
                sweepOne(s, now, grace);
            } catch (RuntimeException e) {
                log.warn("Repaso de membresías: suscripción {} no procesada ({})", s.id(), e.getClass().getSimpleName());
            }
        }
    }

    /** For tests only: row limit per pass (≥ 1). */
    void sweepLimit(int limit) { this.sweepLimit = Math.max(1, limit); }

    /**
     * Function: sweepOne
     *
     * Each row is marked swept at the end, whether or not it changes and even if it fails: the rotation advances and none hogs the limit.
     */
    private void sweepOne(MemberSub s, Instant now, Duration grace) {
        try {
            sweepStep(s, now, grace);
        } finally {
            markSwept(s);
        }
    }

    /**
     * Function: markSwept
     *
     * Outside any transaction and any PayPal call, with the step's locks already released. A failure here is only logged.
     */
    private void markSwept(MemberSub s) {
        try {
            subs.markSwept(s.id());
        } catch (RuntimeException e) {
            log.warn("Repaso de membresías: no se pudo marcar barrida la suscripción {} ({})", s.id(), e.getClass().getSimpleName());
        }
    }

    /** Age at which the sweep abandons a PENDING of that source: {@link #PAGOPLUX_PENDING_MAX_AGE} for PagoPlux, {@link #PENDING_MAX_AGE} for the rest. */
    static Duration pendingMaxAge(MemberSource source) { return source == MemberSource.PAGOPLUX ? PAGOPLUX_PENDING_MAX_AGE : PENDING_MAX_AGE; }

    private void sweepStep(MemberSub s, Instant now, Duration grace) {
        // safety net for the TenantStatusChanged listener; those already marked follow the normal course (they expire at the end of the
        // period)
        boolean unmarkedOrPending = s.status() == SubscriptionStatus.PENDING || !cancelRequested(s);
        if (s.source() == MemberSource.PAYPAL && s.paypalSubscriptionId() != null && unmarkedOrPending && suspended(s.tenantId())) {
            cancelForSuspendedTenant(s);
            return;
        }
        // safety net for the UserStatusChanged listener: a lost event does not leave someone who is already suspended being charged
        if (s.source() == MemberSource.PAYPAL && !cancelRequested(s) && accountSuspended(s)) {
            cancelForSuspendedUser(s);
            return;
        }
        if (s.status() == SubscriptionStatus.PENDING) {
            if (s.createdAt().isBefore(now.minus(pendingMaxAge(s.source())))) abandonPending(s);
            else if (s.paypalSubscriptionId() != null) reconcile(s);
            return;
        }
        // backfill (ADR-0121): before deciding whether it expires, the sales that PayPal charged and whose webhook did not arrive enter as
        // if it had arrived (ledger entry, period extended or reopened); if PayPal fails, the row is not processed in this pass
        if (s.source() == MemberSource.PAYPAL && s.paypalSubscriptionId() != null && sales.recover(s.paypalSubscriptionId()) > 0) {
            s = subs.byId(s.id()).orElse(s);
            if (!s.status().open()) return;
        }
        if (isDue(s, now, grace)) {
            expireIfDue(s, grace);
            return;
        }
        if (s.source() == MemberSource.PAGOPLUX) {   // prepaid: nothing to read or charge elsewhere; only the «ends on…» notice
            if (s.expiringNotifiedAt() == null && s.currentPeriodEnd() != null && !s.currentPeriodEnd().isAfter(now.plus(PREPAID_EXPIRING_LEAD))) {
                markExpiring(s);   // the text is decided by the notifier: renewal reminder, or the «cancelled» one if it was already cancelled
            }
            return;
        }
        if (s.source() != MemberSource.PAYPAL) return;
        if (s.cancelAtPeriodEnd() && s.expiringNotifiedAt() == null && s.currentPeriodEnd() != null && !s.currentPeriodEnd().isAfter(now.plus(EXPIRING_LEAD))) {
            markExpiring(s);
        }
        reconcile(s);   // includes the marked ones: retries their cancellation if PayPal keeps charging
    }

    /**
     * Function: isDue
     *
     * Is it due to expire? PAGOPLUX (prepaid) when the end passes, marked or not and without grace: what was paid ends there and nobody
     * charges afterwards; FREE/MANUAL only if marked and the end passed; PAYPAL with the cancellation requested when the end passes,
     * without it when end + grace passes.
     */
    static boolean isDue(MemberSub s, Instant now, Duration grace) {
        if (s.currentPeriodEnd() == null || (s.status() != SubscriptionStatus.ACTIVE && s.status() != SubscriptionStatus.PAST_DUE)) return false;
        if (s.source() == MemberSource.PAGOPLUX) return s.currentPeriodEnd().isBefore(now);
        if (s.source() != MemberSource.PAYPAL) return s.cancelAtPeriodEnd() && s.currentPeriodEnd().isBefore(now);
        if (cancelRequested(s)) return s.currentPeriodEnd().isBefore(now);   // after the cancellation there is no grace (ACTIVE or PAST_DUE)
        return s.currentPeriodEnd().plus(grace).isBefore(now);
    }

    /**
     * Function: expireIfDue
     *
     * Expires if due, without touching the local state until confirmed in PayPal: without a mark PayPal is read first (ACTIVE ⇒ it is
     * applied, it had been renewed; SUSPENDED/CANCELLED/EXPIRED or unknown ⇒ confirmed cancellation); with a mark, confirmed cancellation.
     * Without confirmation, it stays open and marked for the sweep to retry. A PagoPlux prepaid never calls PayPal: there is nothing to
     * read or cancel outside, and it expires directly (with the cancellation, if there was one, already confirmed when it was requested).
     */
    public MemberSub expireIfDue(MemberSub s, Duration grace) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (!isDue(cur, Instant.now(), grace)) return cur;
        if (cur.source() == MemberSource.PAYPAL && cur.paypalSubscriptionId() != null) {
            if (!cur.cancelAtPeriodEnd()) {
                PayPalGateway.RemoteSubscription remote = null;
                try {
                    remote = paypal.getSubscription(cur.paypalSubscriptionId());
                } catch (DomainException e) {
                    if (!notFound(e)) throw e;
                }
                if (remote != null) {
                    PayPalStatus st = PayPalStatus.of(remote.status());
                    if (st == PayPalStatus.ACTIVE) return apply(cur, remote);
                    if (st != PayPalStatus.SUSPENDED && st != PayPalStatus.CANCELLED && st != PayPalStatus.EXPIRED) return cur;
                }
            }
            boolean alreadyConfirmed = cur.cancellation() != null && !cur.cancellation().pending();
            if (!alreadyConfirmed && !tryCancel(cur, "Membresía vencida")) return keepOpenFlagged(cur);
        }
        return emit(write(cur.tenantId(), () -> {
            MemberSub fresh = locked(cur);
            if (!isDue(fresh, Instant.now(), grace)) return new Outcome(fresh, null);
            subs.confirmCancel(fresh.id(), Instant.now());   // only if it had the cancellation requested and pending
            return expireNow(reread(fresh));
        }));
    }

    /**
     * Function: keepOpenFlagged
     *
     * PayPal did not confirm a cancellation requested by the system: it stays open, marked and pending (origin PLATFORM if there was no
     * request).
     */
    private MemberSub keepOpenFlagged(MemberSub cur) {
        return write(cur.tenantId(), () -> {
            MemberSub fresh = locked(cur);
            if (!fresh.status().open() || cancelRequested(fresh)) return fresh;
            subs.requestCancel(fresh.id(), new Cancellation(Instant.now(), CancelOrigin.PLATFORM, null, null, null, null, null));
            return reread(fresh);
        });
    }

    /**
     * Function: abandonPending
     *
     * Abandoned PENDING (older than 24 h; 48 h for PagoPlux, {@link #pendingMaxAge}): if PayPal already approved or closed it, it is
     * reconciled; if it is still APPROVAL_PENDING or does not exist, it is closed here without a cancellation (R12). A PagoPlux one has
     * nothing in PayPal: it is closed directly. If its first charge was recorded in the meantime, {@link #closeNow} does not close it and
     * PENDING is returned (R6): the reconciliation activates it.
     */
    public MemberSub abandonPending(MemberSub s) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (cur.status() != SubscriptionStatus.PENDING) return cur;
        if (cur.source() == MemberSource.PAYPAL && cur.paypalSubscriptionId() != null) {
            PayPalGateway.RemoteSubscription remote = null;
            try {
                remote = paypal.getSubscription(cur.paypalSubscriptionId());
            } catch (DomainException e) {
                if (!notFound(e)) throw e;   // if it cannot be read, it is not closed blindly
            }
            if (remote != null && PayPalStatus.of(remote.status()) != PayPalStatus.APPROVAL_PENDING) return apply(cur, remote);
        }
        return emit(write(cur.tenantId(), () -> {
            MemberSub fresh = locked(cur);
            return fresh.status() == SubscriptionStatus.PENDING ? closeNow(fresh) : new Outcome(fresh, null);
        }));
    }

    /**
     * Function: suspended
     *
     * Institution status through the public tenancy API (membership → tenancy; never the other way around).
     */
    private boolean suspended(UUID tenantId) {
        return tenants.byId(tenantId).map(t -> t.status() == TenantStatus.SUSPENDED).orElse(false);
    }

    /**
     * Function: cancelForSuspendedTenant
     *
     * Suspended institution (F2, spec §4.5), row by row from the sweep: its members do not reach the site, so PayPal must not keep charging
     * them. An ACTIVE or PAST_DUE one without a cancellation records the same cancellation as the listener ({@link #requestCancel} with
     * origin TENANT_SUSPENDED, notice included) and keeps its period. A PENDING is closed as in the sweep, after requesting the
     * cancellation in PayPal outside any transaction (if PayPal does not confirm it, it stays PENDING and the sweep retries). If its first
     * charge already happened, {@link #closeNow} does not close it (R6) and the row stays PENDING; but the PayPal cancellation was already
     * requested BEFORE that check and is not undone.
     *
     * In production a sale implies PayPal is ACTIVE: the cancellation succeeds, {@code closeNow} refuses and, as long as the institution
     * remains suspended, each sweep repeats the cancellation, the PayPal read and the notice. The row ends when a reconciliation reads
     * CANCELLED (the {@code BILLING.SUBSCRIPTION.CANCELLED} notice of that cancellation, or the sweep if the institution is reactivated):
     * {@link #remoteEnded} closes it with the sale credited, without a period and without a refund (the same ending as before R6's guard)
     * and leaves a notice with ids for review (limit 5 of ADR 0135). Checking {@link #charged} before requesting the cancellation would
     * avoid the repetition, but would change the behavior: it stays in the backlog.
     */
    public MemberSub cancelForSuspendedTenant(MemberSub s) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (!cur.status().open() || !chargedByPayPal(cur)) return cur;
        if (cur.status() != SubscriptionStatus.PENDING) return requestCancel(cur, CancelOrigin.TENANT_SUSPENDED, CancelReason.NONE, null, null);
        if (!tryCancel(cur, "Institución suspendida")) return cur;
        return emit(write(cur.tenantId(), () -> {
            MemberSub fresh = locked(cur);
            return fresh.status() == SubscriptionStatus.PENDING ? closeNow(fresh) : new Outcome(fresh, null);
        }));
    }

    /**
     * Function: markExpiring
     *
     * One-time «ends on …» notice of one marked to end; marks and notifies under the lock so two nodes do not duplicate it.
     */
    public MemberSub markExpiring(MemberSub s) {
        return emit(write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            if (!fresh.status().open() || fresh.expiringNotifiedAt() != null) return new Outcome(fresh, null);
            if (approvedSuccessor(fresh).isPresent()) return new Outcome(fresh, null);   // it does not end: the successor takes over
            MemberSub u = fresh.withExpiringNotified(Instant.now());
            subs.update(u);
            return new Outcome(u, () -> notifier.expiring(u));
        }));
    }

    // ------------------------------------------------------------------ utilities

    /**
     * Function: write
     *
     * Short transaction under the row's institution (app_user and enrollment have RLS; the billing tables are global).
     */
    private <T> T write(UUID tenantId, Supplier<T> body) {
        return TenantContext.runAs(tenantId, () -> tx.execute(st -> body.get()));
    }

    private MemberSub locked(MemberSub s) {
        subs.lock(s.id());
        return subs.byId(s.id()).orElse(s);
    }

    /** Re-reads the row after {@code requestCancel}/{@code confirmCancel} (which do not go through the record); inside the transaction and under the lock. */
    private MemberSub reread(MemberSub s) { return subs.byId(s.id()).orElse(s); }

    /** Does PayPal charge it? (PayPal one with its subscription created there). */
    private static boolean chargedByPayPal(MemberSub s) { return s.source() == MemberSource.PAYPAL && s.paypalSubscriptionId() != null; }

    /** Does it have a paid period ahead? */
    private static boolean periodAhead(MemberSub s, Instant now) { return s.currentPeriodEnd() != null && s.currentPeriodEnd().isAfter(now); }

    /**
     * Function: activateAccount
     *
     * PENDING → ACTIVE of the public sign-up's account (no seat: PENDING already counts). An account suspended by the admin is not touched.
     */
    private void activateAccount(UUID userId) {
        accounts.findById(userId).filter(u -> u.status() == UserAccount.UserStatusView.PENDING)
                .ifPresent(u -> accounts.update(userId, null, null, null, UserAccount.UserStatusView.ACTIVE, null));
    }

    /**
     * Function: cancelStrict
     *
     * PayPal cancellation that propagates the failure; it is not an error that it no longer charges (CANCELLED, EXPIRED, APPROVAL_PENDING
     * or unknown).
     */
    private void cancelStrict(MemberSub s, String reason) {
        if (s.source() != MemberSource.PAYPAL || s.paypalSubscriptionId() == null) return;
        try {
            paypal.cancelSubscription(s.paypalSubscriptionId(), reason);
        } catch (DomainException e) {
            PayPalStatus remote;
            try {
                remote = PayPalStatus.of(paypal.getSubscription(s.paypalSubscriptionId()).status());
            } catch (DomainException again) {
                if (notFound(again)) return;
                throw e;
            }
            if (!remote.notCharging()) throw e;
        }
    }

    private boolean tryCancel(MemberSub s, String reason) {
        try {
            cancelStrict(s, reason);
            return true;
        } catch (DomainException e) {
            log.warn("No se pudo cancelar en PayPal la membresía {}", s.id());
            return false;
        }
    }

    /** PayPal failure (error or not configured)? The only ones that a cancellation swallows so as not to answer 502. */
    static boolean paypalUnavailable(DomainException e) { return e.code() == ErrorCode.PAYPAL_ERROR || e.code() == ErrorCode.PAYPAL_NOT_CONFIGURED; }

    private static boolean notFound(DomainException e) { return Integer.valueOf(404).equals(e.properties().get("status")); }

    private static Instant plusMonth(Instant start) { return start.atOffset(ZoneOffset.UTC).plus(Period.ofMonths(1)).toInstant(); }

    private Duration grace() { return Duration.ofDays(terms.graceDays()); }

    private MemberSub emit(Outcome o) {
        if (o.notice() != null) {
            try {
                o.notice().run();
            } catch (RuntimeException e) {
                log.warn("No se pudo emitir el aviso de la membresía {} ({})", o.sub().id(), e.getClass().getSimpleName());
            }
        }
        return o.sub();
    }

    /**
     * Function: changed
     *
     * {@link MembershipChanged} after the commit (listeners read what is committed in a new transaction); without a transaction,
     * immediately.
     */
    private void changed(MemberSub s) {
        MembershipChanged event = new MembershipChanged(s.tenantId(), s.userId());
        afterCommit(() -> events.publishEvent(event));
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }
}
