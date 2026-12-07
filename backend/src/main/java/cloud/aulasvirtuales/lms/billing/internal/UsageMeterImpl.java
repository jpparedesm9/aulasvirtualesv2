package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.CreditKind;
import cloud.aulasvirtuales.lms.billing.UsageMeter;
import java.time.LocalDate;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: UsageMeterImpl
 *
 * Adds usage to the current month under the (institution, month) row lock. What exceeds the plan's allowance is charged to the packs as
 * long as there is balance; the rest is recorded all the same (if allowances are not enforced, the institution simply exceeds the
 * allowance). In its own transaction ({@code REQUIRES_NEW}): metering does not take part in the metered operation's transaction and
 * never throws. The exception is {@link #addMeetingMinutesInTransaction}: {@code MANDATORY}, inside the caller's transaction, and it throws.
 */
@Component
class UsageMeterImpl implements UsageMeter {

    private static final Logger log = LoggerFactory.getLogger(UsageMeterImpl.class);

    private final UsageStore usage;
    private final CreditStore credits;
    private final BillingPlanStore plans;
    private final SubscriptionStore subs;
    private final EntitlementService entitlements;
    private final TransactionTemplate tx;
    private final TransactionTemplate joined;

    UsageMeterImpl(UsageStore usage, CreditStore credits, BillingPlanStore plans, SubscriptionStore subs, EntitlementService entitlements,
                   PlatformTransactionManager txManager) {
        this.usage = usage;
        this.credits = credits;
        this.plans = plans;
        this.subs = subs;
        this.entitlements = entitlements;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.joined = new TransactionTemplate(txManager);
        this.joined.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
    }

    @Override public void addAiCalls(UUID tenantId, int calls) { add(tenantId, CreditKind.AI, calls); }
    @Override public void addMeetingMinutes(UUID tenantId, int participantMinutes) { add(tenantId, CreditKind.MEETING, participantMinutes); }
    @Override
    public void addMeetingMinutesInTransaction(UUID tenantId, int participantMinutes) {
        if (participantMinutes <= 0) return;
        joined.executeWithoutResult(s -> {
            addUnits(tenantId, CreditKind.MEETING, participantMinutes);
            // the cached entitlement must see the new usage, but only once it is committed
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() { entitlements.invalidate(tenantId); }
            });
        });
    }

    @Override public void addRecordingMinutes(UUID tenantId, int minutes) { add(tenantId, CreditKind.RECORDING, minutes); }

    @Override
    public void addTranscriptionSeconds(UUID tenantId, long seconds) {
        if (seconds <= 0) return;
        guarded(tenantId, () -> {
            LocalDate month = UsageStore.currentMonth();
            usage.lockForUpdate(tenantId, month);
            usage.add(tenantId, month, "transcription_seconds", seconds, 0);
        });
    }

    /**
     * Function: add
     *
     * Adds the units under the (institution, month) row lock. What exceeds the plan's allowance is charged to the pack balance of the type,
     * as far as it reaches; afterwards it invalidates the cached entitlement. Non-positive units do nothing.
     */
    private void add(UUID tenantId, CreditKind kind, long units) {
        if (units <= 0) return;
        guarded(tenantId, () -> addUnits(tenantId, kind, units));
        entitlements.invalidate(tenantId);
    }

    /**
     * Function: addUnits
     *
     * The metering itself, in the current transaction: locks the (institution, month) usage row, charges the overflow over the plan's
     * allowance to the pack balance as far as it reaches, and adds the units. Throws on any failure.
     */
    private void addUnits(UUID tenantId, CreditKind kind, long units) {
        LocalDate month = UsageStore.currentMonth();
        UsageStore.Usage u = usage.lockForUpdate(tenantId, month);
        Integer limit = entitlements.planLimit(tenantId, kind);
        long fromCredits = 0;
        if (limit != null) {
            long usedFromPlan = usedFromPlan(u, kind);
            long overflow = Math.max(0, usedFromPlan + units - limit);
            fromCredits = Math.min(overflow, credits.balance(tenantId, kind));
        }
        usage.add(tenantId, month, CreditStore.usageColumn(kind), units, fromCredits);
    }

    private static long usedFromPlan(UsageStore.Usage u, CreditKind kind) {
        return switch (kind) {
            case AI -> u.aiCalls() - u.aiFromCredits();
            case MEETING -> u.meetingMinutes() - u.meetingFromCredits();
            case RECORDING -> u.recordingMinutes() - u.recordingFromCredits();
        };
    }

    /**
     * Function: guarded
     *
     * Runs the work in its own transaction and logs the failure instead of propagating it: metering never breaks the metered operation.
     */
    private void guarded(UUID tenantId, Runnable work) {
        try {
            tx.executeWithoutResult(s -> work.run());
        } catch (RuntimeException e) {
            log.warn("Medición de uso no registrada para la institución {}: {}", tenantId, e.getClass().getSimpleName());
        }
    }
}
