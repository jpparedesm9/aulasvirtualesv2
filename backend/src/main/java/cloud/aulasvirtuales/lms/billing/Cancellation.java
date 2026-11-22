package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: Cancellation
 *
 * Datos de la baja de una suscripción: cuándo y quién la pidió, el motivo (opcional) y, cuando la baja ya consta en PayPal, el
 * instante de confirmación. Vive en la raíz de {@code billing} porque {@code membership} también la usa.
 *
 * Parameters:
 *
 *    requestedAt - Cuándo se pidió la baja.
 *    origin      - Quién la originó ({@link CancelOrigin}).
 *    reasonCode  - Código del motivo, si se eligió.
 *    reasonText  - Texto libre del motivo.
 *    actor       - Usuario que la pidió; nulo si la originó el sistema.
 *    note        - Nota interna.
 *    confirmedAt - Instante en que la baja constó en PayPal; nulo mientras falte confirmarla.
 */
public record Cancellation(Instant requestedAt, CancelOrigin origin, String reasonCode, String reasonText, UUID actor, String note,
                           Instant confirmedAt) {
    /**
     * Function: pending
     *
     * ¿Falta confirmar la baja en PayPal?
     */
    public boolean pending() { return confirmedAt == null; }

    /**
     * Function: isLateCharge
     *
     * Cobro tardío (spec §4.1.3): PayPal lo ejecutó DESPUÉS de pedida la baja (se compara la hora del cobro, no la de llegada del
     * webhook). Uno del mismo instante o anterior es legítimo. Sin fecha de petición (sin baja, o marcada antes de registrarla) nunca
     * lo es.
     *
     * Parameters:
     *
     *    c      - La baja; puede ser nula.
     *    paidAt - Hora del cobro según PayPal.
     *
     * Returns:
     *
     *    Verdadero si el cobro es posterior a la petición de baja.
     */
    public static boolean isLateCharge(Cancellation c, Instant paidAt) {
        return c != null && c.requestedAt() != null && paidAt != null && paidAt.isAfter(c.requestedAt());
    }
}
