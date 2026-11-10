package cloud.aulasvirtuales.lms.billing;

/**
 * Reparto de una venta de membresía (spec «dinero correcto» §4.1): tarifa del procesador y comisión de la plataforma, en centavos,
 * fijados en el instante de la venta. Tarifa + comisión nunca superan el bruto: si lo harían, se recorta la comisión.
 *
 * @param feeEstimated {@code true} si la tarifa no vino válida en el evento y se estimó con los ajustes de plataforma
 * @param commissionPct porcentaje vigente al vender (0 para una institución exenta)
 */
public record SaleCharges(int feeCents, boolean feeEstimated, int commissionPct, int commissionCents) {

    public SaleCharges {
        if (feeCents < 0 || commissionCents < 0) throw new IllegalArgumentException("cargos negativos");
        if (commissionPct < 0 || commissionPct > 100) throw new IllegalArgumentException("commissionPct");
    }

    /**
     * @param feeFromEvent tarifa del evento de PayPal; nula, negativa o mayor que el bruto ⇒ se usa la estimación (Review Focus 1)
     * @param estimatedFeeCents tarifa estimada con {@code billing.processor_fee_bp} y {@code billing.processor_fee_fixed_cents}; se recorta al bruto
     */
    public static SaleCharges of(int grossCents, Integer feeFromEvent, int estimatedFeeCents, int commissionPct) {
        if (grossCents < 0) throw new IllegalArgumentException("grossCents");
        boolean estimated = feeFromEvent == null || feeFromEvent < 0 || feeFromEvent > grossCents;
        int fee = estimated ? Math.min(Math.max(estimatedFeeCents, 0), grossCents) : feeFromEvent;
        long commission = (grossCents * (long) commissionPct + 50) / 100;   // al centavo, mitad hacia arriba (importes no negativos)
        return new SaleCharges(fee, estimated, commissionPct, (int) Math.min(commission, grossCents - fee));
    }

    /** Lo que se acredita a la institución: bruto menos tarifa y comisión. */
    public int netCents(int grossCents) { return grossCents - feeCents - commissionCents; }
}
