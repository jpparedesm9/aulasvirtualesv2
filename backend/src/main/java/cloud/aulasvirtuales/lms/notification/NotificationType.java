package cloud.aulasvirtuales.lms.notification;

import java.util.regex.Pattern;

/**
 * Class: NotificationType
 *
 * Notice type that a producer module registers through {@link NotificationTypes}.
 *
 * Parameters:
 *
 *    code        - Stable lowercase identifier ({@code ^[a-z][a-z0-9_.-]{0,63}$}), e.g. {@code forum.reply}; it also
 *                  prefixes the text keys.
 *    defaultMode - Mode when the recipient has no preferences.
 *    mandatory   - If mandatory, preferences cannot silence it.
 *    deliverToSuspended - If true, the notice also reaches SUSPENDED accounts (e.g. «your account was suspended»); never PENDING
 *                  ones. Defaults to false: only ACTIVE accounts receive notices.
 *
 * Throws:
 *
 *    IllegalArgumentException if the code does not match the pattern, the mode is missing, or a mandatory type has mode {@code NONE}.
 */
public record NotificationType(String code, NotificationMode defaultMode, boolean mandatory, boolean deliverToSuspended) {

    /**
     * Function: NotificationType
     *
     * Normal type: only active accounts receive it.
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
