package cloud.aulasvirtuales.lms.billing;

/** Estado de una suscripción en PayPal y las dos reglas que comparten planes de plataforma y membresías (spec B §4.3, R2). */
public enum PayPalStatus {
    APPROVAL_PENDING, APPROVED, ACTIVE, SUSPENDED, CANCELLED, EXPIRED, UNKNOWN;

    public static PayPalStatus of(String remote) {
        if (remote == null || remote.isBlank()) return UNKNOWN;
        try {
            return valueOf(remote);
        } catch (IllegalArgumentException e) {
            return UNKNOWN;
        }
    }

    /** No cobra ni puede cobrar sin una nueva aprobación. APPROVED (transitorio) cuenta como viva. */
    public boolean notCharging() { return this == CANCELLED || this == EXPIRED || this == APPROVAL_PENDING; }

    /** Solo estas admiten la baja en PayPal; cancelar cualquier otra responde 422 SUBSCRIPTION_STATUS_INVALID. */
    public boolean cancellable() { return this == ACTIVE || this == SUSPENDED; }
}
