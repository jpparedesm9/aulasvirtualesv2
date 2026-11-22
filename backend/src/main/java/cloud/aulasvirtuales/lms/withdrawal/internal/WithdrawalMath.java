package cloud.aulasvirtuales.lms.withdrawal.internal;

/**
 * Class: WithdrawalMath
 *
 * Comisión y neto de un retiro en enteros (spec C §4): comisión = round(bruto × pct / 100), .5 hacia arriba; neto = bruto − comisión.
 */
public final class WithdrawalMath {

    /**
     * Class: Split
     *
     * El bruto, el porcentaje y los centavos de comisión y neto resultantes.
     */
    public record Split(long grossCents, int commissionPct, long commissionCents, long netCents) { }

    private WithdrawalMath() { }

    /**
     * Function: split
     *
     * Divide el bruto en comisión y neto. {@code Math.multiplyExact} y {@code Math.addExact} evitan desbordar en silencio.
     *
     * Parameters:
     *
     *    grossCents    - Bruto en centavos, positivo.
     *    commissionPct - Porcentaje entero de comisión, de 0 a 100.
     *
     * Returns:
     *
     *    El bruto, el porcentaje, la comisión y el neto.
     *
     * Throws:
     *
     *    IllegalArgumentException - Si el bruto no es positivo o el porcentaje no está entre 0 y 100.
     */
    public static Split split(long grossCents, int commissionPct) {
        if (grossCents <= 0) throw new IllegalArgumentException("grossCents must be positive");
        if (commissionPct < 0 || commissionPct > 100) throw new IllegalArgumentException("commissionPct must be between 0 and 100");
        // (g·p + 50) / 100 es el redondeo de g·p/100 con la mitad hacia arriba para enteros no negativos; multiplyExact evita desbordar en silencio
        long commission = Math.addExact(Math.multiplyExact(grossCents, (long) commissionPct), 50L) / 100L;
        return new Split(grossCents, commissionPct, commission, grossCents - commission);
    }
}
