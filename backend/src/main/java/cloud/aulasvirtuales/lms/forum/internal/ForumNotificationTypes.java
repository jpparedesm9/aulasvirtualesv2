package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Tipos de aviso de la comunidad del curso: anuncio y moderación (obligatorios, con correo), respuesta (solo campana) y los de
 * las actividades: recordatorio de plazo (campana y correo), cierre y respuesta aceptada (solo campana); ninguno de estos obligatorio.
 */
@Component
class ForumNotificationTypes implements NotificationTypes {

    static final String ANNOUNCEMENT = "forum.announcement";
    static final String REPLY = "forum.reply";
    static final String MODERATED = "forum.moderated";
    static final String DUE_REMINDER = "forum.due-reminder";
    static final String ACTIVITY_CLOSED = "forum.activity-closed";
    static final String ANSWER_ACCEPTED = "forum.answer-accepted";

    @Override
    public List<NotificationType> types() {
        return List.of(
                new NotificationType(ANNOUNCEMENT, NotificationMode.ALL, true),
                new NotificationType(REPLY, NotificationMode.IN_APP, false),
                new NotificationType(MODERATED, NotificationMode.ALL, true),
                new NotificationType(DUE_REMINDER, NotificationMode.ALL, false),
                new NotificationType(ACTIVITY_CLOSED, NotificationMode.IN_APP, false),
                new NotificationType(ANSWER_ACCEPTED, NotificationMode.IN_APP, false));
    }
}
