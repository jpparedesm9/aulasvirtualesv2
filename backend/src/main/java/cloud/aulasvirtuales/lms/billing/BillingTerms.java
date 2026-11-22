package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/**
 * Interface: BillingTerms
 *
 * Términos de cobro configurables en el portal que otros módulos necesitan (spec A §4.1, spec B §2, ADR-0101).
 */
public interface BillingTerms {
    /**
     * Function: graceDays
     *
     * Días que se conserva el derecho tras un pago fallido ({@code billing.grace_days}, 7 por defecto).
     */
    int graceDays();
    /**
     * Function: holdDays
     *
     * Días que un cobro tarda en contar como disponible para retirar ({@code billing.hold_days}, 14 por defecto).
     */
    int holdDays();
    /**
     * Function: commissionPct
     *
     * Comisión por venta de la institución: la de su plan vigente, o {@code billing.withdrawal_commission_pct} si el plan no fija una; 0 si está exenta.
     *
     * Parameters:
     *
     *    tenantId - Institución que vende.
     */
    int commissionPct(UUID tenantId);
    /**
     * Function: estimateProcessorFeeCents
     *
     * Tarifa del procesador estimada para un cobro cuyo evento no la trae: {@code billing.processor_fee_bp} puntos básicos del bruto
     * (al centavo, mitad hacia arriba) más {@code billing.processor_fee_fixed_cents}.
     */
    int estimateProcessorFeeCents(int grossCents);
    /**
     * Function: estimateFeeCents
     *
     * Tarifa estimada según el proveedor del cobro (spec 2026-11-18 §4.7): {@code PAGOPLUX} usa {@code billing.pagoplux_fee_bp} y
     * {@code billing.pagoplux_fee_fixed_cents} (0 si no están configurados); cualquier otro, {@link #estimateProcessorFeeCents}.
     */
    int estimateFeeCents(String provider, int grossCents);
}
