package cloud.aulasvirtuales.lms.membership;

import java.util.UUID;

/**
 * Reembolso manual de un cobro de membresía de PagoPlux, hecho por el superadministrador fuera de la aplicación (spec 2026-11-18 §4.7: el
 * Plan 1 no reembolsa en PagoPlux). Solo asienta: {@code REFUND} con la comisión devuelta por el mismo camino del libro mayor que el
 * webhook de PayPal, y el pago pasa a {@code REFUNDED} si queda reembolsado entero. No toca el acceso del miembro.
 */
public interface MembershipRefunds {

    /**
     * Asienta el reembolso de {@code amountCents} (1..lo que queda por reembolsar) del pago, con la referencia externa
     * {@code "manual:" + reference}: idempotente (la misma referencia del mismo pago asienta una sola vez) y única (otro pago no puede
     * reutilizarla, 409). 404 si el pago no existe; 422 si no es de membresía de PagoPlux o los datos no son válidos; 409 si el importe
     * supera lo que queda por reembolsar (sin asientos). Una transacción con la fila del pago bloqueada y la auditoría dentro.
     */
    void refundManually(UUID paymentId, long amountCents, String reference, String note, UUID actor);
}
