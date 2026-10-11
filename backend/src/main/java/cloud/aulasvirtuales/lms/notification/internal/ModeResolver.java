package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;

/** Decide el modo de un aviso para un destinatario a partir de sus preferencias. */
final class ModeResolver {

    private ModeResolver() {
    }

    /**
     * Obligatorio: su modo por defecto. Si no: preferencia del curso, luego la del tipo, luego el modo por defecto del tipo.
     *
     * @param coursePref preferencia del destinatario para el curso del aviso, o {@code null}
     * @param typePref   preferencia del destinatario para el tipo, o {@code null}
     */
    static NotificationMode resolve(NotificationType type, NotificationMode coursePref, NotificationMode typePref) {
        if (type.mandatory()) return type.defaultMode();
        if (coursePref != null) return coursePref;
        if (typePref != null) return typePref;
        return type.defaultMode();
    }
}
