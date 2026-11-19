package cloud.aulasvirtuales.lms.membership.internal.web;

import cloud.aulasvirtuales.lms.membership.internal.MembershipJoinService;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.ConfirmRequest;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.JoinRequest;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.JoinResponse;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.ReturnRequest;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.ReturnResponse;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Alta pública de miembros (spec B §4.2), resuelta por el host de la institución (nunca por el cuerpo). Límites por IP y minuto en
 * {@code RateLimitFilter}; por IP y hora y por institución y hora en el servicio. En un host de plataforma: 404.
 */
@RestController
@RequestMapping("/api/public/membership")
public class PublicMembershipController {

    private final MembershipJoinService join;
    private final TrustedProxyResolver proxy;

    public PublicMembershipController(MembershipJoinService join, TrustedProxyResolver proxy) {
        this.join = join;
        this.proxy = proxy;
    }

    @GetMapping
    public ResponseEntity<MembershipJoinService.PublicView> offer() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(30, TimeUnit.SECONDS).cachePublic()).body(join.publicView(tenant(), true));
    }

    @PostMapping("/join")
    public JoinResponse join(@Valid @RequestBody JoinRequest body, HttpServletRequest req) {
        // misma IP que el límite por minuto de RateLimitFilter (token del BFF o saltos de confianza): tope por IP y hora en el servicio
        String ip = proxy.clientIp(req);
        return JoinResponse.of(join.pagoPluxFor(body.provider())
                ? join.joinNewPrepaid(tenant(), body.displayName(), body.email(), body.password(), body.locale(), ip)
                : join.joinNew(tenant(), body.displayName(), body.email(), body.password(), body.locale(), ip));
    }

    @PostMapping("/return")
    public ReturnResponse afterReturn(@Valid @RequestBody ReturnRequest body) { return ReturnResponse.of(join.afterReturnRow(tenant(), body.subscriptionId())); }

    @PostMapping("/confirm")
    public ReturnResponse confirm(@Valid @RequestBody ConfirmRequest body) { return ReturnResponse.of(join.confirm(tenant(), body.token())); }

    private static UUID tenant() {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
        return TenantContext.require();
    }
}
