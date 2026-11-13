package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/** Tipos de aviso de los cuestionarios: nota lista tras calificar a mano o recalificar, y recordatorio de cierre; ninguno obligatorio. */
@Component
class QuizNotificationTypes implements NotificationTypes {

    static final String GRADED = "quiz.graded";
    static final String REMINDER = "quiz.reminder";

    @Override
    public List<NotificationType> types() {
        return List.of(
                new NotificationType(GRADED, NotificationMode.ALL, false),
                new NotificationType(REMINDER, NotificationMode.ALL, false));
    }
}
