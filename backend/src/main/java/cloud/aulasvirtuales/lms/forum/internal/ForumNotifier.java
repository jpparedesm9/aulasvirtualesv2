package cloud.aulasvirtuales.lms.forum.internal;

import static cloud.aulasvirtuales.lms.notification.NotificationRequest.clampParam;

import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Publica los avisos de la comunidad. Se invoca desde la misma transacción que la escritura que los provoca; nunca avisa
 * a quien actúa ni a un destinatario inexistente (autor eliminado) y no publica si no queda nadie.
 */
@Component
class ForumNotifier {

    private final Notifications notifications;
    private final Enrollments enrollments;

    ForumNotifier(Notifications notifications, Enrollments enrollments) {
        this.notifications = notifications;
        this.enrollments = enrollments;
    }

    /** Anuncio: a todos los matriculados vigentes salvo quien lo publica. */
    void announcement(CourseView course, UUID actorId, String actorName, UUID topicId, String title) {
        List<UUID> recipients = enrollments.enrolledUserIds(course.id()).stream()
                .filter(id -> !Objects.equals(id, actorId)).toList();
        publish(ForumNotificationTypes.ANNOUNCEMENT, course, actorId, topicId, recipients, List.of(clampParam(actorName), clampParam(title)));
    }

    /** Respuesta a un mensaje o tema: al autor del mensaje respondido. */
    void reply(CourseView course, UUID actorId, String actorName, UUID topicId, UUID recipientId, String title) {
        publish(ForumNotificationTypes.REPLY, course, actorId, topicId, single(recipientId, actorId), List.of(clampParam(actorName), clampParam(title)));
    }

    /** Moderación (ocultar, borrar...) de un contenido: a su autor. */
    void moderated(CourseView course, UUID actorId, UUID topicId, UUID recipientId, String what) {
        publish(ForumNotificationTypes.MODERATED, course, actorId, topicId, single(recipientId, actorId), List.of(clampParam(what)));
    }

    private static List<UUID> single(UUID recipientId, UUID actorId) {
        return recipientId == null || recipientId.equals(actorId) ? List.of() : List.of(recipientId);
    }

    private void publish(String type, CourseView course, UUID actorId, UUID topicId, List<UUID> recipients, List<String> params) {
        if (recipients.isEmpty()) return;
        notifications.publish(new NotificationRequest(type, recipients, actorId, course.id(), params,
                "/courses/" + course.id() + "/community/" + topicId));
    }
}
