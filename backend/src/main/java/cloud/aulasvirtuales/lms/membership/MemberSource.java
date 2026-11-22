package cloud.aulasvirtuales.lms.membership;

/**
 * Enum: MemberSource
 *
 * Origen de una membresía: suscripción de PayPal, membresía gratuita (precio 0), concesión manual (reservada, R13) o pago único con PagoPlux (prepago).
 */
public enum MemberSource { PAYPAL, FREE, MANUAL, PAGOPLUX }
