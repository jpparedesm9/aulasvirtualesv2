package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;

/** Lo que el plan vigente concede a una institución. Sin suscripción vigente es el plan FREE: {@code status} y {@code periodEnd} nulos. */
public record Entitlement(String planCode, PlanKind kind, Integer maxUsers, int usedUsers, boolean aiEnabled, boolean sellingEnabled,
                          SubscriptionStatus status, Instant periodEnd, boolean cancelAtPeriodEnd) {
    public boolean unlimited() { return maxUsers == null; }
    public boolean hasFreeSlot() { return maxUsers == null || usedUsers < maxUsers; }
}
