package cloud.aulasvirtuales.lms.billing;

/** Quién o qué originó la baja de una suscripción (columna {@code cancel_origin}). */
public enum CancelOrigin {
    /** La pidió el propio miembro o la institución desde su portal. */
    SELF,
    /** La pidió un administrador de la institución sobre la suscripción de un miembro. */
    ADMIN,
    /** Se dio de baja porque se suspendió la cuenta del usuario. */
    USER_SUSPENDED,
    /** Se dio de baja porque se suspendió la institución. */
    TENANT_SUSPENDED,
    /** La canceló PayPal por su cuenta (notificada por webhook o descubierta en el repaso). */
    PAYPAL,
    /** La pidió la plataforma. */
    PLATFORM
}
