package cloud.aulasvirtuales.lms.pagoplux;

/**
 * Interface: PagoPluxStatus
 *
 * PagoPlux status for other modules (e.g. which payment methods to offer).
 */
public interface PagoPluxStatus {

    /**
     * Function: enabled
     *
     * True if the superadministrator activated it, the configuration is complete and the hash pepper is defined.
     *
     * Returns:
     *
     *    True if PagoPlux can be offered as a payment method.
     */
    boolean enabled();

    /**
     * Function: taxIncluded
     *
     * True if PagoPlux is active ({@link #enabled()}) and its tax base is {@code BASE12}: the catalog price already includes VAT and the
     * payment page announces it («VAT included»). It never throws: without PagoPlux configured it is false.
     *
     * Returns:
     *
     *    True if the displayed price already includes VAT.
     */
    boolean taxIncluded();
}
