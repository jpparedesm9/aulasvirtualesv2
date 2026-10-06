package cloud.aulasvirtuales.lms.access.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Guard para {@code @PreAuthorize("@perm.has('...')")}: nunca lanza, ante cualquier duda deniega. */
@Component("perm")
public class PermissionGuard {
    private final Permissions permissions;

    public PermissionGuard(Permissions permissions) {
        this.permissions = permissions;
    }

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
