package cloud.aulasvirtuales.lms.membership.internal.web;

import cloud.aulasvirtuales.lms.membership.internal.MembershipOfferService;
import cloud.aulasvirtuales.lms.membership.internal.MembershipOfferService.OfferView;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.OfferUpdate;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Membresía de la institución: oferta e ingresos ({@code membership:manage}) y «Mi membresía» (cualquier usuario con sesión). */
@RestController
@RequestMapping("/api/tenant/membership")
public class TenantMembershipController {

    private final MembershipOfferService offers;

    public TenantMembershipController(MembershipOfferService offers) { this.offers = offers; }

    @GetMapping("/offer")
    @PreAuthorize("@perm.has('membership:manage')")
    public OfferView offer() { return offers.view(TenantContext.require()); }

    @PutMapping("/offer")
    @PreAuthorize("@perm.has('membership:manage')")
    public OfferView updateOffer(@Valid @RequestBody OfferUpdate body) {
        return offers.update(TenantContext.require(), body.enabled(), body.priceCents(), body.title(), body.benefits());
    }
}
