package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.auth.AuthOutcome;
import cloud.aulasvirtuales.lms.auth.AuthRequest;
import cloud.aulasvirtuales.lms.auth.internal.AuthMethodRegistry;
import cloud.aulasvirtuales.lms.auth.internal.AuthProperties;
import cloud.aulasvirtuales.lms.auth.internal.TokenService;
import cloud.aulasvirtuales.lms.auth.internal.security.RateLimitFilter;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.platform.PlatformAccount;
import cloud.aulasvirtuales.lms.platform.PlatformAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.shared.web.ProxyProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthMethodRegistry methods;
    private final TokenService tokens;
    private final UserAccounts accounts;
    private final PlatformAccounts platformAccounts;
    private final Permissions permissions;
    private final AuthProperties props;
    private final ProxyProperties proxy;

    public AuthController(AuthMethodRegistry methods, TokenService tokens, UserAccounts accounts,
                          PlatformAccounts platformAccounts, Permissions permissions, AuthProperties props,
                          ProxyProperties proxy) {
        this.methods = methods;
        this.tokens = tokens;
        this.accounts = accounts;
        this.platformAccounts = platformAccounts;
        this.permissions = permissions;
        this.props = props;
        this.proxy = proxy;
    }

    @PostMapping("/login")
    public AuthDtos.TokenResponse login(@Valid @RequestBody AuthDtos.LoginRequest body, HttpServletRequest req) {
        if (TenantContext.isPlatform()) {
            PlatformAccount p = platformAccounts.authenticate(body.login(), body.password())
                    .orElseThrow(() -> new DomainException(ErrorCode.INVALID_CREDENTIALS));
            return new AuthDtos.TokenResponse(tokens.issuePlatformToken(p.id()), null, "Bearer", props.platformTokenTtl().toSeconds());
        }
        AuthOutcome outcome = methods.authenticate(new AuthRequest(body.login(), body.password()));
        TokenService.TokenPair pair = tokens.issueUserTokens(outcome.userId(), outcome.locale(),
                req.getHeader("User-Agent"), RateLimitFilter.clientIp(req, proxy.trustedHops()));
        return new AuthDtos.TokenResponse(pair.accessToken(), pair.refreshToken(), "Bearer", pair.expiresInSeconds());
    }

    @PostMapping("/refresh")
    public AuthDtos.TokenResponse refresh(@Valid @RequestBody AuthDtos.RefreshRequest body, HttpServletRequest req) {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.TOKEN_INVALID);
        TokenService.TokenPair pair = tokens.refresh(body.refreshToken(), req.getHeader("User-Agent"), RateLimitFilter.clientIp(req, proxy.trustedHops()));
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
            return new AuthDtos.MeResponse(acc.id().toString(), "PLATFORM", acc.email(), acc.email(), "es", List.of("PLATFORM_ADMIN"));
        }
        UserAccount u = accounts.findById(p.userId()).orElseThrow(() -> new DomainException(ErrorCode.UNAUTHORIZED));
        return new AuthDtos.MeResponse(u.id().toString(), "USER", u.email(), u.displayName(), u.locale(), permissions.rolesOf(u.id()));
    }
}
