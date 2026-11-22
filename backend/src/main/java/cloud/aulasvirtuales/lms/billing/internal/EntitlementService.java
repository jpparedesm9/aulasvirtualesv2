package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.CreditKind;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlement.Quota;
import cloud.aulasvirtuales.lms.billing.Entitlement.Quotas;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Class: EntitlementService
 *
 * Entitlement derived from the current subscription (spec A §3; model v2 in ADR-0101). PAST_DUE keeps the entitlement during the grace
 * period; expired, cancelled or no row ⇒ FREE plan. The count of active users runs under the institution ({@code runAs}) because
 * {@code app_user} has RLS.
 *
 * - {@code app.billing.enforce-plan=false}: the plan is still the real one but limits nothing (no cap, AI and selling enabled).
 * - {@code app.billing.enforce-quotas=false} (default): monthly allowances are measured and shown but cut nothing.
 * - Exempt institution (ADR-0103): everything unlimited, with or without a subscription; usage is still measured.
 * - Course selling is available on all plans (v2); the commission on withdrawal is the plan's.
 */
@Service
public class EntitlementService implements Entitlements {

    private static final long GIB = 1024L * 1024 * 1024;

    private final SubscriptionStore subs;
    private final BillingPlanStore plans;
    private final BillingSettings settings;
    private final ExemptionStore exemptions;
    private final UsageStore usage;
    private final CreditStore credits;
    private final boolean enforce;
    private final boolean enforceQuotas;
    private final Cache<UUID, Entitlement> cache = Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(30)).maximumSize(10_000).build();

    EntitlementService(SubscriptionStore subs, BillingPlanStore plans, BillingSettings settings, ExemptionStore exemptions, UsageStore usage, CreditStore credits,
                       @Value("${app.billing.enforce-plan:true}") boolean enforce, @Value("${app.billing.enforce-quotas:false}") boolean enforceQuotas) {
        this.subs = subs;
        this.plans = plans;
        this.settings = settings;
        this.exemptions = exemptions;
        this.usage = usage;
        this.credits = credits;
        this.enforce = enforce;
        this.enforceQuotas = enforceQuotas;
    }

    @Override
    public Entitlement current(UUID tenantId) { return cache.get(tenantId, this::compute); }

    @Override
    public Entitlement current() { return current(TenantContext.require()); }

    @Override
    public void requireAi() {
        Entitlement e = current();
        if (e.aiEnabled()) return;
        throw new DomainException(e.quotasEnforced() && e.quotas().aiCalls().exhausted() ? ErrorCode.AI_QUOTA_EXCEEDED : ErrorCode.AI_NOT_IN_PLAN);
    }

    @Override
    public void requireMeetingMinutes() {
        Entitlement e = current();
        if (e.quotasEnforced() && !e.exempt() && e.quotas().meetingMinutes().exhausted()) throw new DomainException(ErrorCode.MEETING_QUOTA_EXCEEDED);
    }

    @Override
    public void requireTranscription(long seconds) {
        Entitlement e = current();
        if (!e.quotasEnforced() || e.exempt()) return;
        Quota q = e.quotas().transcriptionMinutes();
        if (!q.unlimited() && q.remaining() * 60 < seconds) throw new DomainException(ErrorCode.TRANSCRIPTION_QUOTA_EXCEEDED);
    }

    @Override
    public boolean recordingAllowed(UUID tenantId) {
        Entitlement e = current(tenantId);
        return !e.quotasEnforced() || e.exempt() || !e.quotas().recordingMinutes().exhausted();
    }

    /**
     * Function: onChanged
     *
     * Invalidates the institution's 30 s cache when its subscription changes.
     */
    @EventListener
    void onChanged(SubscriptionChanged e) { cache.invalidate(e.tenantId()); }

    /**
     * Function: invalidate
     *
     * Discards the institution's cached entitlement so that the next query recomputes it.
     */
    public void invalidate(UUID tenantId) { cache.invalidate(tenantId); }

    boolean quotasEnforced() { return enforceQuotas; }

    /**
     * Function: planCommissionPct
     *
     * Commission set by the current plan (null = the global one); 0 for an exempt institution. Reads fresh, without the 30 s cache.
     */
    Integer planCommissionPct(UUID tenantId) {
        if (exemptions.isExempt(tenantId)) return 0;
        return resolvePlan(tenantId, Instant.now()).plan().quotas().commissionPct();
    }

    /**
     * Function: planLimit
     *
     * Monthly allowance of the current plan for a credit type; null = no limit (also for an exempt institution).
     */
    Integer planLimit(UUID tenantId, CreditKind kind) {
        if (exemptions.isExempt(tenantId)) return null;
        BillingPlanStore.Quotas q = resolvePlan(tenantId, Instant.now()).plan().quotas();
        return switch (kind) { case AI -> q.aiCallsMonth(); case MEETING -> q.meetingMinutesMonth(); case RECORDING -> q.recordingMinutesMonth(); };
    }

    private record Resolved(Plan plan, SubscriptionStore.Sub sub) { }

    private Resolved resolvePlan(UUID tenantId, Instant now) {
        Optional<SubscriptionStore.Sub> current = subs.currentOf(tenantId, now).filter(s -> inForce(s, now));
        if (current.isEmpty()) return new Resolved(plans.free(), null);
        SubscriptionStore.Sub s = current.get();
        return new Resolved(plans.byId(s.planId()).orElseThrow(), s);
    }

    /**
     * Function: compute
     *
     * Computes an institution's entitlement: current plan (or FREE), active users, the month's allowances with their credits, and
     * commission. The commission is the plan's or, if the plan does not set one, {@code billing.withdrawal_commission_pct}. An exempt
     * institution receives everything unlimited.
     */
    Entitlement compute(UUID tenantId) {
        Instant now = Instant.now();
        // Each call to the store opens its own JPA transaction when invoked, already under runAs: this way the connection carries
        // app.tenant_id.
        int used = TenantContext.runAs(tenantId, () -> subs.countActiveUsers(tenantId));
        Resolved r = resolvePlan(tenantId, now);
        Plan p = r.plan();
        SubscriptionStore.Sub s = r.sub();
        boolean exempt = exemptions.isExempt(tenantId);
        BillingPlanStore.Quotas pq = exempt ? BillingPlanStore.Quotas.UNLIMITED : p.quotas();
        Quotas quotas = quotasOf(tenantId, pq);
        if (exempt) {
            return new Entitlement(p.code(), p.kind(), null, used, true, true, s == null ? null : s.status(), s == null ? null : s.currentPeriodEnd(),
                    s != null && s.cancelAtPeriodEnd(), true, quotas, null, 0, enforceQuotas);
        }
        boolean planHasAi = pq.aiCallsMonth() == null || pq.aiCallsMonth() > 0;
        boolean ai = !enforce || (planHasAi && (!enforceQuotas || !quotas.aiCalls().exhausted()));
        Long videoLimit = pq.videoGb() == null ? null : pq.videoGb() * GIB;
        int commission = pq.commissionPct() != null ? pq.commissionPct() : settings.withdrawalCommissionPct();
        return new Entitlement(p.code(), p.kind(), enforce ? p.maxUsers() : null, used, ai, true, s == null ? null : s.status(),
                s == null ? null : s.currentPeriodEnd(), s != null && s.cancelAtPeriodEnd(), false, quotas, videoLimit, commission, enforceQuotas);
    }

    private Quotas quotasOf(UUID tenantId, BillingPlanStore.Quotas pq) {
        LocalDate month = UsageStore.currentMonth();
        UsageStore.Usage u = usage.of(tenantId, month);
        return new Quotas(
                new Quota(pq.aiCallsMonth(), u.aiCalls(), u.aiFromCredits(), credits.balance(tenantId, CreditKind.AI)),
                new Quota(pq.meetingMinutesMonth(), u.meetingMinutes(), u.meetingFromCredits(), credits.balance(tenantId, CreditKind.MEETING)),
                new Quota(pq.recordingMinutesMonth(), u.recordingMinutes(), u.recordingFromCredits(), credits.balance(tenantId, CreditKind.RECORDING)),
                new Quota(pq.transcriptionMinutesMonth(), (u.transcriptionSeconds() + 59) / 60, 0, 0));
    }

    /**
     * Function: inForce
     *
     * Validity by origin, with a hard cap even if the sweep fails: COUPON and MANUAL (nobody renews them) are only valid until the end of
     * the period; PAYPAL in ACTIVE is valid until the end of the period plus the grace (bounded delay of the renewal notice) and, if it is
     * marked to cancel at the end, only until the end of the period. PAST_DUE is valid until the end of the period plus the grace. ACTIVE
     * with no known end grants; PAST_DUE with no end does not. PENDING, CANCELLED and EXPIRED never reach here with an entitlement.
     */
    private boolean inForce(SubscriptionStore.Sub s, Instant now) {
        Instant end = s.currentPeriodEnd();
        return switch (s.status()) {
            case ACTIVE -> {
                if (end == null) yield true;
                boolean renewable = s.source() == SubscriptionSource.PAYPAL && !s.cancelAtPeriodEnd();
                yield !now.isAfter(renewable ? end.plus(grace()) : end);
            }
            case PAST_DUE -> end != null && !now.isAfter(end.plus(grace()));
            case PENDING, CANCELLED, EXPIRED -> false;
        };
    }

    private Duration grace() { return Duration.ofDays(settings.graceDays()); }
}
