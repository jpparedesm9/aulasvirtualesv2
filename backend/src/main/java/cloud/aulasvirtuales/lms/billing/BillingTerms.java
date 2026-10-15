package cloud.aulasvirtuales.lms.billing;

/** Términos de cobro configurables en el portal que otros módulos necesitan (spec A §4.1, spec B §2). */
public interface BillingTerms {
    /** Días que se conserva el derecho tras un pago fallido ({@code billing.grace_days}, 7 por defecto). */
    int graceDays();
    /** Días que un cobro tarda en contar como disponible para retirar ({@code billing.hold_days}, 7 por defecto). */
    int holdDays();
}
