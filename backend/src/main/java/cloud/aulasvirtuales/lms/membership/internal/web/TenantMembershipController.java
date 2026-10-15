package cloud.aulasvirtuales.lms.membership.internal.web;

import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionService;
import cloud.aulasvirtuales.lms.membership.internal.MembershipJoinService;
import cloud.aulasvirtuales.lms.membership.internal.MembershipOfferService;
import cloud.aulasvirtuales.lms.membership.internal.MembershipOfferService.OfferView;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.JoinResponse;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.MemberView;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.MyMembership;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.OfferUpdate;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Membresía de la institución: oferta e ingresos ({@code membership:manage}) y «Mi membresía» (cualquier usuario con sesión). */
@RestController
@RequestMapping("/api/tenant/membership")
public class TenantMembershipController {

    private final MembershipOfferService offers;
    private final MembershipJoinService join;
    private final MemberSubscriptionService lifecycle;

    public TenantMembershipController(MembershipOfferService offers, MembershipJoinService join, MemberSubscriptionService lifecycle) {
        this.offers = offers;
        this.join = join;
        this.lifecycle = lifecycle;
    }

    @GetMapping("/offer")
    @PreAuthorize("@perm.has('membership:manage')")
    public OfferView offer() { return offers.view(TenantContext.require()); }

    @PutMapping("/offer")
    @PreAuthorize("@perm.has('membership:manage')")
    public OfferView updateOffer(@Valid @RequestBody OfferUpdate body) {
        return offers.update(TenantContext.require(), body.enabled(), body.priceCents(), body.title(), body.benefits());
    }

    @GetMapping("/me")
    public MyMembership me() {
        UUID tenantId = TenantContext.require();
        UUID userId = userId();
        return new MyMembership(join.publicView(tenantId, false), join.mine(tenantId, userId).map(MemberView::of).orElse(null));
    }

    @PostMapping("/join")
    public JoinResponse joinSignedIn() { return JoinResponse.of(join.joinSignedIn(TenantContext.require(), userId())); }

    @PostMapping("/me/cancel")
    public MyMembership cancel() {
        lifecycle.cancelByMember(TenantContext.require(), userId());
        return me();
    }

    private static UUID userId() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.USER) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
