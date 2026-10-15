package cloud.aulasvirtuales.lms.withdrawal.internal;

/** Comisión y neto de un retiro en enteros (spec C §4): comisión = round(bruto × pct / 100), .5 hacia arriba; neto = bruto − comisión. */
public final class WithdrawalMath {

    public record Split(long grossCents, int commissionPct, long commissionCents, long netCents) { }

    private WithdrawalMath() { }

    public static Split split(long grossCents, int commissionPct) {
        if (grossCents <= 0) throw new IllegalArgumentException("grossCents must be positive");
        if (commissionPct < 0 || commissionPct > 100) throw new IllegalArgumentException("commissionPct must be between 0 and 100");
        // (g·p + 50) / 100 es el redondeo de g·p/100 con la mitad hacia arriba para enteros no negativos; multiplyExact evita desbordar en silencio
        long commission = Math.addExact(Math.multiplyExact(grossCents, (long) commissionPct), 50L) / 100L;
        return new Split(grossCents, commissionPct, commission, grossCents - commission);
    }
}
