package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: MembershipPayments
 *
 * Cobros de membresías en {@code billing_payment} (kind MEMBERSHIP), para el módulo de membresías (spec B §3, §4.5).
 */
public interface MembershipPayments {

    /**
     * Class: MembershipPayment
     *
     * {@code feeCents} y {@code commissionCents}: los cargos fijados al vender (0 en los cobros anteriores a la venta neta).
     */
    record MembershipPayment(UUID id, UUID memberSubscriptionId, int amountCents, String status, Instant paidAt, Instant refundedAt, int feeCents, int commissionCents) { }

    /**
     * Class: PaymentCharges
     *
     * Bruto y comisión fijada al vender de un pago (comisión 0 en los pagos anteriores a la venta neta).
     */
    record PaymentCharges(int amountCents, int commissionCents) { }

    /**
     * Class: LastSale
     *
     * Último cobro de una suscripción de miembro (spec §4.4, reembolso del último pago). {@code commissionCents} es 0 en los cobros
     * anteriores a la venta neta. {@code status}: COMPLETED o REFUNDED. {@code adminRefundRequestedAt}: cuándo la institución pidió
     * reembolsarlo ({@link #markAdminRefundRequested}); nulo si nunca.
     */
    record LastSale(UUID paymentId, String paypalSaleId, int amountCents, int commissionCents, String status, Instant paidAt, boolean lateCharge,
                    Instant adminRefundRequestedAt) { }

    /**
     * Function: recordSale
     *
     * Inserta el cobro con sus cargos (tarifa y comisión fijadas al vender) si su venta de PayPal es nueva y devuelve su id; vacío si la
     * venta ya estaba registrada. Se une a la transacción del llamador: así los asientos del libro mayor entran en la misma transacción
     * (spec B §4.5).
     */
    Optional<UUID> recordSale(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt, SaleCharges charges);

    /**
     * Function: recordExternalSale
     *
     * Cobro de membresía de un proveedor sin venta de PayPal (PagoPlux, spec 2026-11-18 §4.6): como {@link #recordSale} pero con
     * {@code provider} y {@code externalRef} (su id de transacción) y {@code paypal_sale_id} nulo, así los repasos de PayPal lo saltan.
     * Inserta y devuelve su id si {@code (provider, externalRef)} es nuevo; vacío si ya estaba registrado. Lo decide el índice único
     * parcial {@code billing_payment_provider_ref}, también entre dos llamadas solapadas (la segunda espera a la primera y no inserta).
     * Se une a la transacción del llamador: los asientos del libro mayor entran en la misma.
     */
    Optional<UUID> recordExternalSale(String provider, UUID tenantId, UUID memberSubscriptionId, int amountCents, String externalRef, Instant paidAt,
                                      SaleCharges charges);

    /**
     * Function: externalPaymentId
     *
     * Id del pago de ese proveedor con esa referencia externa, si existe (el ya registrado cuando {@link #recordExternalSale} no inserta).
     */
    Optional<UUID> externalPaymentId(String provider, String externalRef);

    /**
     * Function: recordLateCharge
     *
     * Cobro tardío (spec §4.1.3: ejecutado después de pedida la baja): inserta el pago con {@code late_charge}, sin cargos (no entra en
     * el libro mayor), si su venta de PayPal es nueva y devuelve su id; vacío si la venta ya estaba registrada. Se une a la transacción
     * del llamador.
     */
    Optional<UUID> recordLateCharge(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt);

    /**
     * Function: refundLateCharge
     *
     * Reembolsa entero en PayPal un cobro tardío aún sin reembolsar (clave {@code "late-" + venta}) y, si PayPal lo acepta, lo deja
     * REFUNDED. Llamada HTTP: nunca dentro de una transacción. Nunca lanza: {@code false} si no se hizo (no es un cobro tardío pendiente
     * o PayPal falló); el tic rápido de billing reintenta los pendientes con la misma clave.
     */
    boolean refundLateCharge(UUID paymentId);

    /**
     * Function: lastSale
     *
     * El cobro más reciente (por fecha de pago) de la suscripción de miembro; vacío si no tiene. Un cobro tardío no cuenta: no paga
     * ningún periodo y se reembolsa solo ({@link #refundLateCharge}), así que nunca es «el último pago» que la institución reembolsa.
     */
    Optional<LastSale> lastSale(UUID memberSubscriptionId);

    /**
     * Function: markAdminRefundRequested
     *
     * Marca que la institución pide reembolsar este pago, antes de pedirlo a PayPal: en su propia transacción corta, con la fila del
     * pago bloqueada por la propia actualización. Solo la primera vez: {@code true} si la marcó ahora.
     */
    boolean markAdminRefundRequested(UUID paymentId);

    /**
     * Function: lockPayment
     *
     * Bloquea la fila del pago hasta el fin de la transacción del llamador (obligatoria), como el webhook de reembolso de billing:
     * serializa el asiento de un reembolso con el del webhook del mismo pago.
     */
    void lockPayment(UUID paymentId);

    /**
     * Function: markRefundedIfSettled
     *
     * Dentro de la transacción del llamador y con el pago bloqueado: lo pasa a REFUNDED si lo reembolsado en el libro mayor alcanza su
     * bruto (la misma regla que el webhook de reembolso). {@code true} si cambió ahora.
     */
    boolean markRefundedIfSettled(UUID paymentId);

    /**
     * Class: PaymentSource
     *
     * De quién y de qué es un pago: institución, tipo ({@code kind}), proveedor ({@code PAYPAL}|{@code PAGOPLUX}) y si es un cobro tardío.
     */
    record PaymentSource(UUID tenantId, String kind, String provider, boolean lateCharge) { }

    /**
     * Function: source
     *
     * Institución, tipo y proveedor del pago (de cualquier tipo); vacío si no existe.
     */
    Optional<PaymentSource> source(UUID paymentId);

    /**
     * Function: charges
     *
     * Bruto y comisión del pago; vacío si no existe.
     */
    Optional<PaymentCharges> charges(UUID paymentId);

    /**
     * Function: page
     *
     * Cobros de membresía de la institución, el más reciente primero.
     */
    List<MembershipPayment> page(UUID tenantId, int page, int size);

    /**
     * Function: count
     *
     * Cuántos cobros de membresía tiene la institución (el total que pagina {@link #page}).
     */
    long count(UUID tenantId);
}
