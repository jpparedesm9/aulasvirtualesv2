package cloud.aulasvirtuales.lms.withdrawal.internal;

/**
 * Class: WithdrawalMath
 *
 * Commission and net of a withdrawal in integers (spec C §4): commission = round(gross × pct / 100), .5 rounded up; net = gross −
 * commission.
 */
public final class WithdrawalMath {

    /**
     * Class: Split
     *
     * The gross, the percentage and the resulting commission and net cents.
     */
    public record Split(long grossCents, int commissionPct, long commissionCents, long netCents) { }

    private WithdrawalMath() { }

    /**
     * Function: split
     *
     * Splits the gross into commission and net. {@code Math.multiplyExact} and {@code Math.addExact} avoid silent overflow.
     *
     * Parameters:
     *
     *    grossCents    - Gross in cents, positive.
     *    commissionPct - Integer commission percentage, from 0 to 100.
     *
     * Returns:
     *
     *    The gross, the percentage, the commission and the net.
     *
     * Throws:
     *
     *    IllegalArgumentException - If the gross is not positive or the percentage is not between 0 and 100.
     */
    public static Split split(long grossCents, int commissionPct) {
        if (grossCents <= 0) throw new IllegalArgumentException("grossCents must be positive");
        if (commissionPct < 0 || commissionPct > 100) throw new IllegalArgumentException("commissionPct must be between 0 and 100");
        // (g·p + 50) / 100 is the rounding of g·p/100 with the half rounded up for non-negative integers; multiplyExact avoids silent
        // overflow
        long commission = Math.addExact(Math.multiplyExact(grossCents, (long) commissionPct), 50L) / 100L;
        return new Split(grossCents, commissionPct, commission, grossCents - commission);
    }
}
