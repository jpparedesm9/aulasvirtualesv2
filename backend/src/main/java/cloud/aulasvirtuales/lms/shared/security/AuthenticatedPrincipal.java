package cloud.aulasvirtuales.lms.shared.security;

import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Class: AuthenticatedPrincipal
 *
 * Identidad autenticada de la petición, construida a partir del JWT de acceso. Es lo que los módulos leen para saber quién actúa y en qué
 * institución, en lugar de tocar Spring Security directamente.
 *
 * Parameters:
 *
 *    userId   - Usuario autenticado.
 *    tenantId - Institución del token.
 *    kind     - Tipo de sujeto: usuario de una institución o administrador de plataforma.
 *    locale   - Idioma preferido del usuario.
 */
public record AuthenticatedPrincipal(UUID userId, UUID tenantId, Kind kind, String locale) {

    /**
     * Enum: Kind
     *
     * - USER: usuario de una institución.
     * - PLATFORM: administrador de la plataforma.
     */
    public enum Kind { USER, PLATFORM }

    /**
     * Function: find
     *
     * Returns:
     *
     *    La identidad de la petición actual, o vacío si no hay autenticación o su principal es de otro tipo.
     */
    public static Optional<AuthenticatedPrincipal> find() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof AuthenticatedPrincipal p)) return Optional.empty();
        return Optional.of(p);
    }

    /**
     * Function: current
     *
     * Returns:
     *
     *    La identidad de la petición actual.
     *
     * Throws:
     *
     *    DomainException con {@code UNAUTHORIZED} (401) si no hay una autenticada.
     */
    public static AuthenticatedPrincipal current() {
        return find().orElseThrow(() ->
                new cloud.aulasvirtuales.lms.shared.error.DomainException(
                        cloud.aulasvirtuales.lms.shared.error.ErrorCode.UNAUTHORIZED));
    }
}
