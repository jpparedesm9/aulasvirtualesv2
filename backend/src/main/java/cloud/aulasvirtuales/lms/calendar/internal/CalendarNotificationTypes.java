package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/** Avisos del calendario: evento nuevo (solo campana), recordatorio 24 h antes y cancelación (campana y correo); ninguno obligatorio. */
@Component
class CalendarNotificationTypes implements NotificationTypes {
    static final String CREATED = "event.created";
    static final String REMINDER = "event.reminder";
    static final String CANCELLED = "event.cancelled";

    @Override
    public List<NotificationType> types() {
        return List.of(new NotificationType(CREATED, NotificationMode.IN_APP, false),
                       new NotificationType(REMINDER, NotificationMode.ALL, false),
                       new NotificationType(CANCELLED, NotificationMode.ALL, false));
    }
}
