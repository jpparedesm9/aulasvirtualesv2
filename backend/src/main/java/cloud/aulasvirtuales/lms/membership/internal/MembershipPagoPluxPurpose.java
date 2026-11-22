package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: MembershipPagoPluxPurpose
 *
 * Propósito {@code MEMBERSHIP} de PagoPlux (spec 2026-11-18 §4.6): {@code ref} es el id de una {@code member_subscription} de fuente
 * {@code PAGOPLUX} creada antes (alta pública, alta con sesión o «Renovar»). {@code quote} exige la venta abierta con precio de pago y fija
 * el precio VIGENTE de la oferta; la fila debe ser de la institución del pedido y de quien paga: con sesión, una PENDING o ACTIVE suya; sin
 * sesión (alta pública), solo una PENDING creada en las últimas {@link MemberSubscriptionService#PENDING_MAX_AGE}. Cualquier otra
 * referencia (inexistente, de otra institución, de otra fuente, de otro usuario) da el mismo 404. {@code fulfill} delega en
 * {@link MemberSubscriptionService#activatePrepaid}, que abre su propia transacción y es idempotente por el id de transacción.
 */
@Component
class MembershipPagoPluxPurpose implements PaymentPurposeHandler {

    static final String PURPOSE = "MEMBERSHIP";
    static final String DEFAULT_DESCRIPTION = "Membresía";

    private final MemberSubscriptionStore subs;
    private final MembershipOfferService offers;
    private final MemberSubscriptionService service;

    MembershipPagoPluxPurpose(MemberSubscriptionStore subs, MembershipOfferService offers, MemberSubscriptionService service) {
        this.subs = subs;
        this.offers = offers;
        this.service = service;
    }

    @Override
    public boolean supports(String purpose) { return PURPOSE.equals(purpose); }

    /**
     * Function: canonicalRef
     *
     * El id en su forma canónica ({@link UUID#toString()}: minúsculas y grupos completos), sea cual sea la grafía que acepte {@link UUID#fromString}.
     */
    @Override
    public String canonicalRef(String ref) { return parse(ref).toString(); }

    @Override
    public Quote quote(QuoteRequest request) {
        UUID id = parse(request.ref());
        MembershipOfferStore.Offer offer = offers.requireOpen(request.tenantId());   // 409 MEMBERSHIP_CLOSED
        if (offer.priceCents() <= 0) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);   // la gratuita no se cobra
        MemberSub s = subs.byId(id).filter(x -> request.tenantId().equals(x.tenantId()) && x.source() == MemberSource.PAGOPLUX)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (request.userId() == null) {
            // alta pública: solo una PENDING reciente (nunca la ACTIVE de alguien: eso sería renovar la membresía de otro)
            boolean recentPending = s.status() == SubscriptionStatus.PENDING && s.createdAt() != null
                    && s.createdAt().isAfter(Instant.now().minus(MemberSubscriptionService.PENDING_MAX_AGE));
            if (!recentPending) throw new DomainException(ErrorCode.NOT_FOUND);
        } else {
            if (!request.userId().equals(s.userId())) throw new DomainException(ErrorCode.NOT_FOUND);
            if (s.status() != SubscriptionStatus.PENDING && s.status() != SubscriptionStatus.ACTIVE) throw new DomainException(ErrorCode.BILLING_STATE);
        }
        String title = offer.title();
        return new Quote(offer.priceCents(), title == null || title.isBlank() ? DEFAULT_DESCRIPTION : title.trim());
    }

    @Override
    public UUID fulfill(PaidIntent paid) {
        return service.activatePrepaid(paid.tenantId(), parse(paid.ref()), paid.transactionId(), paid.amountCents(), paid.paidAt());
    }

    /**
     * Function: parse
     *
     * {@code ref}: un UUID; mal formado ⇒ 422 (sin el valor en el mensaje).
     */
    private static UUID parse(String ref) {
        if (ref == null || ref.isBlank()) throw new DomainException(ErrorCode.VALIDATION, "ref");
        try {
            return UUID.fromString(ref.trim());
        } catch (IllegalArgumentException e) {
            throw new DomainException(ErrorCode.VALIDATION, "ref");
        }
    }
}
