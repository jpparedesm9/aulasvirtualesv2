package cloud.aulasvirtuales.lms.notification;

import java.util.regex.Pattern;

/**
 * Class: NotificationType
 *
 * Tipo de aviso que un módulo productor registra mediante {@link NotificationTypes}.
 *
 * Parameters:
 *
 *    code        - Identificador estable en minúsculas ({@code ^[a-z][a-z0-9_.-]{0,63}$}), p. ej. {@code forum.reply}; también
 *                  prefija las claves de texto.
 *    defaultMode - Modo cuando el destinatario no tiene preferencias.
 *    mandatory   - Si es obligatorio, las preferencias no lo pueden silenciar.
 *    deliverToSuspended - Si es verdadero, el aviso también llega a cuentas SUSPENDED (p. ej. «tu cuenta se suspendió»); nunca a las
 *                  PENDING. Por defecto es falso: solo las cuentas ACTIVE reciben avisos.
 *
 * Throws:
 *
 *    IllegalArgumentException si el código no cumple el patrón, falta el modo, o un tipo obligatorio tiene modo {@code NONE}.
 */
public record NotificationType(String code, NotificationMode defaultMode, boolean mandatory, boolean deliverToSuspended) {

    /**
     * Function: NotificationType
     *
     * Tipo normal: solo lo reciben las cuentas activas.
     */
    public NotificationType(String code, NotificationMode defaultMode, boolean mandatory) {
        this(code, defaultMode, mandatory, false);
    }

    private static final Pattern CODE = Pattern.compile("^[a-z][a-z0-9_.-]{0,63}$");

    public NotificationType {
        if (code == null || !CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("Código de tipo de aviso no válido: " + code);
        }
        if (defaultMode == null) throw new IllegalArgumentException("El modo por defecto es obligatorio");
        if (mandatory && defaultMode == NotificationMode.NONE) {
            throw new IllegalArgumentException("Un tipo obligatorio no puede tener el modo NONE por defecto: " + code);
        }
    }
}
