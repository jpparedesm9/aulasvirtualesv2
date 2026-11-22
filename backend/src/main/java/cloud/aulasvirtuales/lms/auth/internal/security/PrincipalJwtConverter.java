package cloud.aulasvirtuales.lms.auth.internal.security;

import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

/**
 * Class: PrincipalJwtConverter
 *
 * Converts an already validated JWT (signature and expiry) into the Spring Security authentication with an {@code AuthenticatedPrincipal}.
 * This is where isolation between institutions is enforced: the {@code tid} claim must match the institution resolved for the request
 * ({@code TenantContext}); a token from another institution is rejected. A {@code kind=platform} token is only valid with the platform
 * {@code tid} and if {@code app.platform.admin-api-enabled} allows it, and receives the {@code PLATFORM_ADMIN} authority; the rest receive
 * {@code ROLE_USER}.
 */
@Component
public class PrincipalJwtConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final boolean adminApiEnabled;

    public PrincipalJwtConverter(@Value("${app.platform.admin-api-enabled:true}") boolean adminApiEnabled) {
        this.adminApiEnabled = adminApiEnabled;
    }

    /**
     * Function: convert
     *
     * Parameters:
     *
     *    jwt - Already verified token.
     *
     * Returns:
     *
     *    The authentication with the principal and its authorities.
     *
     * Throws:
     *
     *    InvalidBearerTokenException if {@code tid} or {@code sub} are unreadable, if the token belongs to another institution or if it is a
     *    platform one and this instance does not accept them.
     */
    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID tid;
        UUID subject;
        try {
            tid = UUID.fromString(jwt.getClaimAsString("tid"));
            subject = UUID.fromString(jwt.getSubject());
        } catch (RuntimeException e) {
            throw new InvalidBearerTokenException("malformed tid/sub claim", e);
        }
        if (!tid.equals(TenantContext.currentOrPlatform())) {
            throw new InvalidBearerTokenException("token issued for another tenant");
        }
        boolean platform = "platform".equals(jwt.getClaimAsString("kind")) && tid.equals(TenantContext.PLATFORM);
        if (platform && !adminApiEnabled) throw new InvalidBearerTokenException("platform tokens are not accepted by this instance");
        AuthenticatedPrincipal.Kind k = platform ? AuthenticatedPrincipal.Kind.PLATFORM : AuthenticatedPrincipal.Kind.USER;
        AuthenticatedPrincipal principal = new AuthenticatedPrincipal(subject, tid, k, jwt.getClaimAsString("locale"));
        List<SimpleGrantedAuthority> authorities = platform
                ? List.of(new SimpleGrantedAuthority("PLATFORM_ADMIN"))
                : List.of(new SimpleGrantedAuthority("ROLE_USER"));
        return new UsernamePasswordAuthenticationToken(principal, jwt, authorities);
    }
}
