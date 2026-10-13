package cloud.aulasvirtuales.lms.assignment.internal;

import static cloud.aulasvirtuales.lms.notification.NotificationRequest.clampParam;

import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Publica los avisos de las tareas desde la transacción que los provoca; nunca avisa a quien actúa. */
@Component
class AssignmentNotifier {

    private final Notifications notifications;

    AssignmentNotifier(Notifications notifications) { this.notifications = notifications; }

    /** Nota publicada a la estudiante, salvo que sea quien califica. Parámetros: título, nota y máximo. */
    void graded(UUID courseId, UUID itemId, String title, UUID studentId, UUID graderId, BigDecimal points, BigDecimal maxPoints) {
        if (studentId == null || Objects.equals(studentId, graderId)) return;
        notifications.publish(new NotificationRequest(AssignmentNotificationTypes.GRADED, List.of(studentId), graderId, courseId,
                List.of(clampParam(title), points.stripTrailingZeros().toPlainString(), maxPoints.stripTrailingZeros().toPlainString()),
                "/courses/" + courseId + "/learn?item=" + itemId));
    }

    /** Recordatorio de plazo (lo emite el sistema: sin autor) a quienes aún no entregaron; sin destinatarios no se publica nada. */
    void reminder(UUID courseId, UUID itemId, String title, List<UUID> recipients) {
        if (recipients.isEmpty()) return;
        notifications.publish(new NotificationRequest(AssignmentNotificationTypes.REMINDER, recipients, null, courseId,
                List.of(clampParam(title)), "/courses/" + courseId + "/learn?item=" + itemId));
    }
}
