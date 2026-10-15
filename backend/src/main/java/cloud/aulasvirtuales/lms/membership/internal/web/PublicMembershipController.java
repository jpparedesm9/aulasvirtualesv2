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
 * Alta pública de miembros (spec B §4.2), resuelta por el host de la institución (nunca por el cuerpo). Límites por IP en
 * {@code RateLimitFilter} y por institución en el servicio. En un host de plataforma: 404.
 */
@RestController
@RequestMapping("/api/public/membership")
public class PublicMembershipController {

    private final MembershipJoinService join;

    public PublicMembershipController(MembershipJoinService join) { this.join = join; }

    @GetMapping
    public ResponseEntity<MembershipJoinService.PublicView> offer() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(30, TimeUnit.SECONDS).cachePublic()).body(join.publicView(tenant(), true));
    }

    @PostMapping("/join")
    public JoinResponse join(@Valid @RequestBody JoinRequest body) {
        return JoinResponse.of(join.joinNew(tenant(), body.displayName(), body.email(), body.password(), body.locale()));
    }

    @PostMapping("/return")
    public ReturnResponse afterReturn(@Valid @RequestBody ReturnRequest body) { return ReturnResponse.of(join.afterReturn(tenant(), body.subscriptionId())); }

    @PostMapping("/confirm")
    public ReturnResponse confirm(@Valid @RequestBody ConfirmRequest body) { return ReturnResponse.of(join.confirm(tenant(), body.token())); }

    private static UUID tenant() {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
        return TenantContext.require();
    }
}
