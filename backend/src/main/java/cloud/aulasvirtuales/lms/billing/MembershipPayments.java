package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Cobros de membresías en {@code billing_payment} (kind MEMBERSHIP), para el módulo de membresías (spec B §3, §4.5). */
public interface MembershipPayments {

    record MembershipPayment(UUID id, UUID memberSubscriptionId, int amountCents, String status, Instant paidAt, Instant refundedAt) { }

    /**
     * Inserta el cobro si su venta de PayPal es nueva y devuelve su id; vacío si la venta ya estaba registrada. Se une a la
     * transacción del llamador: así el asiento del libro mayor entra en la misma transacción (spec B §4.5).
     */
    Optional<UUID> recordSale(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt);

    /** Cobros de membresía de la institución, el más reciente primero. */
    List<MembershipPayment> page(UUID tenantId, int page, int size);

    long count(UUID tenantId);
}
