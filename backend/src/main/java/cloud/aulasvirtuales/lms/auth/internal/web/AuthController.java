package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.auth.AuthOutcome;
import cloud.aulasvirtuales.lms.auth.AuthRequest;
import cloud.aulasvirtuales.lms.auth.internal.AuthMethodRegistry;
import cloud.aulasvirtuales.lms.auth.internal.AuthProperties;
import cloud.aulasvirtuales.lms.auth.internal.TokenService;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.platform.PlatformAccount;
import cloud.aulasvirtuales.lms.platform.PlatformAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.ZoneId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/**
 * Class: AuthController
 *
 * Endpoints de sesión bajo {@code /api/auth}: login, refresh, logout y {@code /me}. Según el contexto, el mismo {@code /login} autentica a
 * un administrador de plataforma (contexto de plataforma; devuelve solo access token) o a un usuario de la institución (con refresh
 * token). El resto de endpoints de la institución rechazan el contexto de plataforma.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final AuthMethodRegistry methods;
    private final TokenService tokens;
    private final UserAccounts accounts;
    private final PlatformAccounts platformAccounts;
    private final Permissions permissions;
    private final AuthProperties props;
    private final TrustedProxyResolver proxy;
    private final Entitlements entitlements;
    private final boolean adminApiEnabled;

    public AuthController(AuthMethodRegistry methods, TokenService tokens, UserAccounts accounts,
                          PlatformAccounts platformAccounts, Permissions permissions, AuthProperties props,
                          TrustedProxyResolver proxy, Entitlements entitlements,
                          @Value("${app.platform.admin-api-enabled:true}") boolean adminApiEnabled) {
        this.methods = methods;
        this.tokens = tokens;
        this.accounts = accounts;
        this.platformAccounts = platformAccounts;
        this.permissions = permissions;
        this.props = props;
        this.proxy = proxy;
        this.entitlements = entitlements;
        this.adminApiEnabled = adminApiEnabled;
    }

    /**
     * Function: login
     *
     * Parameters:
     *
     *    body - Login y contraseña.
     *    req  - Petición, de la que se toman el agente de usuario y la IP del cliente.
     *
     * Returns:
     *
     *    Los tokens; en plataforma, sin refresh token.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si es plataforma y la API de administración está apagada, o {@code INVALID_CREDENTIALS}
     *    (y los demás códigos de {@code LocalPasswordAuthMethod}) si falla la autenticación.
     */
    @PostMapping("/login")
    public AuthDtos.TokenResponse login(@Valid @RequestBody AuthDtos.LoginRequest body, HttpServletRequest req) {
        if (TenantContext.isPlatform()) {
            if (!adminApiEnabled) throw new DomainException(ErrorCode.NOT_FOUND);
            PlatformAccount p = platformAccounts.authenticate(body.login(), body.password(), proxy.clientIp(req))
                    .orElseThrow(() -> new DomainException(ErrorCode.INVALID_CREDENTIALS));
            return new AuthDtos.TokenResponse(tokens.issuePlatformToken(p.id()), null, "Bearer", props.platformTokenTtl().toSeconds());
        }
        AuthOutcome outcome = methods.authenticate(new AuthRequest(body.login(), body.password()));
        TokenService.TokenPair pair = tokens.issueUserTokens(outcome.userId(), outcome.locale(),
                req.getHeader("User-Agent"), proxy.clientIp(req));
        return new AuthDtos.TokenResponse(pair.accessToken(), pair.refreshToken(), "Bearer", pair.expiresInSeconds());
    }

    /**
     * Function: refresh
     *
     * Rota el refresh token (ver {@link cloud.aulasvirtuales.lms.auth.internal.TokenService#refresh(String, String, String)}).
     *
     * Parameters:
     *
     *    body - Refresh token.
     *    req  - Petición.
     *
     * Returns:
     *
     *    El par de tokens nuevo.
     *
     * Throws:
     *
     *    DomainException con {@code TOKEN_INVALID} si el contexto es de plataforma o el token no sirve.
     */
    @PostMapping("/refresh")
    public AuthDtos.TokenResponse refresh(@Valid @RequestBody AuthDtos.RefreshRequest body, HttpServletRequest req) {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.TOKEN_INVALID);
        TokenService.TokenPair pair = tokens.refresh(body.refreshToken(), req.getHeader("User-Agent"), proxy.clientIp(req));
        return new AuthDtos.TokenResponse(pair.accessToken(), pair.refreshToken(), "Bearer", pair.expiresInSeconds());
    }

    /**
     * Function: logout
     *
     * Revoca el refresh token recibido; sin cuerpo, sin token o en plataforma no hace nada. Siempre responde 204.
     *
     * Parameters:
     *
     *    body - Refresh token, opcional.
     */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestBody(required = false) AuthDtos.RefreshRequest body) {
        if (body != null && body.refreshToken() != null && !TenantContext.isPlatform()) tokens.revoke(body.refreshToken());
    }

    /**
     * Function: me
     *
     * Perfil de quien llama con sus roles y capacidades efectivas en la raíz de la institución, y el derecho del plan. Para un
     * administrador de plataforma devuelve la autoridad {@code PLATFORM_ADMIN}.
     *
     * Returns:
     *
     *    El perfil.
     *
     * Throws:
     *
     *    DomainException con {@code UNAUTHORIZED} si la cuenta del token ya no existe.
     */
    @GetMapping("/me")
    public AuthDtos.MeResponse me() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() == AuthenticatedPrincipal.Kind.PLATFORM) {
            PlatformAccount acc = platformAccounts.findById(p.userId()).orElseThrow(() -> new DomainException(ErrorCode.UNAUTHORIZED));
            return new AuthDtos.MeResponse(acc.id().toString(), "PLATFORM", acc.email(), acc.email(), "es", "UTC", List.of("PLATFORM_ADMIN"), List.of("platform:*"), null, null);
        }
        UserAccount u = accounts.findById(p.userId()).orElseThrow(() -> new DomainException(ErrorCode.UNAUTHORIZED));
        return new AuthDtos.MeResponse(u.id().toString(), "USER", u.email(), u.displayName(), u.locale(), zoneOrUtc(u.timezone()), permissions.rolesOf(u.id()), permissions.capabilitiesOf(u.id()), entitlementOrNull(), u.nationalId());
    }

    /**
     * Function: zoneOrUtc
     *
     * La zona del perfil si es una zona IANA; si no (nula, en blanco o p. ej. {@code GMT+5} de datos antiguos), UTC: el frontend formatea con ella.
     */
    private static String zoneOrUtc(String tz) {
        return tz != null && ZoneId.getAvailableZoneIds().contains(tz) ? tz : "UTC";
    }

    /**
     * Function: entitlementOrNull
     *
     * {@code /me} se carga en todas las páginas: si el cálculo del plan falla, se responde sin él (el frontend ya trata el nulo) y se registra.
     */
    private Entitlement entitlementOrNull() {
        try {
            return entitlements.current();
        } catch (RuntimeException e) {
            log.warn("/me sin derecho del plan: no se pudo calcular ({})", e.getClass().getSimpleName());
            return null;
        }
    }
}
