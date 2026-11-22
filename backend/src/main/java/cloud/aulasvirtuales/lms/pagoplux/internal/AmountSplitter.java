package cloud.aulasvirtuales.lms.pagoplux.internal;

/**
 * Class: AmountSplitter
 *
 * Breakdown of the amount for the Paybox according to {@code billing.pagoplux_tax_mode} (spec §4.7): the visible total is the catalog price
 * and goes whole in a single base. {@code BASE0}: everything in the 0 % base. {@code BASE12}: everything in the VAT base, tax included.
 */
public final class AmountSplitter {

    /**
     * Class: Split
     *
     * Amount in cents split between the 0 % base and the VAT base; one of the two is always zero.
     */
    public record Split(int base0Cents, int base12Cents) { }

    private AmountSplitter() { }

    /**
     * Function: split
     *
     * Assigns the full amount to a single base according to the tax mode.
     *
     * Parameters:
     *
     *    amountCents - Total amount in cents.
     *    taxMode     - {@code BASE0} or {@code BASE12}.
     *
     * Returns:
     *
     *    The breakdown for the Paybox.
     *
     * Throws:
     *
     *    IllegalArgumentException - If the tax mode is unknown.
     */
    public static Split split(int amountCents, String taxMode) {
        if ("BASE0".equals(taxMode)) return new Split(amountCents, 0);
        if ("BASE12".equals(taxMode)) return new Split(0, amountCents);
        throw new IllegalArgumentException("Modo de impuesto desconocido: " + taxMode);
    }
}
