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

    @PostMapping("/refresh")
    public AuthDtos.TokenResponse refresh(@Valid @RequestBody AuthDtos.RefreshRequest body, HttpServletRequest req) {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.TOKEN_INVALID);
        TokenService.TokenPair pair = tokens.refresh(body.refreshToken(), req.getHeader("User-Agent"), proxy.clientIp(req));
        return new AuthDtos.TokenResponse(pair.accessToken(), pair.refreshToken(), "Bearer", pair.expiresInSeconds());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestBody(required = false) AuthDtos.RefreshRequest body) {
        if (body != null && body.refreshToken() != null && !TenantContext.isPlatform()) tokens.revoke(body.refreshToken());
    }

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

    /** La zona del perfil si es una zona IANA; si no (nula, en blanco o p. ej. {@code GMT+5} de datos antiguos), UTC: el frontend formatea con ella. */
    private static String zoneOrUtc(String tz) {
        return tz != null && ZoneId.getAvailableZoneIds().contains(tz) ? tz : "UTC";
    }

    /** {@code /me} se carga en todas las páginas: si el cálculo del plan falla, se responde sin él (el frontend ya trata el nulo) y se registra. */
    private Entitlement entitlementOrNull() {
        try {
            return entitlements.current();
        } catch (RuntimeException e) {
            log.warn("/me sin derecho del plan: no se pudo calcular ({})", e.getClass().getSimpleName());
            return null;
        }
    }
}
