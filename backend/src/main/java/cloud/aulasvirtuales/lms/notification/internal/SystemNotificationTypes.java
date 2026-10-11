package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/** Tipos propios del módulo: {@code system.test}, el aviso de prueba (obligatorio, con correo). */
@Component
class SystemNotificationTypes implements NotificationTypes {

    @Override
    public List<NotificationType> types() {
        return List.of(new NotificationType("system.test", NotificationMode.ALL, true));
    }
}
