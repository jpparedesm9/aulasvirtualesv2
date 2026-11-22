package cloud.aulasvirtuales.lms.identity;

import java.util.OptionalInt;

/**
 * Interface: UserSlotGuard
 *
 * Gate before signing up (or reactivating) an account at the context's institution. It is implemented by the payments module (plan
 * user cap); with no implementation there is no cap. It must be called inside the sign-up transaction.
 */
public interface UserSlotGuard {
    /**
     * Function: requireSlot
     *
     * Throws:
     *
     *    DomainException with {@code PLAN_LIMIT_REACHED} if one more user does not fit.
     */
    void requireSlot();

    /**
     * Function: freeSeats
     *
     * Seats free right now: empty if the plan has no cap (or enforcement is turned off); otherwise {@code max(0, cap - used)}
     * with the same uncached count as {@link #requireSlot()} (monthly active users, ADR-0101). It is read-only: it does not take the
     * seat lock, so it is an indicative view (the check that rules is still {@code requireSlot} on creation).
     *
     * Returns:
     *
     *    The free seats, or empty if there is no cap.
     */
    OptionalInt freeSeats();
}
