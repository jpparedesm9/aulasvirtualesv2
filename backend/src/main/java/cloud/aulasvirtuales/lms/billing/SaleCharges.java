package cloud.aulasvirtuales.lms.billing;

/**
 * Class: SaleCharges
 *
 * Split of a membership sale (spec «correct money» §4.1): processor fee and platform commission, in cents, fixed at the instant of the
 * sale. Fee + commission never exceed the gross amount: if they would, the commission is trimmed.
 *
 * Parameters:
 *
 *    feeCents        - Processor fee in cents.
 *    feeEstimated    - {@code true} if the fee did not come valid in the event and was estimated with the platform settings.
 *    commissionPct   - Percentage in force at sale time (0 for an exempt institution).
 *    commissionCents - Platform commission in cents.
 */
public record SaleCharges(int feeCents, boolean feeEstimated, int commissionPct, int commissionCents) {

    /**
     * Function: SaleCharges
     *
     * Compact constructor: rejects negative charges and a percentage outside 0 to 100.
     *
     * Throws:
     *
     *    IllegalArgumentException - If any charge is negative or {@code commissionPct} is not between 0 and 100.
     */
    public SaleCharges {
        if (feeCents < 0 || commissionCents < 0) throw new IllegalArgumentException("cargos negativos");
        if (commissionPct < 0 || commissionPct > 100) throw new IllegalArgumentException("commissionPct");
    }

    /**
     * Function: of
     *
     * Computes the split of a sale. The commission is rounded to the cent, half up, and trimmed so that fee plus commission do not exceed
     * the gross amount.
     *
     * Parameters:
     *
     *    grossCents        - Gross amount of the sale in cents (non-negative).
     *    feeFromEvent      - Fee from the PayPal event; null, negative or greater than the gross amount means the estimate is used (Review
     *    Focus 1).
     *    estimatedFeeCents - Fee estimated with {@code billing.processor_fee_bp} and {@code billing.processor_fee_fixed_cents}; trimmed to
     *    the gross amount.
     *    commissionPct     - Commission percentage in force.
     *
     * Returns:
     *
     *    The split fixed at sale time.
     *
     * Throws:
     *
     *    IllegalArgumentException - If the gross amount is negative or the percentage is not between 0 and 100.
     */
    public static SaleCharges of(int grossCents, Integer feeFromEvent, int estimatedFeeCents, int commissionPct) {
        if (grossCents < 0) throw new IllegalArgumentException("grossCents");
        boolean estimated = feeFromEvent == null || feeFromEvent < 0 || feeFromEvent > grossCents;
        int fee = estimated ? Math.min(Math.max(estimatedFeeCents, 0), grossCents) : feeFromEvent;
        long commission = (grossCents * (long) commissionPct + 50) / 100;   // to the cent, half up (non-negative amounts)
        return new SaleCharges(fee, estimated, commissionPct, (int) Math.min(commission, grossCents - fee));
    }

    /**
     * Function: netCents
     *
     * What is credited to the institution: gross minus fee and commission.
     *
     * Parameters:
     *
     *    grossCents - Gross amount of the sale.
     *
     * Returns:
     *
     *    The net amount in cents.
     */
    public int netCents(int grossCents) { return grossCents - feeCents - commissionCents; }
}
