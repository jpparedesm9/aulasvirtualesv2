package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.internal.AddonPackStore.Pack;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Propósito {@code PACK} de PagoPlux (spec 2026-11-18 §4.6): paquete de unidades del catálogo ({@code billing_addon_pack}). {@code ref} es el
 * código del paquete. {@code quote} valida que exista y esté activo y fija el precio del catálogo (nunca el del cliente); {@code fulfill}
 * delega en {@link PackService#fulfilExternal}, que asienta el pago y acredita las unidades en una transacción y es idempotente por el id de
 * transacción.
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

    /** El código normalizado como en el checkout de PayPal ({@link PackService#normalizeCode}); si existe lo decide la cotización. */
    @Override
    public String canonicalRef(String ref) {
        if (ref == null) throw new DomainException(ErrorCode.VALIDATION, "ref");
        return PackService.normalizeCode(ref);
    }

    @Override
    public Quote quote(QuoteRequest request) {
        if (request.ref() == null) throw new DomainException(ErrorCode.VALIDATION, "ref");
        Pack pack = packs.byCode(PackService.normalizeCode(request.ref())).filter(Pack::active).orElseThrow(() -> new DomainException(ErrorCode.PACK_NOT_FOUND));
        return new Quote(pack.priceCents(), "Aulas Virtuales · " + pack.name());
    }

    @Override
    public UUID fulfill(PaidIntent paid) {
        return packService.fulfilExternal(paid.tenantId(), paid.payerUserId(), paid.ref(), PaymentStore.PROVIDER_PAGOPLUX, paid.transactionId(), paid.amountCents(), paid.paidAt());
    }
}
