package cloud.aulasvirtuales.lms.quiz.internal;

import static cloud.aulasvirtuales.lms.notification.NotificationRequest.clampParam;

import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Publica los avisos de los cuestionarios desde la transacción que los provoca; nunca avisa a quien actúa. {@code quiz.graded} solo
 * cuando calificar a mano o recalificar cambia la nota del cuestionario de la persona y ella ya la ve ({@link QuizGradeUpdates}): con
 * la corrección automática al enviar la persona ya ve su resultado.
 */
@Component
class QuizNotifier {

    private final Notifications notifications;

    QuizNotifier(Notifications notifications) { this.notifications = notifications; }

    /**
     * Nota del cuestionario nueva (la del método, la que ve en «Mis notas»; nunca nula), salvo que la estudiante sea quien califica.
     * Parámetros: título, nota (2 decimales) y máximo.
     */
    void graded(UUID courseId, UUID itemId, String title, UUID studentId, UUID graderId, BigDecimal grade, BigDecimal maxPoints) {
        if (studentId == null || Objects.equals(studentId, graderId)) return;
        notifications.publish(new NotificationRequest(QuizNotificationTypes.GRADED, List.of(studentId), graderId, courseId,
                List.of(clampParam(title), shown(grade), shown(maxPoints)), link(courseId, itemId)));
    }

    /** Recordatorio de cierre (lo emite el sistema: sin autor) a quienes no tienen intentos enviados; sin destinatarios, nada. */
    void reminder(UUID courseId, UUID itemId, String title, List<UUID> recipients) {
        if (recipients.isEmpty()) return;
        notifications.publish(new NotificationRequest(QuizNotificationTypes.REMINDER, recipients, null, courseId, List.of(clampParam(title)),
                link(courseId, itemId)));
    }

    private static String link(UUID courseId, UUID itemId) { return "/courses/" + courseId + "/learn?item=" + itemId; }

    /** Solo se redondea al mostrar (HALF_UP, 2 decimales), sin ceros sobrantes. */
    private static String shown(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString(); }
}
