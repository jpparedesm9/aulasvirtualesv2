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
 * Convierte un JWT ya validado (firma y caducidad) en la autenticación de Spring Security con un {@code AuthenticatedPrincipal}.
 * Aquí se aplica el aislamiento entre instituciones: la claim {@code tid} debe coincidir con la institución resuelta para la petición
 * ({@code TenantContext}); un token de otra institución se rechaza. Un token {@code kind=platform} solo vale con {@code tid} de
 * plataforma y si {@code app.platform.admin-api-enabled} lo permite, y recibe la autoridad {@code PLATFORM_ADMIN}; el resto recibe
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
     *    jwt - Token ya verificado.
     *
     * Returns:
     *
     *    La autenticación con el principal y sus autoridades.
     *
     * Throws:
     *
     *    InvalidBearerTokenException si {@code tid} o {@code sub} son ilegibles, si el token es de otra institución o si es de
     *    plataforma y esta instancia no los acepta.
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
