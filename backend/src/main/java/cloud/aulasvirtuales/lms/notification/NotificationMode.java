package cloud.aulasvirtuales.lms.notification;

/**
 * Enum: NotificationMode
 *
 * Cómo se entrega un aviso a un destinatario.
 */
public enum NotificationMode {
    /** Aviso en la campana y correo inmediato. */
    ALL,
    /** Solo aviso en la campana. */
    IN_APP,
    /** No se crea aviso. */
    NONE
}
