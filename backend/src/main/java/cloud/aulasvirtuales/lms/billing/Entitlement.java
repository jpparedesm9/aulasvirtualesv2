package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;

/**
 * Class: Entitlement
 *
 * What the current plan grants to an institution (model v2, ADR-0101). Without a current subscription it is the FREE plan: {@code status}
 * and {@code periodEnd} are null. {@code maxUsers} null = no cap. An {@code exempt} institution (ADR-0103) has everything without limits
 * and without a subscription. {@code quotas} carries the month's usage and the plan's allowances; {@code quotasEnforced} says whether those
 * allowances really limit ({@code app.billing.enforce-quotas}) or are only measured.
 */
public record Entitlement(String planCode, PlanKind kind, Integer maxUsers, int usedUsers, boolean aiEnabled, boolean sellingEnabled,
                          SubscriptionStatus status, Instant periodEnd, boolean cancelAtPeriodEnd,
                          boolean exempt, Quotas quotas, Long videoBytesLimit, int commissionPct, boolean quotasEnforced) {

    /**
     * Function: Entitlement
     *
     * Classic entitlement (no quotas or exemption): compatibility with code and tests that predate v2.
     */
    public Entitlement(String planCode, PlanKind kind, Integer maxUsers, int usedUsers, boolean aiEnabled, boolean sellingEnabled,
                       SubscriptionStatus status, Instant periodEnd, boolean cancelAtPeriodEnd) {
        this(planCode, kind, maxUsers, usedUsers, aiEnabled, sellingEnabled, status, periodEnd, cancelAtPeriodEnd, false, Quotas.UNLIMITED, null, 0, false);
    }

    /**
     * Function: unlimited
     *
     * True if the plan has no user cap.
     */
    public boolean unlimited() { return maxUsers == null; }
    /**
     * Function: hasFreeSlot
     *
     * True if another user still fits under the plan's cap.
     */
    public boolean hasFreeSlot() { return maxUsers == null || usedUsers < maxUsers; }

    /**
     * Class: Quota
     *
     * A monthly allowance. {@code limit} null = no limit. {@code used} is everything consumed this month (including what packs covered),
     * {@code fromCredits} the part covered by packs and {@code credits} the pack balance that remains.
     */
    public record Quota(Integer limit, long used, long fromCredits, long credits) {
        public static final Quota UNLIMITED = new Quota(null, 0, 0, 0);
        public boolean unlimited() { return limit == null; }
        /**
         * Function: planRemaining
         *
         * What remains of the plan's allowance this month.
         */
        public long planRemaining() { return unlimited() ? Long.MAX_VALUE : Math.max(0, limit - (used - fromCredits)); }
        /**
         * Function: remaining
         *
         * Plan allowance plus credits.
         */
        public long remaining() { return unlimited() ? Long.MAX_VALUE : Math.min(Long.MAX_VALUE - credits, planRemaining()) + credits; }
        public boolean exhausted() { return !unlimited() && remaining() <= 0; }
        public Quota withUsage(long used, long fromCredits, long credits) { return new Quota(limit, used, fromCredits, credits); }
    }

    /**
     * Class: Quotas
     *
     * Allowances for AI (queries), meetings (minutes per participant), recording (minutes) and transcription (minutes).
     */
    public record Quotas(Quota aiCalls, Quota meetingMinutes, Quota recordingMinutes, Quota transcriptionMinutes) {
        public static final Quotas UNLIMITED = new Quotas(Quota.UNLIMITED, Quota.UNLIMITED, Quota.UNLIMITED, Quota.UNLIMITED);
    }
}
