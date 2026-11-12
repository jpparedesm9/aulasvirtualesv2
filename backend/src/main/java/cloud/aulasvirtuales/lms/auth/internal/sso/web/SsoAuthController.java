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
 * Inicio y canje del ingreso con Google y Microsoft, en el host de la institución (los llama el BFF; públicos, sin Bearer).
 * {@code POST /start {provider, next}} → {@code {authorizationUrl, binding}}; {@code POST /exchange {pase, binding}} → el mismo
 * {@link AuthDtos.TokenResponse} que {@code /api/auth/login}.
 */
@RestController
@RequestMapping("/api/auth/sso")
public class SsoAuthController {

    public record StartRequest(String provider, String next) { }

    public record ExchangeRequest(String pase, String binding) { }

    private final SsoService sso;
    private final TrustedProxyResolver proxy;

    public SsoAuthController(SsoService sso, TrustedProxyResolver proxy) {
        this.sso = sso;
        this.proxy = proxy;
    }

    @PostMapping("/start")
    public SsoService.Started start(@RequestBody StartRequest body, HttpServletRequest req) {
        return sso.start(body.provider(), body.next(), proxy.host(req));
    }

    @PostMapping("/exchange")
    public AuthDtos.TokenResponse exchange(@RequestBody ExchangeRequest body, HttpServletRequest req) {
        TokenService.TokenPair pair = sso.exchange(body.pase(), body.binding(), req.getHeader("User-Agent"), proxy.clientIp(req));
        return new AuthDtos.TokenResponse(pair.accessToken(), pair.refreshToken(), "Bearer", pair.expiresInSeconds());
    }
}
