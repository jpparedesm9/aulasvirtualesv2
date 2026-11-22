package cloud.aulasvirtuales.lms.access.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: PermissionGuard
 *
 * Guard for {@code @PreAuthorize("@perm.has('...')")}: never throws, denies on any doubt. It is the {@code perm} bean. It only grants
 * if there is an active institution other than the platform one, the principal is a user (not a platform administrator) and its token
 * belongs to the same institution as the request; it then consults {@link Permissions}.
 */
@Component("perm")
public class PermissionGuard {
    private final Permissions permissions;

    public PermissionGuard(Permissions permissions) {
        this.permissions = permissions;
    }

    /**
     * Function: has
     *
     * Parameters:
     *
     *    capability - Capability code (see {@code Capabilities}).
     *
     * Returns:
     *
     *    true if the authenticated user has the capability in the current institution; false in any other case.
     */
    public boolean has(String capability) {
        Optional<UUID> tenant = TenantContext.current().filter(t -> !TenantContext.PLATFORM.equals(t));
        if (tenant.isEmpty()) return false;
        return AuthenticatedPrincipal.find()
                .filter(p -> p.kind() == AuthenticatedPrincipal.Kind.USER)
                .filter(p -> tenant.get().equals(p.tenantId()))
                .map(p -> permissions.has(p.userId(), capability))
                .orElse(false);
    }
}
