package cloud.aulasvirtuales.lms.pagoplux;

/** Estado de PagoPlux para otros módulos (p. ej. qué medios de pago ofrecer). */
public interface PagoPluxStatus {

    /** Verdadero si el superadministrador lo activó, la configuración está completa y la pimienta del hash está definida. */
    boolean enabled();

    /**
     * Verdadero si PagoPlux está activo ({@link #enabled()}) y su base de impuesto es {@code BASE12}: el precio del catálogo ya lleva el IVA
     * y la página de pago lo anuncia («IVA incluido»). Nunca lanza: sin PagoPlux configurado es falso.
     */
    boolean taxIncluded();
}
