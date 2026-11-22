package cloud.aulasvirtuales.lms.pagoplux.internal;

/**
 * Class: AmountSplitter
 *
 * Desglose del importe para el Paybox según {@code billing.pagoplux_tax_mode} (spec §4.7): el total visible es el precio de catálogo y
 * va entero en una sola base. {@code BASE0}: todo en base 0 %. {@code BASE12}: todo en base con IVA, impuesto incluido.
 */
public final class AmountSplitter {

    /**
     * Class: Split
     *
     * Importe en centavos repartido entre la base 0 % y la base con IVA; una de las dos es siempre cero.
     */
    public record Split(int base0Cents, int base12Cents) { }

    private AmountSplitter() { }

    /**
     * Function: split
     *
     * Asigna el importe completo a una sola base según el modo de impuesto.
     *
     * Parameters:
     *
     *    amountCents - Importe total en centavos.
     *    taxMode     - {@code BASE0} o {@code BASE12}.
     *
     * Returns:
     *
     *    El desglose para el Paybox.
     *
     * Throws:
     *
     *    IllegalArgumentException - Si el modo de impuesto es desconocido.
     */
    public static Split split(int amountCents, String taxMode) {
        if ("BASE0".equals(taxMode)) return new Split(amountCents, 0);
        if ("BASE12".equals(taxMode)) return new Split(0, amountCents);
        throw new IllegalArgumentException("Modo de impuesto desconocido: " + taxMode);
    }
}
