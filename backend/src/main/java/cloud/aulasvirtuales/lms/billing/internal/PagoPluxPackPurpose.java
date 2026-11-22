package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.internal.AddonPackStore.Pack;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: PagoPluxPackPurpose
 *
 * PagoPlux {@code PACK} purpose (spec 2026-11-18 §4.6): pack of units from the catalog ({@code billing_addon_pack}). {@code ref} is the
 * pack code. {@code quote} validates that it exists and is active and fixes the catalog price (never the client's); {@code fulfill}
 * delegates to {@link PackService#fulfilExternal}, which records the payment and credits the units in one transaction and is idempotent by
 * the transaction id.
 */
@Component
class PagoPluxPackPurpose implements PaymentPurposeHandler {

    static final String PURPOSE = "PACK";

    private final PackService packService;
    private final AddonPackStore packs;

    PagoPluxPackPurpose(PackService packService, AddonPackStore packs) {
        this.packService = packService;
        this.packs = packs;
    }

    @Override
    public boolean supports(String purpose) { return PURPOSE.equals(purpose); }

    /**
     * Function: canonicalRef
     *
     * The code normalized as in the PayPal checkout ({@link PackService#normalizeCode}); whether it exists is decided by the quote.
     */
    @Override
    public String canonicalRef(String ref) {
        if (ref == null) throw new DomainException(ErrorCode.VALIDATION, "ref");
        return PackService.normalizeCode(ref);
    }

    /**
     * Function: quote
     *
     * Validates that the pack exists and is active and fixes the catalog price (never the client's).
     *
     * Parameters:
     *
     *    request - Institution and pack code.
     *
     * Returns:
     *
     *    The pack price in cents and the charge description.
     *
     * Throws:
     *
     *    DomainException - 422 if the reference is missing; {@code PACK_NOT_FOUND} if it does not exist or is inactive.
     */
    @Override
    public Quote quote(QuoteRequest request) {
        if (request.ref() == null) throw new DomainException(ErrorCode.VALIDATION, "ref");
        Pack pack = packs.byCode(PackService.normalizeCode(request.ref())).filter(Pack::active).orElseThrow(() -> new DomainException(ErrorCode.PACK_NOT_FOUND));
        return new Quote(pack.priceCents(), "Aulas Virtuales · " + pack.name());
    }

    /**
     * Function: fulfill
     *
     * Records the payment and credits the units with {@link PackService#fulfilExternal}; idempotent by the transaction id.
     *
     * Parameters:
     *
     *    paid - Charged order.
     *
     * Returns:
     *
     *    The {@code billing_payment} id.
     */
    @Override
    public UUID fulfill(PaidIntent paid) {
        return packService.fulfilExternal(paid.tenantId(), paid.payerUserId(), paid.ref(), PaymentStore.PROVIDER_PAGOPLUX, paid.transactionId(), paid.amountCents(), paid.paidAt());
    }
}
