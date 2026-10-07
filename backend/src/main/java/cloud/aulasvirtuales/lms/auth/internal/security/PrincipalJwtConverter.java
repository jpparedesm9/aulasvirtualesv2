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

@Component
public class PrincipalJwtConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final boolean adminApiEnabled;

    public PrincipalJwtConverter(@Value("${app.platform.admin-api-enabled:true}") boolean adminApiEnabled) {
        this.adminApiEnabled = adminApiEnabled;
    }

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
