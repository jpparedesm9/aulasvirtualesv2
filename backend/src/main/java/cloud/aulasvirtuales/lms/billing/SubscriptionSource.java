package cloud.aulasvirtuales.lms.billing;

/** Origen de una suscripción: cobro por PayPal, canje de cupón, concesión manual del portal o pago único con PagoPlux (prepago, sin suscripción remota). */
public enum SubscriptionSource { PAYPAL, COUPON, MANUAL, PAGOPLUX }
