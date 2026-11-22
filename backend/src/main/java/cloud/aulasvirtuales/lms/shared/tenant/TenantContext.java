package cloud.aulasvirtuales.lms.shared.tenant;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Class: TenantContext
 *
 * Active institution of the current thread (ThreadLocal). It is set by the institution-resolution filter or by callers acting on behalf of
 * one (scheduled tasks, events) and consumed by the multi-institution persistence layer, so that each query runs with the
 * isolation of the institution in force. No value means "platform": see {@link #isPlatform()}.
 *
 * Being a ThreadLocal it is not propagated to other threads: whoever launches asynchronous work must set it again with {@link #runAs(UUID, Runnable)}.
 */
public final class TenantContext {

    /**
     * Constant: PLATFORM
     *
     * Reserved identifier (zero UUID) for the platform scope, that is, with no specific institution.
     */
    public static final UUID PLATFORM = new UUID(0L, 0L);
    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

    private TenantContext() { }

    /**
     * Function: current
     *
     * Returns:
     *
     *    The active institution, or empty if the thread has none.
     */
    public static Optional<UUID> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    /**
     * Function: currentOrPlatform
     *
     * Returns:
     *
     *    The active institution or, if there is none, {@link #PLATFORM}.
     */
    public static UUID currentOrPlatform() {
        return current().orElse(PLATFORM);
    }

    /**
     * Function: require
     *
     * Requires an active institution to exist.
     *
     * Returns:
     *
     *    The active institution.
     *
     * Throws:
     *
     *    DomainException with {@code TENANT_REQUIRED} (400) if there is none.
     */
    public static UUID require() {
        return current().orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
    }

    /**
     * Function: isPlatform
     *
     * Returns:
     *
     *    true if there is no active institution or the active one is {@link #PLATFORM}.
     */
    public static boolean isPlatform() {
        return current().isEmpty() || PLATFORM.equals(CURRENT.get());
    }

    /**
     * Function: set
     *
     * Sets the thread's institution. Whoever sets it on a reusable thread (pool, servlet) must clear it when done with {@link #clear()}.
     *
     * Parameters:
     *
     *    tenantId - Institution to set; null is equivalent to {@link #clear()}.
     */
    public static void set(UUID tenantId) {
        if (tenantId == null) CURRENT.remove(); else CURRENT.set(tenantId);
    }

    /**
     * Function: clear
     *
     * Removes the institution from the current thread.
     */
    public static void clear() {
        CURRENT.remove();
    }

    /**
     * Function: runAs
     *
     * Runs the action under another institution and restores the previous one (even if the action throws an exception).
     *
     * Parameters:
     *
     *    tenantId - Institution the action runs under; null clears the context during the action.
     *    action   - Work to run.
     *
     * Returns:
     *
     *    Whatever the action returns.
     */
    public static <T> T runAs(UUID tenantId, Supplier<T> action) {
        UUID previous = CURRENT.get();
        set(tenantId);
        try {
            return action.get();
        } finally {
            set(previous);
        }
    }

    /**
     * Function: runAs
     *
     * Variant of {@link #runAs(UUID, Supplier)} for an action without a result.
     *
     * Parameters:
     *
     *    tenantId - Institution the action runs under.
     *    action   - Work to run.
     */
    public static void runAs(UUID tenantId, Runnable action) {
        runAs(tenantId, () -> { action.run(); return null; });
    }
}
