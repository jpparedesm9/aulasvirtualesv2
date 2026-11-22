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
 * PagoPlux {@code MEMBERSHIP} purpose (spec 2026-11-18 §4.6): {@code ref} is the id of a {@code member_subscription} of source
 * {@code PAGOPLUX} created earlier (public sign-up, signed-in sign-up or «Renew»). {@code quote} requires the sale open with a paid price
 * and fixes the offer's CURRENT price; the row must belong to the order's institution and to whoever pays: with a session, a PENDING or
 * ACTIVE of their own; without a session (public sign-up), only a PENDING created within the last
 * {@link MemberSubscriptionService#PENDING_MAX_AGE}. Any other reference (nonexistent, of another institution, of another source, of
 * another user) gives the same 404. {@code fulfill} delegates to {@link MemberSubscriptionService#activatePrepaid}, which opens its own
 * transaction and is idempotent by the transaction id.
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
     * The id in its canonical form ({@link UUID#toString()}: lower case and full groups), whatever spelling {@link UUID#fromString}
     * accepts.
     */
    @Override
    public String canonicalRef(String ref) { return parse(ref).toString(); }

    @Override
    public Quote quote(QuoteRequest request) {
        UUID id = parse(request.ref());
        MembershipOfferStore.Offer offer = offers.requireOpen(request.tenantId());   // 409 MEMBERSHIP_CLOSED
        if (offer.priceCents() <= 0) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);   // the free one is not charged
        MemberSub s = subs.byId(id).filter(x -> request.tenantId().equals(x.tenantId()) && x.source() == MemberSource.PAGOPLUX)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (request.userId() == null) {
            // public sign-up: only a recent PENDING (never someone's ACTIVE: that would be renewing another person's membership)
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
     * {@code ref}: a UUID; malformed ⇒ 422 (without the value in the message).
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
