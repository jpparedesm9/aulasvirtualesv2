package cloud.aulasvirtuales.lms.membership;

import java.util.UUID;

/**
 * Interface: MembershipRefunds
 *
 * Reembolso manual de un cobro de membresía de PagoPlux, hecho por el superadministrador fuera de la aplicación (spec 2026-11-18 §4.7: el
 * Plan 1 no reembolsa en PagoPlux). Solo asienta: {@code REFUND} con la comisión devuelta por el mismo camino del libro mayor que el
 * webhook de PayPal, y el pago pasa a {@code REFUNDED} si queda reembolsado entero. No toca el acceso del miembro.
 */
public interface MembershipRefunds {

    /**
     * Function: refundManually
     *
     * Asienta el reembolso de {@code amountCents} (1..lo que queda por reembolsar) del pago, con la referencia externa
     * {@code "manual:" + reference}: idempotente (la misma referencia del mismo pago asienta una sola vez) y única (otro pago no puede
     * reutilizarla, 409). 404 si el pago no existe; 422 si no es de membresía de PagoPlux o los datos no son válidos; 409 si el importe
     * supera lo que queda por reembolsar (sin asientos). Una transacción con la fila del pago bloqueada y la auditoría dentro.
     *
     * Parameters:
     *
     *    paymentId   - Pago de membresía de PagoPlux que se reembolsa.
     *    amountCents - Importe devuelto, entre 1 y lo que queda por reembolsar.
     *    reference   - Referencia escrita por la persona (1 a 100 caracteres); se guarda como {@code manual:} más la referencia.
     *    note        - Nota (1 a 500 caracteres).
     *    actor       - Superadministrador que lo asienta; queda en la auditoría.
     *
     * Throws:
     *
     *    DomainException - 404 si el pago no existe; 422 si no es de membresía de PagoPlux o los datos no son válidos; 409 si el importe
     *    supera lo reembolsable o la referencia ya es de otro pago o importe.
     */
    void refundManually(UUID paymentId, long amountCents, String reference, String note, UUID actor);
}
