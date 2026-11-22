package cloud.aulasvirtuales.lms.billing;

/**
 * Class: SaleCharges
 *
 * Reparto de una venta de membresía (spec «dinero correcto» §4.1): tarifa del procesador y comisión de la plataforma, en centavos,
 * fijados en el instante de la venta. Tarifa + comisión nunca superan el bruto: si lo harían, se recorta la comisión.
 *
 * Parameters:
 *
 *    feeCents        - Tarifa del procesador en centavos.
 *    feeEstimated    - {@code true} si la tarifa no vino válida en el evento y se estimó con los ajustes de plataforma.
 *    commissionPct   - Porcentaje vigente al vender (0 para una institución exenta).
 *    commissionCents - Comisión de la plataforma en centavos.
 */
public record SaleCharges(int feeCents, boolean feeEstimated, int commissionPct, int commissionCents) {

    /**
     * Function: SaleCharges
     *
     * Constructor compacto: rechaza cargos negativos y un porcentaje fuera de 0 a 100.
     *
     * Throws:
     *
     *    IllegalArgumentException - Si algún cargo es negativo o {@code commissionPct} no está entre 0 y 100.
     */
    public SaleCharges {
        if (feeCents < 0 || commissionCents < 0) throw new IllegalArgumentException("cargos negativos");
        if (commissionPct < 0 || commissionPct > 100) throw new IllegalArgumentException("commissionPct");
    }

    /**
     * Function: of
     *
     * Calcula el reparto de una venta. La comisión se redondea al centavo, mitad hacia arriba, y se recorta para que tarifa más comisión no
     * superen el bruto.
     *
     * Parameters:
     *
     *    grossCents        - Importe bruto de la venta en centavos (no negativo).
     *    feeFromEvent      - Tarifa del evento de PayPal; nula, negativa o mayor que el bruto implica usar la estimación (Review Focus 1).
     *    estimatedFeeCents - Tarifa estimada con {@code billing.processor_fee_bp} y {@code billing.processor_fee_fixed_cents}; se recorta al bruto.
     *    commissionPct     - Porcentaje de comisión vigente.
     *
     * Returns:
     *
     *    El reparto fijado al vender.
     *
     * Throws:
     *
     *    IllegalArgumentException - Si el bruto es negativo o el porcentaje no está entre 0 y 100.
     */
    public static SaleCharges of(int grossCents, Integer feeFromEvent, int estimatedFeeCents, int commissionPct) {
        if (grossCents < 0) throw new IllegalArgumentException("grossCents");
        boolean estimated = feeFromEvent == null || feeFromEvent < 0 || feeFromEvent > grossCents;
        int fee = estimated ? Math.min(Math.max(estimatedFeeCents, 0), grossCents) : feeFromEvent;
        long commission = (grossCents * (long) commissionPct + 50) / 100;   // al centavo, mitad hacia arriba (importes no negativos)
        return new SaleCharges(fee, estimated, commissionPct, (int) Math.min(commission, grossCents - fee));
    }

    /**
     * Function: netCents
     *
     * Lo que se acredita a la institución: bruto menos tarifa y comisión.
     *
     * Parameters:
     *
     *    grossCents - Importe bruto de la venta.
     *
     * Returns:
     *
     *    El neto en centavos.
     */
    public int netCents(int grossCents) { return grossCents - feeCents - commissionCents; }
}
