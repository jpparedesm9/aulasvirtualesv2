package cloud.aulasvirtuales.lms.shared.tenant;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

public final class TenantContext {

    public static final UUID PLATFORM = new UUID(0L, 0L);
    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

    private TenantContext() { }

    public static Optional<UUID> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static UUID currentOrPlatform() {
        return current().orElse(PLATFORM);
    }

    public static UUID require() {
        return current().orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
    }

    public static boolean isPlatform() {
        return current().isEmpty() || PLATFORM.equals(CURRENT.get());
    }

    public static void set(UUID tenantId) {
        if (tenantId == null) CURRENT.remove(); else CURRENT.set(tenantId);
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static <T> T runAs(UUID tenantId, Supplier<T> action) {
        UUID previous = CURRENT.get();
        set(tenantId);
        try {
            return action.get();
        } finally {
            set(previous);
        }
    }

    public static void runAs(UUID tenantId, Runnable action) {
        runAs(tenantId, () -> { action.run(); return null; });
    }
}
