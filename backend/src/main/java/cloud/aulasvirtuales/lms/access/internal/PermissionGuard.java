package cloud.aulasvirtuales.lms.access.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import org.springframework.stereotype.Component;

@Component("perm")
public class PermissionGuard {
    private final Permissions permissions;

    public PermissionGuard(Permissions permissions) {
        this.permissions = permissions;
    }

    public boolean has(String capability) {
        return AuthenticatedPrincipal.find()
                .filter(p -> p.kind() == AuthenticatedPrincipal.Kind.USER)
                .map(p -> permissions.has(p.userId(), capability))
                .orElse(false);
    }
}
