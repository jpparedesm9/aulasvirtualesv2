package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/** Términos de cobro configurables en el portal que otros módulos necesitan (spec A §4.1, spec B §2, ADR-0101). */
public interface BillingTerms {
    /** Días que se conserva el derecho tras un pago fallido ({@code billing.grace_days}, 14 por defecto). */
    int graceDays();
    /** Días que un cobro tarda en contar como disponible para retirar ({@code billing.hold_days}, 7 por defecto). */
    int holdDays();
    /** Comisión por venta de la institución: la de su plan vigente, o {@code billing.withdrawal_commission_pct} si el plan no fija una; 0 si está exenta. */
    int commissionPct(UUID tenantId);
    /**
     * Tarifa del procesador estimada para un cobro cuyo evento no la trae: {@code billing.processor_fee_bp} puntos básicos del bruto
     * (al centavo, mitad hacia arriba) más {@code billing.processor_fee_fixed_cents}.
     */
    int estimateProcessorFeeCents(int grossCents);
}
