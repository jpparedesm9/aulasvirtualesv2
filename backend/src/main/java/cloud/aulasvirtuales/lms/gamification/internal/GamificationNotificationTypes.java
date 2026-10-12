package cloud.aulasvirtuales.lms.gamification.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/** Aviso de insignia ganada (spec §7, G4): solo en la campana y no obligatorio (las preferencias lo pueden silenciar). */
@Component
class GamificationNotificationTypes implements NotificationTypes {

    @Override
    public List<NotificationType> types() {
        return List.of(new NotificationType(BadgeAwarding.BADGE_EARNED, NotificationMode.IN_APP, false));
    }
}
