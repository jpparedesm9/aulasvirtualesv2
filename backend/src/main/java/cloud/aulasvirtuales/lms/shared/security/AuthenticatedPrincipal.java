package cloud.aulasvirtuales.lms.shared.security;

import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public record AuthenticatedPrincipal(UUID userId, UUID tenantId, Kind kind, String locale) {

    public enum Kind { USER, PLATFORM }

    public static Optional<AuthenticatedPrincipal> find() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof AuthenticatedPrincipal p)) return Optional.empty();
        return Optional.of(p);
    }

    public static AuthenticatedPrincipal current() {
        return find().orElseThrow(() ->
                new cloud.aulasvirtuales.lms.shared.error.DomainException(
                        cloud.aulasvirtuales.lms.shared.error.ErrorCode.UNAUTHORIZED));
    }
}
