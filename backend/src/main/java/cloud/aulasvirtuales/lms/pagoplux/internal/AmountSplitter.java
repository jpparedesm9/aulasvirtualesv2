package cloud.aulasvirtuales.lms.pagoplux.internal;

/**
 * Desglose del importe para el Paybox según {@code billing.pagoplux_tax_mode} (spec §4.7): el total visible es el precio de catálogo y
 * va entero en una sola base. {@code BASE0}: todo en base 0 %. {@code BASE12}: todo en base con IVA, impuesto incluido.
 */
public final class AmountSplitter {

    public record Split(int base0Cents, int base12Cents) { }

    private AmountSplitter() { }

    public static Split split(int amountCents, String taxMode) {
        if ("BASE0".equals(taxMode)) return new Split(amountCents, 0);
        if ("BASE12".equals(taxMode)) return new Split(0, amountCents);
        throw new IllegalArgumentException("Modo de impuesto desconocido: " + taxMode);
    }
}
