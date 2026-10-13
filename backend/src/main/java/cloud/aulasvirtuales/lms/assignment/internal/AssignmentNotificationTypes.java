package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Tipos de aviso de las tareas: nota publicada y recordatorio de plazo (campana y correo); ninguno obligatorio. (El aviso de
 * «entrega recibida» para el docente no existe en v1: ver el backlog.)
 */
@Component
class AssignmentNotificationTypes implements NotificationTypes {

    static final String GRADED = "assignment.graded";
    static final String REMINDER = "assignment.reminder";

    @Override
    public List<NotificationType> types() {
        return List.of(
                new NotificationType(GRADED, NotificationMode.ALL, false),
                new NotificationType(REMINDER, NotificationMode.ALL, false));
    }
}
