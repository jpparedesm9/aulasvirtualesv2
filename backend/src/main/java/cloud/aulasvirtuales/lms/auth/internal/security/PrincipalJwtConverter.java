package cloud.aulasvirtuales.lms.auth.internal.security;

import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.List;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

@Component
public class PrincipalJwtConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID tid = UUID.fromString(jwt.getClaimAsString("tid"));
        if (!tid.equals(TenantContext.currentOrPlatform())) {
            throw new InvalidBearerTokenException("token issued for another tenant");
        }
        String kind = jwt.getClaimAsString("kind");
        AuthenticatedPrincipal.Kind k = "platform".equals(kind) ? AuthenticatedPrincipal.Kind.PLATFORM : AuthenticatedPrincipal.Kind.USER;
        AuthenticatedPrincipal principal = new AuthenticatedPrincipal(UUID.fromString(jwt.getSubject()), tid, k, jwt.getClaimAsString("locale"));
        List<SimpleGrantedAuthority> authorities = k == AuthenticatedPrincipal.Kind.PLATFORM
                ? List.of(new SimpleGrantedAuthority("PLATFORM_ADMIN"))
                : List.of(new SimpleGrantedAuthority("ROLE_USER"));
        return new UsernamePasswordAuthenticationToken(principal, jwt, authorities);
    }
}
