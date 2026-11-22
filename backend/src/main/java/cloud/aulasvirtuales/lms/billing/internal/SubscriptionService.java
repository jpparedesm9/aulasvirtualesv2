package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalStatus;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: SubscriptionService
 *
 * Subscription lifecycle (spec §6). PayPal calls are always made outside the write transaction; each write that touches more than one row
 * (updating the subscription and retiring the replaced one) goes in a single transaction under the subscription's advisory lock
 * ({@link SubscriptionStore#lock}), and re-reads the row already under the lock: return, webhook and sweep can reconcile the same
 * subscription at the same time without duplicating the activation or the notices. Notices go out after the commit and their failure does
 * not undo the change.
 */
@Service
public class SubscriptionService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionService.class);
    static final Duration PENDING_REUSE = Duration.ofHours(1);
    /** PayPal subscriptions an institution can create per hour (spec §6.1, §13). */
    static final int CHECKOUTS_PER_HOUR = 10;
    /** Cancellations pending confirmation in PayPal that are retried per pass of the fast tick. */
    static final int MAX_CANCEL_RETRIES_PER_TICK = 500;
    /** Consecutive PayPal outages after which a pass of the fast tick stops (it does not hold the shared lock with PayPal down). */
    static final int MAX_CONSECUTIVE_PAYPAL_FAILURES = 5;
    /** A legitimate charge with the cancellation requested is the renewal if it was charged at or after this lead time before the end of the period. */
    static final Duration RENEWAL_WINDOW = Duration.ofDays(15);

    /**
     * Class: Checkout
     *
     * The created subscription and the PayPal link where the person approves it.
     */
    public record Checkout(UUID subscriptionId, String approveUrl) { }
    /**
     * Class: ChangePreview
     *
     * What contracting the plan will imply: if it is an upgrade, the credit discounted in days (0 if charged now) and when the first charge
     * in PayPal will be (now if it is an upgrade without credit; end of the current period if it is not an upgrade).
     */
    public record ChangePreview(boolean upgrade, long creditCents, Instant firstChargeAt) { }
    /**
     * Class: Start
     *
     * Start of the charge in PayPal (null = on approval) computed for a plan change; shared by checkout and preview.
     */
    private record Start(boolean upgrade, long creditCents, Instant startTime) { }
    /**
     * Class: Overview
     *
     * What the institution sees of its subscription. {@code pending}: the most recent open PayPal checkout (not yet approved), whatever its
     * effective_from (spec §6.2, E11). {@code keepAvailable}: «Keep my plan» is offered ({@link #keep}).
     */
    public record Overview(Entitlement entitlement, Sub current, Sub scheduled, Sub pending, List<PaymentStore.Payment> payments, boolean paypalConfigured, boolean keepAvailable) { }

    /**
     * Class: Outcome
     *
     * Result of a write: the resulting row and the notice (if applicable) that is emitted after the commit.
     */
    private record Outcome(Sub sub, Runnable notice) { }

    private final SubscriptionStore subs;
    private final BillingPlanStore plans;
    private final PlanCatalogService catalog;
    private final BillingSettings billingSettings;
    private final PaymentStore payments;
    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final EntitlementService entitlements;
    private final BillingNotifier notifier;
    private final TenantLookup tenants;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;

    SubscriptionService(SubscriptionStore subs, BillingPlanStore plans, PlanCatalogService catalog, BillingSettings billingSettings, PaymentStore payments,
                        PayPalClient paypal, PayPalConfigProvider config, EntitlementService entitlements, BillingNotifier notifier, TenantLookup tenants,
                        ApplicationEventPublisher events, PlatformTransactionManager txManager) {
        this.subs = subs; this.plans = plans; this.catalog = catalog; this.billingSettings = billingSettings; this.payments = payments; this.paypal = paypal; this.config = config;
        this.entitlements = entitlements; this.notifier = notifier; this.tenants = tenants; this.events = events;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Function: overview
     *
     * Summary of the institution's subscription: current entitlement, current subscription, scheduled change, pending checkout, latest 50
     * payments and whether «Keep my plan» is offered.
     *
     * Parameters:
     *
     *    tenantId - Institution queried.
     *
     * Returns:
     *
     *    The summary.
     */
    public Overview overview(UUID tenantId) {
        Instant now = Instant.now();
        Sub current = subs.currentOf(tenantId, now).orElse(null);
        Sub scheduled = subs.scheduledOf(tenantId, now).orElse(null);
        return new Overview(entitlements.current(tenantId), current, scheduled, pendingOf(tenantId).orElse(null), payments.ofTenant(tenantId, 50),
                config.current().configured(), keepAvailable(current, scheduled, now));
    }

    /**
     * Function: pendingOf
     *
     * The institution's most recent open checkout (PayPal PENDING, not marked for retirement).
     */
    private Optional<Sub> pendingOf(UUID tenantId) {
        return subs.openOf(tenantId).stream()
                .filter(s -> s.status() == SubscriptionStatus.PENDING && s.source() == SubscriptionSource.PAYPAL && !s.cancelAtPeriodEnd())
                .max(Comparator.comparing(Sub::createdAt));
    }

    // ------------------------------------------------------------------ checkout and return (spec §6.1, §6.2)

    /**
     * Function: purchasable
     *
     * Contractable plan (PayPal or PagoPlux prepaid) for the requested period: active, paid and with annual allowed if requested;
     * otherwise, 422.
     */
    Plan purchasable(String planCode, SubscriptionPeriod period) {
        Plan plan = catalog.activeByCode(planCode).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "planCode"));
        if (plan.kind() == PlanKind.FREE || plan.monthlyPriceCents() == 0) throw new DomainException(ErrorCode.VALIDATION, "planCode: use cancelar para pasar al plan gratuito");
        if (period == SubscriptionPeriod.ANNUAL && !plan.annualAllowed()) throw new DomainException(ErrorCode.VALIDATION, "period: este plan solo es mensual");
        return plan;
    }

    /**
     * Function: previewChange
     *
     * Previews the change with the same computation that will set the checkout's {@code start_time}.
     */
    public ChangePreview previewChange(UUID tenantId, String planCode, SubscriptionPeriod period) {
        Plan plan = purchasable(planCode, period);
        Instant now = Instant.now();
        Start s = startOf(subs.currentOf(tenantId, now), plan, period, now);
        return new ChangePreview(s.upgrade(), s.creditCents(), s.startTime() != null ? s.startTime() : now);
    }

    /**
     * When PayPal starts charging the new plan. An upgrade from a PayPal subscription discounts in days what remains of the current one
     * ({@link UpgradeCredit}): it starts after those days, or now if they do not amount to one. An upgrade from a coupon or a manual plan
     * gives no credit (nothing was paid): it is charged now. Anything else (downgrade or period change) starts at the end of the current
     * period, as before.
     */
    private Start startOf(Optional<Sub> current, Plan plan, SubscriptionPeriod period, Instant now) {
        if (current.isEmpty()) return new Start(false, 0, null);
        Sub cur = current.get();
        Plan curPlan = plans.byId(cur.planId()).orElseThrow();
        if (!isUpgrade(curPlan, plan)) {
            Instant end = cur.currentPeriodEnd();
            return new Start(false, 0, end != null && end.isAfter(now) ? end : null);
        }
        UpgradeCredit credit = creditOf(cur, curPlan, plan, period, now);
        return credit.freeDays() >= 1 ? new Start(true, credit.creditCents(), now.plus(Duration.ofDays(credit.freeDays()))) : new Start(true, 0, null);
    }

    /**
     * Unconsumed value of the current one in days of the new plan. Nothing if it is not PayPal, if it is in arrears (the current period was
     * not charged) or if its last charge was refunded.
     */
    private UpgradeCredit creditOf(Sub cur, Plan curPlan, Plan plan, SubscriptionPeriod period, Instant now) {
        if (cur.source() != SubscriptionSource.PAYPAL || cur.status() != SubscriptionStatus.ACTIVE) return UpgradeCredit.NONE;
        if (payments.latestOfSubscription(cur.id()).filter(p -> "REFUNDED".equals(p.status())).isPresent()) return UpgradeCredit.NONE;
        return UpgradeCredit.of(periodPrice(curPlan, cur.period()), periodDays(cur.period()), cur.currentPeriodEnd(), periodPrice(plan, period), periodDays(period), now);
    }

    private long periodPrice(Plan p, SubscriptionPeriod period) {
        return period == SubscriptionPeriod.ANNUAL ? billingSettings.annualPriceCents(p.monthlyPriceCents()) : p.monthlyPriceCents();
    }

    private static int periodDays(SubscriptionPeriod period) { return period == SubscriptionPeriod.ANNUAL ? 365 : 30; }

    /**
     * Function: checkout
     *
     * Opens in PayPal the subscription of a paid plan and stores it as PENDING. Reuses the PENDING checkout of the same plan and period
     * created less than {@code PENDING_REUSE} ago if PayPal still gives its approval link. The first charge is set by {@code startOf}: now
     * if it is an upgrade without credit, at the end of the current period if it is not an upgrade. Cap of {@value #CHECKOUTS_PER_HOUR}
     * PayPal subscriptions per institution per hour, counted in the database.
     *
     * Parameters:
     *
     *    tenantId - Institution that contracts.
     *    actor    - User who requests it.
     *    planCode - Plan code.
     *    period   - Monthly or annual.
     *
     * Returns:
     *
     *    The subscription id and the approval link.
     *
     * Throws:
     *
     *    DomainException - 422 if the plan is not contractable; {@code PAYPAL_NOT_CONFIGURED}; {@code BILLING_STATE} if there is a
     *    scheduled change or a current PagoPlux prepaid; {@code RATE_LIMITED} with {@code retryAfterSeconds} when the hourly cap is
     *    exceeded.
     */
    public Checkout checkout(UUID tenantId, UUID actor, String planCode, SubscriptionPeriod period) {
        Plan plan = purchasable(planCode, period);
        PayPalConfig c = config.current();
        if (!c.configured()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);

        Instant now = Instant.now();
        List<Sub> open = subs.openOf(tenantId);
        if (hasScheduledChange(open, now)) throw new DomainException(ErrorCode.BILLING_STATE);
        checkPayPalAllowed(open, now);
        Optional<Sub> reusable = open.stream().filter(s -> s.status() == SubscriptionStatus.PENDING && s.planId().equals(plan.id())
                && s.period() == period && s.createdAt().isAfter(now.minus(PENDING_REUSE))).findFirst();
        if (reusable.isPresent()) {
            try {
                PayPalClient.Subscription again = paypal.getSubscription(c, reusable.get().paypalSubscriptionId());
                if (again.approveUrl() != null) return new Checkout(reusable.get().id(), again.approveUrl());
            } catch (DomainException e) {
                log.warn("No se pudo reutilizar la suscripción pendiente {}; se crea otra", reusable.get().id());
            }
        }
        // Limit per institution per hour counting rows (holds across replicas); the reuse above creates nothing and does not count.
        List<Instant> recent = subs.paypalCreatedLastHour(tenantId, CHECKOUTS_PER_HOUR);
        if (recent.size() >= CHECKOUTS_PER_HOUR) {
            long retry = Math.max(1, Duration.between(now, recent.get(0).plus(Duration.ofHours(1))).toSeconds());
            throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", retry);
        }
        Optional<Sub> current = subs.currentOf(tenantId, now);
        Instant startTime = startOf(current, plan, period, now).startTime();
        String hostname = tenants.byId(tenantId).orElseThrow().primaryHostname();
        String base = "https://" + hostname + "/admin/billing";
        String paypalPlanId = catalog.paypalPlanId(c, plan, period);
        PayPalClient.Subscription created = paypal.createSubscription(c, paypalPlanId, tenantId.toString(), startTime, base + "?paypal=return", base + "?paypal=cancel");
        Sub pending = new Sub(UUID.randomUUID(), tenantId, plan.id(), period, SubscriptionSource.PAYPAL, SubscriptionStatus.PENDING, created.id(),
                startTime != null ? startTime : now, null, null, false, null, current.map(Sub::id).orElse(null), null, null, actor, now, now);
        subs.insert(pending);
        return new Checkout(pending.id(), created.approveUrl());
    }

    /**
     * Function: afterReturn
     *
     * Return from PayPal after approval: reconciles the subscription with what PayPal reports.
     *
     * Parameters:
     *
     *    tenantId       - Requester's institution.
     *    subscriptionId - Subscription that came back from PayPal.
     *
     * Returns:
     *
     *    The reconciled subscription.
     *
     * Throws:
     *
     *    DomainException - 404 if it does not exist or belongs to another institution.
     */
    public Sub afterReturn(UUID tenantId, UUID subscriptionId) {
        Sub s = subs.byId(subscriptionId).filter(x -> x.tenantId().equals(tenantId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return reconcile(s);
    }

    // ------------------------------------------------------------------ reconciliation (spec §6.3)

    /**
     * Function: reconcile
     *
     * Reads PayPal and applies the state. Idempotent: calling it twice changes nothing the second time. Only subscriptions of PayPal origin
     * are reconciled; the others are returned as they are.
     *
     * Parameters:
     *
     *    s - The local subscription.
     *
     * Returns:
     *
     *    The resulting row.
     */
    public Sub reconcile(Sub s) {
        // A terminal row is also read: if PayPal has it ACTIVE or SUSPENDED it charges without entitlement and must be cancelled there.
        if (s.source() != SubscriptionSource.PAYPAL) return s;
        PayPalClient.Subscription remote = paypal.getSubscription(config.current(), s.paypalSubscriptionId());
        return apply(s, remote);
    }

    /**
     * Function: apply
     *
     * Applies the remote state: ACTIVE activates or renews, SUSPENDED moves to PAST_DUE, CANCELLED or EXPIRED close the period; a
     * «stranded» row that PayPal still has ACTIVE or SUSPENDED is cancelled there. Notices go out after the commit.
     */
    Sub apply(Sub s, PayPalClient.Subscription remote) {
        String status = remote.status() == null ? "" : remote.status();
        Sub cur = subs.byId(s.id()).orElse(s);
        // «Stranded»: terminal here, or PENDING marked for cancellation because PayPal could not cancel it when it was replaced.
        boolean stranded = !cur.status().open() || (cur.status() == SubscriptionStatus.PENDING && cur.cancelAtPeriodEnd());
        if (stranded && ("ACTIVE".equals(status) || "SUSPENDED".equals(status))) return retireStranded(cur);
        // PENDING marked for retirement that PayPal still has unapproved: it does not charge and PayPal does not allow cancelling it, it is
        // closed here
        if (stranded && cur.status().open() && "APPROVAL_PENDING".equals(status)) return closePending(cur);
        Outcome o = switch (status) {
            case "ACTIVE" -> activate(s, remote);
            case "SUSPENDED" -> tx.execute(st -> pastDue(s));
            case "CANCELLED", "EXPIRED" -> tx.execute(st -> remoteEnded(s));
            default -> new Outcome(subs.byId(s.id()).orElse(s), null);   // APPROVAL_PENDING and unknown: it stays as it is
        };
        return emit(o);
    }

    /**
     * Function: retireStranded
     *
     * Current in PayPal but not here: it is cancelled there (best effort, logged). A marked PENDING is closed only if PayPal confirms.
     */
    private Sub retireStranded(Sub cur) {
        log.warn("La suscripción {} no está vigente aquí pero PayPal la tiene activa: se cancela en PayPal", cur.id());
        boolean ok = tryCancel(cur, "Suscripción no vigente");
        if (!ok || !cur.status().open()) return cur;
        return tx.execute(st -> {
            Sub fresh = locked(cur);
            if (fresh.status() != SubscriptionStatus.PENDING) return fresh;
            Sub u = fresh.with(SubscriptionStatus.CANCELLED, null, null, true);
            subs.update(u);
            changed(u.tenantId());
            return u;
        });
    }

    private Outcome activate(Sub s, PayPalClient.Subscription remote) {
        // Effects in PayPal before the write transaction, so as not to hold the lock while we wait for PayPal.
        Sub pre = subs.byId(s.id()).orElse(s);
        if (!pre.status().open()) return new Outcome(pre, null);
        boolean first = pre.status() == SubscriptionStatus.PENDING;
        // Which other open subscriptions of the institution were cancelled in PayPal (id → confirmed). Only what is confirmed is marked
        // CANCELLED locally; the rest stays open with cancel_at_period_end and the reconciliation retries it.
        Map<UUID, Boolean> cancelled = new HashMap<>();
        boolean retried = false;
        if (first) {
            for (Sub o : subs.openOf(pre.tenantId())) {
                if (!o.id().equals(pre.id()) && o.source() == SubscriptionSource.PAYPAL) cancelled.put(o.id(), tryCancel(o, "Cambio de plan"));
            }
        } else if (pre.cancelAtPeriodEnd() && pre.source() == SubscriptionSource.PAYPAL) {
            retried = tryCancel(pre, "Cancelación pendiente");   // marked to end but PayPal keeps charging: retries the cancellation
        }
        boolean cancelledNow = retried;
        return tx.execute(st -> {
            // lock order: institution, the new one, the replaced one and the others by id (same as cancel and grantManual)
            if (first) subs.lockTenant(pre.tenantId());
            Sub locked = locked(s);
            if (!locked.status().open()) return new Outcome(locked, null);
            Instant now = Instant.now();
            if (cancelledNow) subs.confirmCancel(locked.id(), now);   // only if it had the cancellation requested and pending
            Sub fresh = cancelledNow ? reread(locked) : locked;
            if (!first && cancelledNow && fresh.effectiveFrom().isAfter(now)) {   // scheduled one that never took effect and PayPal no longer charges
                Sub u = fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
                subs.update(u);
                changed(u.tenantId());
                return new Outcome(u, null);
            }
            boolean isFirst = fresh.status() == SubscriptionStatus.PENDING;
            Instant start;
            Instant end;
            if (!isFirst && periodFrozenByCancel(fresh)) {   // PayPal reports the next charge, which must not occur: the period does not move
                start = fresh.currentPeriodStart();
                end = fresh.currentPeriodEnd();
            } else {
                start = remote.startTime() != null ? remote.startTime() : (fresh.currentPeriodStart() != null ? fresh.currentPeriodStart() : now);
                // Future start (upgrade with credit or scheduled change): nothing has been charged yet, so the period ends at the first
                // charge, whatever PayPal says. If the period were lengthened (e.g. to start + period, when next_billing_time is missing),
                // cancelling right afterwards would keep the plan for an unpaid period and a second upgrade would credit those days.
                end = start.isAfter(now) ? start
                        : remote.nextBillingTime() != null ? remote.nextBillingTime() : plus(start, fresh.period());
            }
            Sub updated = fresh.with(SubscriptionStatus.ACTIVE, start, end, !isFirst && fresh.cancelAtPeriodEnd());
            if (isFirst) updated = activateFirstTime(updated, now, cancelled);
            subs.update(updated);
            changed(updated.tenantId());
            Sub done = updated;
            // A downgrade or an approved continuation does not take effect yet: «already on the plan…» is notified when it takes over
            // (expireNow).
            boolean inForceNow = !done.effectiveFrom().isAfter(now);
            return new Outcome(done, isFirst && inForceNow ? () -> notifier.activated(done) : null);
        });
    }

    /**
     * First activation: sets effective_from (upgrade = now; downgrade or period change = end of the replaced one's period), retires the
     * replaced one and any other open subscription of the institution (leftover scheduled and PENDING ones: otherwise they would charge at
     * the same time). A replaced or leftover one is marked CANCELLED only if PayPal confirmed its cancellation; otherwise it stays open
     * with cancel_at_period_end and the cancellation recorded (origin PLATFORM, pending: the fast tick retries it).
     */
    private Sub activateFirstTime(Sub s, Instant now, Map<UUID, Boolean> cancelled) {
        Optional<Sub> replaced = Optional.ofNullable(s.replacesId()).flatMap(this::lockedById).filter(r -> r.status().open());
        for (Sub other : subs.openOf(s.tenantId()).stream().sorted(Comparator.comparing(Sub::id)).toList()) {
            if (other.id().equals(s.id()) || replaced.map(r -> r.id().equals(other.id())).orElse(false)) continue;
            lockedById(other.id()).filter(f -> f.status().open()).ifPresent(f -> {
                boolean ok = f.source() != SubscriptionSource.PAYPAL || Boolean.TRUE.equals(cancelled.get(f.id()));
                subs.update(f.with(ok ? SubscriptionStatus.CANCELLED : f.status(), f.currentPeriodStart(), f.currentPeriodEnd(), true));
                if (!ok) requestPlatformCancel(f, now);
            });
        }
        if (replaced.isEmpty()) return s.withEffectiveFrom(now);
        Sub old = replaced.get();
        boolean upgrade = isUpgrade(plans.byId(old.planId()).orElseThrow(), plans.byId(s.planId()).orElseThrow());
        Instant from = upgrade || old.currentPeriodEnd() == null || !old.currentPeriodEnd().isAfter(now) ? now : old.currentPeriodEnd();
        boolean confirmed = old.source() != SubscriptionSource.PAYPAL || Boolean.TRUE.equals(cancelled.get(old.id()));
        boolean immediately = (from.equals(now) || old.status() == SubscriptionStatus.PENDING) && confirmed;
        subs.update(old.with(immediately ? SubscriptionStatus.CANCELLED : old.status(), old.currentPeriodStart(), old.currentPeriodEnd(), true));
        if (!confirmed) requestPlatformCancel(old, now);
        return s.withEffectiveFrom(from);
    }

    /**
     * Retirement that PayPal did not confirm when activating another: besides the flag, the cancellation is recorded (origin PLATFORM,
     * pending) if it did not have one, so that the fast tick retries it and a later charge is late (it is refunded). One already requested
     * is not overwritten.
     */
    private void requestPlatformCancel(Sub s, Instant now) {
        subs.requestCancel(s.id(), new Cancellation(now, CancelOrigin.PLATFORM, null, null, null, null, null));
    }

    /**
     * Function: isUpgrade
     *
     * Keeping the same plan is never an upgrade (nor does it give credit), whether or not it has a user cap (spec §4.3).
     */
    static boolean isUpgrade(Plan from, Plan to) {
        if (from.id().equals(to.id())) return false;
        if (to.kind() == PlanKind.COMMUNITY) return from.kind() != PlanKind.COMMUNITY;
        if (from.kind() == PlanKind.COMMUNITY) return false;
        return to.maxUsers() == null || (from.maxUsers() != null && to.maxUsers() > from.maxUsers());
    }

    static Instant plus(Instant start, SubscriptionPeriod period) {
        return start.atOffset(ZoneOffset.UTC).plus(period == SubscriptionPeriod.ANNUAL ? java.time.Period.ofYears(1) : java.time.Period.ofMonths(1)).toInstant();
    }

    /**
     * Function: remoteEnded
     *
     * PayPal cancelled or expired the subscription: with a paid period ahead it keeps the entitlement until its end; otherwise, it expires.
     * Inside a transaction.
     */
    private Outcome remoteEnded(Sub s) {
        Sub fresh = locked(s);
        if (!fresh.status().open()) return new Outcome(fresh, null);
        Instant now = Instant.now();
        if (fresh.status() == SubscriptionStatus.PENDING) {
            Sub u = fresh.with(SubscriptionStatus.CANCELLED, null, null, false);
            subs.update(u);
            changed(u.tenantId());
            return new Outcome(u, null);
        }
        // the cancellation is recorded in PayPal: with no cancellation requested it is recorded with origin PAYPAL already confirmed; with
        // the cancellation pending, it is confirmed
        boolean first = !cancelRequested(fresh) && subs.requestCancel(fresh.id(), new Cancellation(now, CancelOrigin.PAYPAL, null, null, null, null, now));
        if (!first) subs.confirmCancel(fresh.id(), now);
        Sub u = reread(fresh);
        if (periodAhead(u, now)) {
            if (!first) return new Outcome(u, null);
            changed(u.tenantId());
            // «plan cancelled» only if it is in force and up to date: if PayPal gave up after failed charges, the expiry is notified (spec
            // §4.8)
            boolean inForce = u.status() == SubscriptionStatus.ACTIVE && !u.effectiveFrom().isAfter(now);
            return new Outcome(u, inForce ? () -> notifier.cancelled(u) : null);
        }
        return expireNow(u);
    }

    /**
     * Cancellation rule when reconciling: with the cancellation requested, the row's period does not move even if PayPal reports another
     * (what was paid ends where it was). The only exception, a legitimate charge executed before the request, does not go through here: it
     * is extended by {@link #extendForLegitimateSale} with the sale, in the same transaction that records it.
     */
    private static boolean periodFrozenByCancel(Sub fresh) {
        return cancelRequested(fresh) && fresh.currentPeriodEnd() != null;
    }

    /**
     * Function: extendForLegitimateSale
     *
     * Legitimate charge with the cancellation requested (inside the charge's transaction, under the row lock and only if the sale was
     * recorded now; late ones never get here): a charge that is kept always gives its period, whatever the order of the cancellation, its
     * confirmation, the sweep and the sale. If it is the renewal (charged in the last {@link #RENEWAL_WINDOW} of the period or after its
     * end), the period becomes {@code [end, end + period]}, as PayPal would do from its charge date (with the cancellation already
     * confirmed PayPal answers CANCELLED and does not give the next charge). An earlier one is already reflected in the period and does not
     * move it.
     *
     * ACTIVE or PAST_DUE: it is simply lengthened. EXPIRED with the cancellation confirmed (expired because it was cancelled, e.g. by the
     * sweep when the end passed before the sale arrived): it is reopened ACTIVE, still marked, with the new period, only if that period is
     * still ahead; a row that expired long ago (the period it would pay has already ended) is not reopened. The cancellation stays
     * requested and applies to the end of the new period.
     */
    void extendForLegitimateSale(Sub fresh, Instant paidAt) {
        Instant end = fresh.currentPeriodEnd();
        if (!cancelRequested(fresh) || end == null || paidAt.isBefore(end.minus(RENEWAL_WINDOW))) return;
        Instant newEnd = plus(end, fresh.period());
        SubscriptionStatus status = fresh.status();
        if (status == SubscriptionStatus.EXPIRED) {
            boolean expiredByCancel = fresh.cancellation() != null && !fresh.cancellation().pending();
            if (!expiredByCancel || !newEnd.isAfter(Instant.now())) return;
            status = SubscriptionStatus.ACTIVE;
            log.warn("Venta legítima de la suscripción {} vencida tras su baja: se reabre hasta {}", fresh.id(), newEnd);
        } else if (status != SubscriptionStatus.ACTIVE && status != SubscriptionStatus.PAST_DUE) {
            return;
        }
        subs.update(fresh.with(status, end, newEnd, true));
        changed(fresh.tenantId());
    }

    /**
     * Function: retryRequestedCancel
     *
     * After a late charge (spec §4.1.3): PayPal has just charged, so the cancellation is requested from it again (outside any transaction),
     * whatever state the row is in (if it no longer charges, {@link #cancelStrict} takes it as good). If it accepts and the cancellation
     * was pending, it is recorded as confirmed under the lock. It does not touch the state or the period. Without confirmation it stays as
     * it was.
     */
    public Sub retryRequestedCancel(Sub s) {
        Sub cur = subs.byId(s.id()).orElse(s);
        if (cur.source() != SubscriptionSource.PAYPAL || !tryCancel(cur, "Baja pedida")) return cur;
        if (cur.cancellation() == null || !cur.cancellation().pending()) return cur;
        return tx.execute(st -> {
            Sub fresh = locked(cur);
            subs.confirmCancel(fresh.id(), Instant.now());
            return subs.byId(fresh.id()).orElse(fresh);
        });
    }

    // ------------------------------------------------------------------ fast retry of cancellations (billing tick, under its session lock)

    /**
     * Function: retryPendingCancels
     *
     * Retries the plan cancellations pending confirmation in PayPal, oldest first (like those of memberships). For each one, PayPal is
     * read: if it no longer charges (or does not know it) it is confirmed; if it keeps charging, the cancellation is requested and
     * confirmed if PayPal accepts it. Only PayPal outages count ({@link PayPalGateway#outage}): after
     * {@link #MAX_CONSECUTIVE_PAYPAL_FAILURES} consecutive ones the pass stops and the rest waits for the next tick. A rejection specific
     * to one row (4xx) is logged and skipped without counting.
     */
    public void retryPendingCancels() {
        int outages = 0;
        for (Sub s : subs.pendingCancels(MAX_CANCEL_RETRIES_PER_TICK)) {
            try {
                retryCancel(s);
                outages = 0;
            } catch (RuntimeException e) {
                if (!PayPalGateway.outage(e)) {
                    log.warn("Reintento de bajas: PayPal rechazó la del plan {} ({}); se salta", s.id(), e.getClass().getSimpleName());
                    continue;
                }
                log.warn("Reintento de bajas: plan {} no procesado ({})", s.id(), e.getClass().getSimpleName());
                if (++outages >= MAX_CONSECUTIVE_PAYPAL_FAILURES) {
                    log.warn("Reintento de bajas de planes: {} fallos seguidos de PayPal; el resto espera al siguiente tic", outages);
                    return;
                }
            }
        }
    }

    /**
     * Function: retryCancel
     *
     * Retries a pending cancellation; if PayPal fails, it throws (the caller distinguishes outage from rejection). It does nothing if it is
     * no longer pending.
     */
    private void retryCancel(Sub s) {
        Sub cur = subs.byId(s.id()).orElse(s);
        if (!cur.status().open() || cur.cancellation() == null || !cur.cancellation().pending() || !chargedByPayPal(cur)) return;
        PayPalStatus remote = null;
        try {
            remote = PayPalStatus.of(paypal.getSubscription(config.current(), cur.paypalSubscriptionId()).status());
        } catch (DomainException e) {
            if (!notFound(e)) throw e;
        }
        if (remote != null && !remote.notCharging()) cancelStrict(cur, "Baja pedida");
        emit(confirmed(cur));
    }

    /**
     * Function: markPastDue
     *
     * Moves an ACTIVE subscription to PAST_DUE (failed payment or suspended in PayPal) and notifies of the failure after the commit. If it
     * was not ACTIVE nothing changes. The entitlement is kept during the grace period ({@code billing.grace_days}).
     */
    public Sub markPastDue(Sub s) { return emit(tx.execute(st -> pastDue(s))); }

    private Outcome pastDue(Sub s) {
        Sub fresh = locked(s);
        if (fresh.status() != SubscriptionStatus.ACTIVE) return new Outcome(fresh, null);
        Sub u = fresh.with(SubscriptionStatus.PAST_DUE, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        changed(u.tenantId());
        return new Outcome(u, () -> notifier.paymentFailed(u));
    }

    /**
     * Function: expire
     *
     * Expires the subscription if it is still open, under the row lock; see {@link #expireNow}.
     */
    public Sub expire(Sub s) {
        return emit(tx.execute(st -> {
            Sub fresh = locked(s);
            return fresh.status().open() ? expireNow(fresh) : new Outcome(fresh, null);
        }));
    }

    /**
     * Function: expireNow
     *
     * Expires the row (already under its lock). The notice depends on what is in force afterwards: if another subscription is already in
     * force (downgrade or continuation after a coupon), the institution does not move to the free plan; the one that takes over is notified
     * if it started right when this one ended (in an upgrade it was already notified on approval) and never «moved to the free plan».
     */
    private Outcome expireNow(Sub fresh) {
        Sub u = fresh.with(SubscriptionStatus.EXPIRED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        changed(u.tenantId());
        if (fresh.status() == SubscriptionStatus.PENDING) return new Outcome(u, null);
        Optional<Sub> successor = subs.currentOf(u.tenantId(), Instant.now()).filter(n -> !n.id().equals(u.id()));
        if (successor.isEmpty()) return new Outcome(u, () -> notifier.expired(u));
        Sub next = successor.get();
        boolean tookOver = u.currentPeriodEnd() != null && !next.effectiveFrom().isBefore(u.currentPeriodEnd());
        return new Outcome(u, tookOver ? () -> notifier.activated(next) : null);
    }

    // ------------------------------------------------------------------ cancel (spec §6.4, §4.1, §4.6) and manual (spec §6.6)

    /**
     * Function: cancelRequested
     *
     * Does it have the cancellation requested? Also those marked without cancellation data: the ones replaced by a plan change and those
     * marked before the cancellation was recorded (unknown origin).
     */
    static boolean cancelRequested(Sub s) { return s.cancelAtPeriodEnd() || s.cancellation() != null; }

    /**
     * Function: cancel
     *
     * The institution's «Cancel plan» (origin SELF, optional reason): see {@link #requestCancel}. It never fails because PayPal fails. 409
     * BILLING_STATE if there is nothing left to cancel (free plan or already cancelled).
     */
    public void cancel(UUID tenantId, UUID actor, CancelReason reason) {
        if (!requestCancel(tenantId, CancelOrigin.SELF, reason == null ? CancelReason.NONE : reason, actor)) {
            throw new DomainException(ErrorCode.BILLING_STATE);
        }
    }

    /**
     * Function: cancelForSuspension
     *
     * Suspended institution (spec §4.5): the same cancellation with origin TENANT_SUSPENDED, without a reason or the «plan cancelled»
     * notice. The paid plan is kept until its end and the charge does not resume on its own. It never throws: what PayPal does not confirm
     * is retried by the fast tick.
     */
    public void cancelForSuspension(UUID tenantId) {
        try {
            requestCancel(tenantId, CancelOrigin.TENANT_SUSPENDED, CancelReason.NONE, null);
        } catch (RuntimeException e) {
            log.warn("Institución suspendida: no se pudo cortar el cobro del plan de {} ({})", tenantId, e.getClass().getSimpleName());
        }
    }

    /**
     * Function: requestCancel
     *
     * Cancellation with the intent first (spec §4.1). The current one without a cancellation requested records it (origin, reason, who;
     * pending if PayPal charges it, confirmed if not) in a short transaction under the institution's and the row's lock; afterwards,
     * outside any transaction, PayPal is asked to cancel that one and whatever is not yet in force (scheduled change and PENDING
     * checkouts), without throwing if it fails. Finally, under the same locks, what is not yet in force and PayPal confirmed is closed, the
     * rest is left open and marked (the sweep retries it), the current one's cancellation is recorded as confirmed if PayPal accepted it
     * and, with no paid period ahead, it expires. If PayPal does not confirm it, it stays pending and {@link #retryPendingCancels} retries
     * it. The «plan cancelled» notice goes out after the commit, only once and only with origin SELF. {@code false} if there was nothing to
     * cancel.
     */
    private boolean requestCancel(UUID tenantId, CancelOrigin origin, CancelReason reason, UUID actor) {
        Instant now = Instant.now();
        // What is not yet in force is closed: the scheduled change (future ACTIVE) and every PENDING checkout, whether or not it has a
        // future effective_from.
        List<Sub> notYet = subs.openOf(tenantId).stream()
                .filter(s -> s.status() == SubscriptionStatus.PENDING || (s.status() == SubscriptionStatus.ACTIVE && s.effectiveFrom().isAfter(now)))
                .sorted(Comparator.comparing(Sub::id)).toList();
        // The current one is recorded if it does not have the cancellation requested or, if there is something not yet in force to close,
        // if it is marked without cancellation data (the one replaced by a scheduled change): with the change closed, this cancellation is
        // the institution's and carries its reason and its notice.
        boolean recordFlagged = !notYet.isEmpty();
        Optional<Sub> ending = subs.currentOf(tenantId, now).filter(s -> recordable(s, recordFlagged));
        if (notYet.isEmpty() && ending.isEmpty()) return false;
        Optional<Sub> requested = ending.isEmpty() ? Optional.empty() : tx.execute(st -> {
            subs.lockTenant(tenantId);
            Sub fresh = locked(ending.get());
            if (!fresh.status().open() || !recordable(fresh, recordFlagged)) return Optional.<Sub>empty();   // another request got there first
            boolean atPayPal = chargedByPayPal(fresh);
            subs.requestCancel(fresh.id(), new Cancellation(now, origin, reason.code(), reason.text(), actor, null, atPayPal ? null : now));
            changed(tenantId);
            return Optional.of(reread(fresh));
        });
        if (notYet.isEmpty() && requested.isEmpty()) return false;
        // Which pending ones were confirmed as «not charging» in PayPal; the ones that were not are left open and marked for the sweep to
        // cancel them (an approved one that PayPal did not let be cancelled would keep charging if closed blindly).
        Set<UUID> settled = new HashSet<>();
        for (Sub s : notYet) if (tryCancel(s, "Cancelación del plan")) settled.add(s.id());
        boolean stopped = requested.filter(SubscriptionService::chargedByPayPal).map(s -> tryCancel(s, "Cancelación del plan")).orElse(false);
        // under the institution's lock: first those not yet in force (by id) and then the current one
        Optional<Outcome> ended = tx.execute(st -> {
            subs.lockTenant(tenantId);
            closeNotYet(notYet, settled, new Cancellation(Instant.now(), origin, reason.code(), reason.text(), actor, null, null));
            Optional<Outcome> o = requested.map(r -> {
                Sub fresh = locked(r);
                if (stopped) subs.confirmCancel(fresh.id(), Instant.now());
                return endIfNothingPaidAhead(reread(fresh));
            });
            changed(tenantId);
            return o;
        });
        ended.ifPresent(o -> {
            Sub s = emit(o);
            if (origin == CancelOrigin.SELF && s.status().open() && periodAhead(s, Instant.now())) emit(new Outcome(s, () -> notifier.cancelled(s)));
        });
        return true;
    }

    /** Can the cancellation be recorded on the row? Without a cancellation requested, or marked without cancellation data if {@code flagged}. */
    private static boolean recordable(Sub s, boolean flagged) {
        return !cancelRequested(s) || (flagged && s.cancellation() == null);
    }

    /**
     * Closes what is not yet in force and PayPal confirmed does not charge; the rest stays open, marked and with the cancellation recorded
     * ({@code pending}, of the same origin as the action) if it did not have one: this way it enters the fast tick, which confirms and
     * closes it, and a later charge is late. Under the institution's lock.
     */
    private void closeNotYet(List<Sub> notYet, Set<UUID> settled, Cancellation pending) {
        for (Sub s : notYet) {
            Sub fresh = locked(s);
            if (!fresh.status().open()) continue;
            // One that was PENDING and meanwhile became active (it was approved and the webhook arrived) can already charge: it is not
            // closed without a cancellation in PayPal.
            boolean closable = settled.contains(s.id()) && (s.status() != SubscriptionStatus.PENDING || fresh.status() == SubscriptionStatus.PENDING);
            if (closable) subs.update(fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true));
            else subs.requestCancel(fresh.id(), pending);   // flag and record; one already requested is not overwritten
        }
    }

    /**
     * With the cancellation already confirmed and no paid period ahead, the row expires on the spot (spec §4.1.4, no grace): a PAST_DUE (it
     * no longer charged) or one that PayPal does not charge. An ACTIVE PayPal one whose period has just passed does not expire here: PayPal
     * may have charged the renewal right before the cancellation and its sale may not have arrived yet; the sweep expires it
     * ({@link #expireIfDue}) and, if the sale arrives later, it is reopened by {@link #extendForLegitimateSale}. Under the row lock.
     */
    private Outcome endIfNothingPaidAhead(Sub fresh) {
        boolean expirable = fresh.status() == SubscriptionStatus.PAST_DUE || (fresh.status() == SubscriptionStatus.ACTIVE && !chargedByPayPal(fresh));
        boolean confirmed = fresh.cancellation() != null && !fresh.cancellation().pending();
        return expirable && confirmed && !periodAhead(fresh, Instant.now()) ? expireNow(fresh) : new Outcome(fresh, null);
    }

    /**
     * The cancellation is already recorded in PayPal: it is noted under the lock. What is not yet in force (a PENDING checkout or a
     * scheduled change, ACTIVE with a future effective_from) is closed CANCELLED, as in {@link #activate}: it never took effect and PayPal
     * no longer charges it. The rest expires if it has no paid period ahead. Only after a confirmation from PayPal (cancellation accepted,
     * or PayPal no longer charging).
     */
    private Outcome confirmed(Sub s) {
        return tx.execute(st -> {
            Sub fresh = locked(s);
            Instant now = Instant.now();
            subs.confirmCancel(fresh.id(), now);
            Sub r = reread(fresh);
            if (r.status().open() && (r.status() == SubscriptionStatus.PENDING || r.effectiveFrom().isAfter(now))) {
                Sub u = r.with(SubscriptionStatus.CANCELLED, r.currentPeriodStart(), r.currentPeriodEnd(), true);
                subs.update(u);
                changed(u.tenantId());
                return new Outcome(u, null);
            }
            return endIfNothingPaidAhead(r);
        });
    }

    // ------------------------------------------------------------------ «Keep my plan» (spec §4.3, last paragraph)

    /**
     * Function: keep
     *
     * Contracts the cancelled plan again (same plan and periodicity) with the first charge at the end of the already paid period: it is a
     * normal checkout that is not an upgrade ({@link #isUpgrade} with the same plan is false), so it gives no credit and starts at
     * {@code current_period_end}. 409 BILLING_STATE if the current one has no cancellation requested, is not PayPal, has no paid days left,
     * there is already a scheduled change or the plan can no longer be contracted.
     */
    public Checkout keep(UUID tenantId, UUID actor) {
        Instant now = Instant.now();
        Sub cur = subs.currentOf(tenantId, now).filter(s -> keepable(s, now)).orElseThrow(() -> new DomainException(ErrorCode.BILLING_STATE));
        if (subs.scheduledOf(tenantId, now).isPresent()) throw new DomainException(ErrorCode.BILLING_STATE);
        Plan plan = repurchasable(cur).orElseThrow(() -> new DomainException(ErrorCode.BILLING_STATE));
        return checkout(tenantId, actor, plan.code(), cur.period());
    }

    /** Is «Keep my plan» offered? The same conditions as {@link #keep}. */
    private boolean keepAvailable(Sub current, Sub scheduled, Instant now) {
        return current != null && scheduled == null && keepable(current, now) && repurchasable(current).isPresent();
    }

    /** PayPal, with the cancellation requested and with paid days ahead. */
    private static boolean keepable(Sub s, Instant now) {
        return s.source() == SubscriptionSource.PAYPAL && cancelRequested(s) && periodAhead(s, now);
    }

    /** The subscription's plan if it can still be contracted through PayPal at its periodicity. */
    private Optional<Plan> repurchasable(Sub s) {
        return plans.byId(s.planId()).flatMap(p -> catalog.activeByCode(p.code()))
                .filter(p -> p.kind() != PlanKind.FREE && p.monthlyPriceCents() > 0 && (s.period() != SubscriptionPeriod.ANNUAL || p.annualAllowed()));
    }

    /**
     * Function: grantManual
     *
     * Manual grant from the portal: creates an ACTIVE MANUAL subscription until {@code periodEnd} and cancels (in PayPal and here)
     * everything open. If PayPal fails when cancelling, nothing is granted. Activation notice after the commit.
     *
     * Parameters:
     *
     *    tenantId  - Institution that receives the plan.
     *    actor     - Superadministrator who grants it.
     *    planCode  - Active paid plan (not the free one).
     *    period    - Monthly or annual; annual requires the plan to allow it.
     *    periodEnd - End of the period, in the future.
     *    note      - Internal note.
     *
     * Returns:
     *
     *    The granted subscription.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION} with the field ({@code planCode}, {@code period} or {@code periodEnd}).
     */
    public Sub grantManual(UUID tenantId, UUID actor, String planCode, SubscriptionPeriod period, Instant periodEnd, String note) {
        Plan plan = plans.byCode(planCode).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "planCode"));
        if (plan.kind() == PlanKind.FREE || !plan.active()) throw new DomainException(ErrorCode.VALIDATION, "planCode");
        if (period == SubscriptionPeriod.ANNUAL && !plan.annualAllowed()) throw new DomainException(ErrorCode.VALIDATION, "period: este plan solo es mensual");
        if (periodEnd == null || !periodEnd.isAfter(Instant.now())) throw new DomainException(ErrorCode.VALIDATION, "periodEnd");
        Instant now = Instant.now();
        List<Sub> open = subs.openOf(tenantId);
        open.forEach(o -> cancelRemote(o, "Suscripción manual del portal"));   // if PayPal fails, nothing is granted
        Sub granted = new Sub(UUID.randomUUID(), tenantId, plan.id(), period, SubscriptionSource.MANUAL, SubscriptionStatus.ACTIVE, null, now, now, periodEnd, false,
                null, null, null, note, actor, now, now);
        tx.executeWithoutResult(st -> {
            subs.lockTenant(tenantId);
            for (Sub o : open) {
                Sub fresh = locked(o);
                if (fresh.status().open()) subs.update(fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true));
            }
            subs.insert(granted);
            changed(tenantId);
        });
        emit(new Outcome(granted, () -> notifier.activated(granted)));
        return granted;
    }

    // ------------------------------------------------------------------ prepaid with PagoPlux (spec 2026-11-18 §4.6 PLAN)

    /**
     * Function: checkPrepaidAllowed
     *
     * Prepaid rules against what the institution has open: a current or already approved PayPal one (ACTIVE, PAST_DUE or scheduled) ⇒ 409
     * BILLING_STATE, the institution cancels it first; a PAGOPLUX of another plan ⇒ 409 (Plan 1: the superadministrator grants by hand). A
     * PayPal checkout still PENDING does not charge and does not block: it is closed when the payment is recorded. No side effects.
     */
    static void checkPrepaidAllowed(List<Sub> open, Plan plan) {
        if (prepaidBlock(open, plan).isPresent()) throw new DomainException(ErrorCode.BILLING_STATE);
    }

    /**
     * Constants: Reasons of prepaidBlock
     *
     *    PAYPAL_ACTIVE       - There is a current or approved PayPal subscription.
     *    PAGOPLUX_OTHER_PLAN - There is a PagoPlux prepaid of another plan.
     */
    static final String PAYPAL_ACTIVE = "PAYPAL_ACTIVE";
    static final String PAGOPLUX_OTHER_PLAN = "PAGOPLUX_OTHER_PLAN";

    /**
     * Function: prepaidBlock
     *
     * Why {@link #checkPrepaidAllowed} would reject the prepaid of {@code plan} ({@value #PAYPAL_ACTIVE} or {@value #PAGOPLUX_OTHER_PLAN});
     * empty if not. No side effects.
     */
    static Optional<String> prepaidBlock(List<Sub> open, Plan plan) {
        for (Sub s : open) {
            if (!s.status().open()) continue;
            if (s.source() == SubscriptionSource.PAYPAL && s.status() != SubscriptionStatus.PENDING) return Optional.of(PAYPAL_ACTIVE);
            if (s.source() == SubscriptionSource.PAGOPLUX && !s.planId().equals(plan.id())) return Optional.of(PAGOPLUX_OTHER_PLAN);
        }
        return Optional.empty();
    }

    /** Reason of the 409 of {@link #checkPayPalAllowed}: the interface distinguishes it from the rest of {@code BILLING_STATE}. */
    static final String PAGOPLUX_PREPAID = "PAGOPLUX_PREPAID";
    /** Reason of {@link #hasScheduledChange} in the checkout options (the 409 of the PayPal checkout does not carry it). */
    static final String SCHEDULED_CHANGE = "SCHEDULED_CHANGE";

    /**
     * A live scheduled change (already approved in PayPal): the PayPal checkout rejects it, it is cancelled first with /cancel, because two
     * PayPal subscriptions with the same start would charge at the same time. No side effects.
     */
    static boolean hasScheduledChange(List<Sub> open, Instant now) {
        return open.stream().anyMatch(o -> o.status() == SubscriptionStatus.ACTIVE && o.effectiveFrom().isAfter(now));
    }

    /**
     * Function: prepaidPeriodAhead
     *
     * End of the PagoPlux prepaid's period for which {@link #checkPayPalAllowed} would reject a PayPal checkout; empty if not. No side
     * effects.
     */
    static Optional<Instant> prepaidPeriodAhead(List<Sub> open, Instant now) {
        for (Sub s : open) {
            if (s.source() == SubscriptionSource.PAGOPLUX && s.status() == SubscriptionStatus.ACTIVE && s.currentPeriodEnd() != null
                    && s.currentPeriodEnd().isAfter(now)) {
                return Optional.of(s.currentPeriodEnd());
            }
        }
        return Optional.empty();
    }

    /**
     * The symmetric rule for a PayPal checkout: with a current {@code PAGOPLUX} with a period ahead ⇒ 409 BILLING_STATE (reason
     * {@value #PAGOPLUX_PREPAID} and the end of the period), because its first activation would retire the prepaid row and the institution
     * would lose what it already paid (the upgrade credit exists only for PayPal; PagoPlux's is left for Plan 2). With an expired period it
     * does not block. No side effects.
     */
    static void checkPayPalAllowed(List<Sub> open, Instant now) {
        Optional<Instant> end = prepaidPeriodAhead(open, now);
        if (end.isPresent()) throw new DomainException(ErrorCode.BILLING_STATE).withProperty("reason", PAGOPLUX_PREPAID).withProperty("periodEnd", end.get().toString());
    }

    /** {@link #checkPrepaidAllowed} with what is open now (read without a lock, for the quote). */
    void checkPrepaidAllowed(UUID tenantId, Plan plan) { checkPrepaidAllowed(subs.openOf(tenantId), plan); }

    /**
     * Why {@code plan} could not be paid now with each method (null = it can), with the same rules that reject on payment: the PagoPlux
     * prepaid ({@link #prepaidBlock}) and the PayPal checkout (first {@link #hasScheduledChange}, then {@link #checkPayPalAllowed}, with
     * the end of the prepaid period in {@code payPalPeriodEnd}). Read without a lock, no side effects.
     */
    public record PlanBlocks(String pagoPlux, String payPal, Instant payPalPeriodEnd) { }

    PlanBlocks planBlocks(UUID tenantId, Plan plan) {
        Instant now = Instant.now();
        List<Sub> open = subs.openOf(tenantId);
        String pagoPlux = prepaidBlock(open, plan).orElse(null);
        if (hasScheduledChange(open, now)) return new PlanBlocks(pagoPlux, SCHEDULED_CHANGE, null);
        Instant end = prepaidPeriodAhead(open, now).orElse(null);
        return new PlanBlocks(pagoPlux, end != null ? PAGOPLUX_PREPAID : null, end);
    }

    private record Prepaid(UUID paymentId, Sub created) { }

    /**
     * Function: activatePrepaid
     *
     * Records a one-time PagoPlux plan payment and its effect in a single transaction under the institution's lock, without PayPal calls.
     * First the payment ({@code PLATFORM_PLAN}, {@code provider = 'PAGOPLUX'}, {@code external_ref = transactionId}, null
     * {@code paypal_sale_id}): the partial unique index decides. If it already existed (retry, also overlapping with a call still in
     * progress), it returns its id without repeating anything. If it was inserted now: with a current PAGOPLUX of the same plan it extends
     * it in the same row ({@code [max(end, now), +period)}, resetting the expiry notice); otherwise, it retires what is open (coupon,
     * manual or unapproved PayPal checkout: CANCELLED and marked, like {@link #grantManual}) and creates an ACTIVE {@code PAGOPLUX} from
     * now. With a current PayPal one or a PAGOPLUX of another plan ({@link #checkPrepaidAllowed}) it throws 409 and nothing is left
     * written. «Plan activated» only on creation, after the commit. Returns the {@code billing_payment} id.
     *
     * Parameters:
     *
     *    tenantId      - Institution that paid.
     *    actor         - User who paid, if known.
     *    planCode      - Plan paid; it cannot be the free one.
     *    period        - Monthly or annual.
     *    transactionId - PagoPlux {@code id_transaccion}, which is the idempotent external reference.
     *    amountCents   - Amount charged, positive.
     *    paidAt        - Payment time; if null, now.
     *
     * Returns:
     *
     *    The {@code billing_payment} id, new or the one already recorded.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION} if the transaction, amount, period or plan is missing; 409 {@code BILLING_STATE} if there is
     *    a current PayPal one or a prepaid of another plan.
     */
    public UUID activatePrepaid(UUID tenantId, UUID actor, String planCode, SubscriptionPeriod period, String transactionId, int amountCents, Instant paidAt) {
        if (transactionId == null || transactionId.isBlank()) throw new DomainException(ErrorCode.VALIDATION, "transactionId");
        if (amountCents <= 0) throw new DomainException(ErrorCode.VALIDATION, "amountCents");
        if (period == null) throw new DomainException(ErrorCode.VALIDATION, "period");
        // The money was already charged: a plan deactivated after being quoted is recorded anyway; only what could never have been quoted
        // is rejected.
        Plan plan = plans.byCode(planCode).filter(p -> p.kind() != PlanKind.FREE).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "planCode"));
        Instant paid = paidAt != null ? paidAt : Instant.now();
        Prepaid done = tx.execute(st -> {
            subs.lockTenant(tenantId);
            UUID paymentId = UUID.randomUUID();
            PaymentStore.Payment payment = new PaymentStore.Payment(paymentId, tenantId, null, "PLATFORM_PLAN", amountCents, null, "COMPLETED", paid, null);
            if (!payments.insertExternalIfAbsent(payment, PaymentStore.PROVIDER_PAGOPLUX, transactionId)) {
                return new Prepaid(payments.idByExternal(PaymentStore.PROVIDER_PAGOPLUX, transactionId).orElseThrow(), null);
            }
            List<Sub> open = new ArrayList<>();
            for (Sub o : subs.openOf(tenantId).stream().sorted(Comparator.comparing(Sub::id)).toList()) {
                Sub fresh = locked(o);
                if (fresh.status().open()) open.add(fresh);
            }
            checkPrepaidAllowed(open, plan);   // throws: the payment is rolled back too
            Instant now = Instant.now();
            Optional<Sub> same = open.stream().filter(s -> s.source() == SubscriptionSource.PAGOPLUX && s.planId().equals(plan.id())).findFirst();
            Sub target;
            Sub created = null;
            if (same.isPresent()) {
                Sub cur = same.get();
                boolean running = cur.currentPeriodEnd() != null && cur.currentPeriodEnd().isAfter(now);
                Instant from = running ? cur.currentPeriodEnd() : now;
                target = cur.with(SubscriptionStatus.ACTIVE, running ? cur.currentPeriodStart() : now, plus(from, period), false).withExpiringNotified(null);
                subs.update(target);
                if (cancelRequested(cur)) subs.clearCancel(cur.id());   // paying again voids the prepaid's requested cancellation
            } else {
                String note = ("PagoPlux " + transactionId);
                created = new Sub(UUID.randomUUID(), tenantId, plan.id(), period, SubscriptionSource.PAGOPLUX, SubscriptionStatus.ACTIVE, null, now, now,
                        plus(now, period), false, null, null, null, note.length() > 500 ? note.substring(0, 500) : note, actor, now, now);
                target = created;
            }
            for (Sub o : open) {
                if (!o.id().equals(target.id())) subs.update(o.with(SubscriptionStatus.CANCELLED, o.currentPeriodStart(), o.currentPeriodEnd(), true));
            }
            if (created != null) subs.insert(created);
            payments.linkSubscription(paymentId, target.id());
            changed(tenantId);
            return new Prepaid(paymentId, created);
        });
        if (done.created() != null) emit(new Outcome(done.created(), () -> notifier.activated(done.created())));
        return done.paymentId();
    }

    /**
     * Function: revokeManual
     *
     * Revokes the institution's open MANUAL subscriptions: expires them under the lock and notifies after the commit.
     *
     * Parameters:
     *
     *    tenantId - Institution whose manual plan is withdrawn.
     *
     * Throws:
     *
     *    DomainException - 409 {@code BILLING_STATE} if it has no open manual one.
     */
    public void revokeManual(UUID tenantId) {
        List<Sub> manual = subs.openOf(tenantId).stream().filter(s -> s.source() == SubscriptionSource.MANUAL).toList();
        if (manual.isEmpty()) throw new DomainException(ErrorCode.BILLING_STATE);
        List<Outcome> done = tx.execute(st -> {
            subs.lockTenant(tenantId);
            List<Outcome> out = new ArrayList<>();
            for (Sub m : manual) {
                Sub fresh = locked(m);
                if (fresh.status().open()) out.add(expireNow(fresh));
            }
            return out;
        });
        done.forEach(this::emit);
    }

    /**
     * Function: writeUnderTenantLock
     *
     * Write without PayPal that grants a new subscription (coupon redemption): a single transaction under the institution's lock (that one
     * first, then those of each subscription that {@code write} locks) and activation notice after the commit. {@code write} runs already
     * under the lock and returns the granted subscription; if it throws, nothing is written and nothing is invalidated.
     */
    Sub writeUnderTenantLock(UUID tenantId, java.util.function.Supplier<Sub> write) {
        Sub granted = tx.execute(st -> {
            subs.lockTenant(tenantId);
            Sub s = write.get();
            changed(tenantId);
            return s;
        });
        return emit(new Outcome(granted, () -> notifier.activated(granted)));
    }

    // ------------------------------------------------------------------ sweep (spec §6.5)

    /**
     * Function: isDue
     *
     * Is it due to expire now? ACTIVE/PAST_DUE with a known end; PAYPAL only if it is marked to end (ACTIVE) or the grace period has passed
     * (PAST_DUE).
     */
    static boolean isDue(Sub s, Instant now, Duration grace) {
        if (s.currentPeriodEnd() == null || (s.status() != SubscriptionStatus.ACTIVE && s.status() != SubscriptionStatus.PAST_DUE)) return false;
        if (s.source() != SubscriptionSource.PAYPAL) return s.currentPeriodEnd().isBefore(now);
        return s.status() == SubscriptionStatus.PAST_DUE ? s.currentPeriodEnd().plus(grace).isBefore(now)
                : s.cancelAtPeriodEnd() && s.currentPeriodEnd().isBefore(now);
    }

    /**
     * Function: expireIfDue
     *
     * Expires the subscription if it is due. COUPON/MANUAL: local expiry. PAYPAL, without touching the local state until confirmed in
     * PayPal:
     *
     * - Marked {@code cancel_at_period_end} (wants to end): it is cancelled in PayPal and only with the cancellation confirmed (or already
     *   cancelled or unknown there) does it move to EXPIRED; if it is not confirmed, it stays open and marked and the sweep retries it.
     * - Not marked (local state possibly stale, e.g. a lost recovery webhook): PayPal is read first; ACTIVE ⇒ it is applied (renewed) and
     *   neither cancelled nor expired; SUSPENDED/CANCELLED/EXPIRED ⇒ the same confirmed cancellation as above.
     *
     * PayPal calls stay outside the transaction; the local change is re-read and revalidated under the lock.
     */
    public Sub expireIfDue(Sub s, Duration grace) {
        Sub cur = subs.byId(s.id()).orElse(s);
        if (!isDue(cur, Instant.now(), grace)) return cur;
        if (cur.source() == SubscriptionSource.PAYPAL) {
            if (!cur.cancelAtPeriodEnd()) {
                PayPalClient.Subscription remote = null;
                try {
                    remote = paypal.getSubscription(config.current(), cur.paypalSubscriptionId());
                } catch (DomainException e) {
                    if (!notFound(e)) throw e;   // PayPal no longer knows it: it does not charge, it moves to the confirmed cancellation
                }
                if (remote != null) {
                    String st = remote.status() == null ? "" : remote.status();
                    if ("ACTIVE".equals(st)) return apply(cur, remote);   // renewed: the local state was stale
                    if (!st.equals("SUSPENDED") && !st.equals("CANCELLED") && !st.equals("EXPIRED")) return cur;
                }
            }
            if (!tryCancel(cur, "Suscripción vencida")) return keepOpenFlagged(cur);
        }
        return emit(tx.execute(st -> {
            Sub fresh = locked(cur);
            if (!isDue(fresh, Instant.now(), grace)) return new Outcome(fresh, null);
            subs.confirmCancel(fresh.id(), Instant.now());   // PayPal no longer charges it: if it had the cancellation pending, it is left confirmed
            return expireNow(reread(fresh));
        }));
    }

    /**
     * Function: keepOpenFlagged
     *
     * The cancellation in PayPal was not confirmed: the row stays open and marked (and with a new {@code updated_at}) for the sweep to
     * retry it.
     */
    private Sub keepOpenFlagged(Sub cur) {
        return tx.execute(st -> {
            Sub fresh = locked(cur);
            if (!fresh.status().open()) return fresh;
            Sub u = fresh.with(fresh.status(), fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
            subs.update(u);
            if (!fresh.cancelAtPeriodEnd()) changed(u.tenantId());
            return u;
        });
    }

    /**
     * Function: markExpiring
     *
     * One-time «expires soon» notice of a COUPON/MANUAL: marks and notifies under the lock, so two nodes do not duplicate it. If there is
     * already an approved change that starts later («Contract a plan…» would be false), it is still marked but without a notice.
     */
    public Sub markExpiring(Sub s) {
        return emit(tx.execute(st -> {
            Sub fresh = locked(s);
            if (!fresh.status().open() || fresh.expiringNotifiedAt() != null) return new Outcome(fresh, null);
            Sub u = fresh.withExpiringNotified(Instant.now());
            subs.update(u);
            boolean succeeded = subs.scheduledOf(u.tenantId(), Instant.now()).filter(n -> !n.id().equals(u.id())).isPresent();
            return new Outcome(u, succeeded ? null : () -> notifier.expiring(u));
        }));
    }

    /**
     * Function: abandonPending
     *
     * PENDING unapproved after 24 h. PayPal is read first: if the person approved late (ACTIVE) or PayPal already closed it, it is
     * reconciled as usual. If it is still APPROVAL_PENDING (or PayPal no longer knows it) it is closed only here, without requesting the
     * cancellation: an unapproved subscription cannot charge and PayPal only allows cancelling ACTIVE/SUSPENDED (R22). If it is approved
     * later, the return or the webhook see it «stranded» and {@link #retireStranded} cancels it in PayPal. If it cannot be read, it is left
     * as it is (not closed blindly).
     */
    public Sub abandonPending(Sub s) {
        Sub cur = subs.byId(s.id()).orElse(s);
        if (cur.status() != SubscriptionStatus.PENDING) return cur;
        if (cur.source() == SubscriptionSource.PAYPAL) {
            PayPalClient.Subscription remote = null;
            try {
                remote = paypal.getSubscription(config.current(), cur.paypalSubscriptionId());
            } catch (DomainException e) {
                if (!notFound(e)) throw e;
            }
            if (remote != null && !"APPROVAL_PENDING".equals(remote.status())) return apply(cur, remote);
        }
        return closePending(cur);
    }

    /**
     * Function: closePending
     *
     * Closes (CANCELLED, marked) a PENDING that does not charge, re-reading it under its lock: if it became active in the meantime, it is
     * not touched.
     */
    private Sub closePending(Sub cur) {
        return tx.execute(st -> {
            Sub fresh = locked(cur);
            if (fresh.status() != SubscriptionStatus.PENDING) return fresh;
            Sub u = fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
            subs.update(u);
            changed(u.tenantId());
            return u;
        });
    }

    // ------------------------------------------------------------------ utilities

    /** Under the subscription's advisory lock (requires a transaction), re-reads the row; {@code fallback} if it no longer exists. */
    private Sub locked(Sub s) {
        subs.lock(s.id());
        return subs.byId(s.id()).orElse(s);
    }

    /** Re-reads the row after {@code requestCancel}/{@code confirmCancel} (which do not go through the record); inside the transaction and under the lock. */
    private Sub reread(Sub s) { return subs.byId(s.id()).orElse(s); }

    /** Does PayPal charge it? (PayPal one with its subscription created there). */
    private static boolean chargedByPayPal(Sub s) { return s.source() == SubscriptionSource.PAYPAL && s.paypalSubscriptionId() != null; }

    /** Does it have a paid period ahead? */
    private static boolean periodAhead(Sub s, Instant now) { return s.currentPeriodEnd() != null && s.currentPeriodEnd().isAfter(now); }

    private Optional<Sub> lockedById(UUID id) {
        subs.lock(id);
        return subs.byId(id);
    }

    /**
     * Cancels the subscription in PayPal and propagates the failure. No-op if it is not a PayPal one. PayPal only allows cancelling
     * ACTIVE/SUSPENDED (422 SUBSCRIPTION_STATUS_INVALID for the rest), so it is not an error that it no longer charges: CANCELLED, EXPIRED,
     * unknown or still APPROVAL_PENDING (unapproved it does not charge; if approved later, {@link #retireStranded} reconciles it, R22). A
     * local PENDING is read first and, if it is still unapproved, the cancellation is not even attempted.
     */
    private void cancelStrict(Sub s, String reason) {
        if (s.source() != SubscriptionSource.PAYPAL) return;
        PayPalConfig c = config.current();
        if (s.status() == SubscriptionStatus.PENDING) {
            String remote;
            try {
                remote = paypal.getSubscription(c, s.paypalSubscriptionId()).status();
            } catch (DomainException e) {
                if (notFound(e)) return;
                throw e;
            }
            if (notCharging(remote)) return;
        }
        try {
            paypal.cancelSubscription(c, s.paypalSubscriptionId(), reason);
        } catch (DomainException e) {
            String remote;
            try {
                remote = paypal.getSubscription(c, s.paypalSubscriptionId()).status();
            } catch (DomainException again) {
                if (notFound(again)) return;   // PayPal no longer knows it: it cannot charge
                throw e;
            }
            if (!notCharging(remote)) throw e;
        }
    }

    /** PayPal states in which the subscription does not charge and cannot charge without a new approval. APPROVED (transitional) does count as alive. */
    private static boolean notCharging(String remoteStatus) {
        return cloud.aulasvirtuales.lms.billing.PayPalStatus.of(remoteStatus).notCharging();
    }

    private static boolean notFound(DomainException e) { return Integer.valueOf(404).equals(e.properties().get("status")); }

    /** {@code true} if PayPal no longer charges the subscription (cancelled now, already cancelled or not a PayPal one); {@code false}, logged, if it failed. */
    private boolean tryCancel(Sub s, String reason) {
        try {
            cancelStrict(s, reason);
            return true;
        } catch (DomainException e) {
            log.warn("No se pudo cancelar en PayPal la suscripción {}", s.id());
            return false;
        }
    }

    /** One pending approval does not charge: there the cancellation is best effort; the others propagate the failure. */
    private boolean cancelRemote(Sub s, String reason) {
        if (s.status() == SubscriptionStatus.PENDING) return tryCancel(s, reason);
        cancelStrict(s, reason);
        return true;
    }

    private Sub emit(Outcome o) {
        if (o.notice() != null) {
            try {
                o.notice().run();
            } catch (RuntimeException e) {
                log.warn("No se pudo emitir el aviso de la suscripción {} ({})", o.sub().id(), e.getClass().getSimpleName());
            }
        }
        return o.sub();
    }

    /**
     * Function: changed
     *
     * Invalidates the cache now and, if there is a transaction, also after the commit (other replicas refresh it by TTL).
     */
    void changed(UUID tenantId) {
        entitlements.invalidate(tenantId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { events.publishEvent(new SubscriptionChanged(tenantId)); }
            });
        } else events.publishEvent(new SubscriptionChanged(tenantId));
    }
}
