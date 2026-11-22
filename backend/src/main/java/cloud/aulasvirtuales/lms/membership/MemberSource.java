package cloud.aulasvirtuales.lms.membership;

/**
 * Enum: MemberSource
 *
 * Origin of a membership: PayPal subscription, free membership (price 0), manual grant (reserved, R13) or one-time PagoPlux payment
 * (prepaid).
 */
public enum MemberSource { PAYPAL, FREE, MANUAL, PAGOPLUX }
