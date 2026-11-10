package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Cobros de membresías en {@code billing_payment} (kind MEMBERSHIP), para el módulo de membresías (spec B §3, §4.5). */
public interface MembershipPayments {

    /** {@code feeCents} y {@code commissionCents}: los cargos fijados al vender (0 en los cobros anteriores a la venta neta). */
    record MembershipPayment(UUID id, UUID memberSubscriptionId, int amountCents, String status, Instant paidAt, Instant refundedAt, int feeCents, int commissionCents) { }

    /** Bruto y comisión fijada al vender de un pago (comisión 0 en los pagos anteriores a la venta neta). */
    record PaymentCharges(int amountCents, int commissionCents) { }

    /**
     * Inserta el cobro con sus cargos (tarifa y comisión fijadas al vender) si su venta de PayPal es nueva y devuelve su id; vacío si la
     * venta ya estaba registrada. Se une a la transacción del llamador: así los asientos del libro mayor entran en la misma transacción
     * (spec B §4.5).
     */
    Optional<UUID> recordSale(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt, SaleCharges charges);

    /** Bruto y comisión del pago; vacío si no existe. */
    Optional<PaymentCharges> charges(UUID paymentId);

    /** Cobros de membresía de la institución, el más reciente primero. */
    List<MembershipPayment> page(UUID tenantId, int page, int size);

    long count(UUID tenantId);
}
