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
 * Guard para {@code @PreAuthorize("@perm.has('...')")}: nunca lanza, ante cualquier duda deniega. Es el bean {@code perm}. Solo concede
 * si hay una institución activa distinta de la de plataforma, el principal es un usuario (no administrador de plataforma) y su token es de
 * la misma institución que la petición; después consulta {@link Permissions}.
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
     *    capability - Código de capacidad (ver {@code Capabilities}).
     *
     * Returns:
     *
     *    true si el usuario autenticado tiene la capacidad en la institución actual; false en cualquier otro caso.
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
