package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/** Tipos de aviso de la comunidad del curso: anuncio y moderación (obligatorios, con correo) y respuesta (solo campana). */
@Component
class ForumNotificationTypes implements NotificationTypes {

    static final String ANNOUNCEMENT = "forum.announcement";
    static final String REPLY = "forum.reply";
    static final String MODERATED = "forum.moderated";

    @Override
    public List<NotificationType> types() {
        return List.of(
                new NotificationType(ANNOUNCEMENT, NotificationMode.ALL, true),
                new NotificationType(REPLY, NotificationMode.IN_APP, false),
                new NotificationType(MODERATED, NotificationMode.ALL, true));
    }
}
