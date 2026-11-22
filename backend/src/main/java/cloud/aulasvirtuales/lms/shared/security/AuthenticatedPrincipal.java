package cloud.aulasvirtuales.lms.shared.security;

import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Class: AuthenticatedPrincipal
 *
 * Authenticated identity of the request, built from the access JWT. It is what the modules read to know who acts and at which
 * institution, instead of touching Spring Security directly.
 *
 * Parameters:
 *
 *    userId   - Authenticated user.
 *    tenantId - Institution of the token.
 *    kind     - Subject type: institution user or platform administrator.
 *    locale   - User's preferred language.
 */
public record AuthenticatedPrincipal(UUID userId, UUID tenantId, Kind kind, String locale) {

    /**
     * Enum: Kind
     *
     * - USER: institution user.
     * - PLATFORM: platform administrator.
     */
    public enum Kind { USER, PLATFORM }

    /**
     * Function: find
     *
     * Returns:
     *
     *    The identity of the current request, or empty if there is no authentication or its principal is of another type.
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
     *    The identity of the current request.
     *
     * Throws:
     *
     *    DomainException with {@code UNAUTHORIZED} (401) if there is no authenticated one.
     */
    public static AuthenticatedPrincipal current() {
        return find().orElseThrow(() ->
                new cloud.aulasvirtuales.lms.shared.error.DomainException(
                        cloud.aulasvirtuales.lms.shared.error.ErrorCode.UNAUTHORIZED));
    }
}
