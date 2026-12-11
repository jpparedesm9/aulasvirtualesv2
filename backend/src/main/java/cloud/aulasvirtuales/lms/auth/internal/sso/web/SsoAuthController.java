package cloud.aulasvirtuales.lms.auth.internal.sso.web;

import cloud.aulasvirtuales.lms.auth.internal.TokenService;
import cloud.aulasvirtuales.lms.auth.internal.sso.SsoService;
import cloud.aulasvirtuales.lms.auth.internal.web.AuthDtos;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: SsoAuthController
 *
 * Start and redemption of Google and Microsoft sign-in, on the institution's host (called by the BFF; public, no Bearer).
 * {@code POST /start {provider, next, client?}} -> {@code {authorizationUrl, binding}}, where {@code client: "app"} makes the flow return
 * to the mobile app; {@code POST /exchange {pase, binding}} -> the same {@link AuthDtos.TokenResponse} as {@code /api/auth/login}.
 */
@RestController
@RequestMapping("/api/auth/sso")
public class SsoAuthController {

    public record StartRequest(String provider, String next, String client) { }

    public record ExchangeRequest(String pase, String binding) { }

    private final SsoService sso;
    private final TrustedProxyResolver proxy;

    public SsoAuthController(SsoService sso, TrustedProxyResolver proxy) {
        this.sso = sso;
        this.proxy = proxy;
    }

    @PostMapping("/start")
    public SsoService.Started start(@RequestBody StartRequest body, HttpServletRequest req) {
        return sso.start(body.provider(), body.next(), proxy.host(req), body.client());
    }

    @PostMapping("/exchange")
    public AuthDtos.TokenResponse exchange(@RequestBody ExchangeRequest body, HttpServletRequest req) {
        TokenService.TokenPair pair = sso.exchange(body.pase(), body.binding(), req.getHeader("User-Agent"), proxy.clientIp(req));
        return new AuthDtos.TokenResponse(pair.accessToken(), pair.refreshToken(), "Bearer", pair.expiresInSeconds());
    }
}
