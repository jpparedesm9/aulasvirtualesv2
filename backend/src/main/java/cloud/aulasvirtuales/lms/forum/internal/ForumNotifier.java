package cloud.aulasvirtuales.lms.forum.internal;

import static cloud.aulasvirtuales.lms.notification.NotificationRequest.clampParam;

import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.VideoItemView;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Publica los avisos de la comunidad. Se invoca desde la misma transacción que la escritura que los provoca; nunca avisa
 * a quien actúa ni a un destinatario inexistente (autor eliminado) y no publica si no queda nadie.
 */
@Component
class ForumNotifier {

    private static final Logger log = LoggerFactory.getLogger(ForumNotifier.class);

    private final Notifications notifications;
    private final Enrollments enrollments;
    private final SpaceStore spaces;
    private final Materials materials;
    private final RespondFirstFilter readFilter;

    ForumNotifier(Notifications notifications, Enrollments enrollments, SpaceStore spaces, Materials materials, RespondFirstFilter readFilter) {
        this.notifications = notifications;
        this.enrollments = enrollments;
        this.spaces = spaces;
        this.materials = materials;
        this.readFilter = readFilter;
    }

    /**
     * Anuncio: a todos los matriculados vigentes salvo quien lo publica; el enlace apunta al espacio dado ({@code null} = muro).
     * En {@code RESPOND_FIRST} el anuncio es un tema de otro: solo lo reciben quienes pueden verlo ({@link RespondFirstFilter}).
     */
    void announcement(CourseView course, SpaceView space, UUID actorId, String actorName, UUID topicId, String title) {
        List<UUID> recipients = readFilter.seeingOthers(course, space, enrollments.enrolledUserIds(course.id()).stream()
                .filter(id -> !Objects.equals(id, actorId)).toList());
        publish(ForumNotificationTypes.ANNOUNCEMENT, course, space, actorId, topicId, recipients, List.of(clampParam(actorName), clampParam(title)));
    }

    /**
     * Respuesta a un mensaje o tema: al autor del mensaje respondido. En {@code RESPOND_FIRST} la respuesta es un mensaje de
     * otro: si el destinatario no puede verla (no participa ni modera) no se le avisa, así el aviso no revela que existe.
     */
    void reply(CourseView course, SpaceView space, UUID actorId, String actorName, UUID topicId, UUID recipientId, String title) {
        publish(ForumNotificationTypes.REPLY, course, space, actorId, topicId,
                readFilter.seeingOthers(course, space, single(recipientId, actorId)),
                List.of(clampParam(actorName), clampParam(replyTitle(course, space, title))));
    }

    /**
     * Título del aviso de respuesta. En un espacio de vídeo el tema solo se titula con el minuto («3:42»): se antepone el título
     * del vídeo («Clase 1 · 3:42»); si no se puede resolver (espacio sin forum_video, ítem ya borrado) queda solo el minuto.
     */
    private String replyTitle(CourseView course, SpaceView space, String title) {
        if (space == null || space.kind() != SpaceView.Kind.VIDEO) return title;
        String itemTitle;
        try {
            // el título es cosmético: sin course:view (videoItem lanzaría 403) o ante cualquier fallo queda solo el minuto, nunca se deshace la escritura
            itemTitle = !materials.canView(course.id()) ? null : spaces.videoItemId(space.id())
                    .flatMap(itemId -> materials.videoItem(course.id(), itemId)).map(VideoItemView::title).orElse(null);
        } catch (RuntimeException e) {
            log.debug("Aviso del foro: título del vídeo no disponible (curso {}, espacio {})", course.id(), space.id(), e);
            itemTitle = null;
        }
        if (itemTitle == null || itemTitle.isBlank()) return title;
        String suffix = " · " + title;
        // el recorte final de clampParam se llevaría el minuto: se acorta el título del vídeo, no el minuto
        return clampParam(itemTitle.substring(0, Math.min(itemTitle.length(), Math.max(0, NotificationRequest.MAX_PARAM_LENGTH - suffix.length())))) + suffix;
    }

    /** Moderación (ocultar, borrar...) de un contenido: a su autor. */
    void moderated(CourseView course, SpaceView space, UUID actorId, UUID topicId, UUID recipientId, String what) {
        publish(ForumNotificationTypes.MODERATED, course, space, actorId, topicId, single(recipientId, actorId), List.of(clampParam(what)));
    }

    /** Respuesta aceptada: al autor del mensaje aceptado, salvo que sea quien lo acepta. */
    void answerAccepted(CourseView course, SpaceView space, UUID actorId, UUID topicId, UUID recipientId, String title) {
        publish(ForumNotificationTypes.ANSWER_ACCEPTED, course, space, actorId, topicId, single(recipientId, actorId),
                List.of(clampParam(title)));
    }

    /** Recordatorio de plazo de una actividad a los estudiantes dados (el sistema lo emite: sin autor). */
    void dueReminder(CourseView course, UUID itemId, List<UUID> recipients, String title) {
        activityNotice(ForumNotificationTypes.DUE_REMINDER, course, itemId, recipients, title);
    }

    /** Aviso de cierre de una actividad a los estudiantes dados que no participaron. */
    void activityClosed(CourseView course, UUID itemId, List<UUID> recipients, String title) {
        activityNotice(ForumNotificationTypes.ACTIVITY_CLOSED, course, itemId, recipients, title);
    }

    private void activityNotice(String type, CourseView course, UUID itemId, List<UUID> recipients, String title) {
        if (recipients.isEmpty()) return;
        notifications.publish(new NotificationRequest(type, recipients, null, course.id(), List.of(clampParam(title)),
                "/courses/" + course.id() + "/community/activities/" + itemId));
    }

    private static List<UUID> single(UUID recipientId, UUID actorId) {
        return recipientId == null || recipientId.equals(actorId) ? List.of() : List.of(recipientId);
    }

    private void publish(String type, CourseView course, SpaceView space, UUID actorId, UUID topicId, List<UUID> recipients,
                         List<String> params) {
        if (recipients.isEmpty()) return;
        Optional<String> link = link(course, space, topicId);
        if (link.isEmpty()) return;
        notifications.publish(new NotificationRequest(type, recipients, actorId, course.id(), params, link.get()));
    }

    /**
     * Ruta de la interfaz del tema: el muro, la actividad (por el ítem de material de su espacio) o, en un espacio de vídeo, el
     * visor del ítem en el segundo del comentario ({@code /courses/{curso}?item={ítem}&t={segundo}}). Un espacio de actividad sin
     * fila forum_activity, o uno de vídeo sin forum_video o con un tema sin segundo, no debería existir (regla R9); si aparece, se
     * registra (solo ids) y se omite el aviso en vez de romper la escritura que lo provoca.
     */
    private Optional<String> link(CourseView course, SpaceView space, UUID topicId) {
        String base = "/courses/" + course.id() + "/community/";
        if (space == null || space.kind() == SpaceView.Kind.WALL) return Optional.of(base + topicId);
        if (space.kind() == SpaceView.Kind.VIDEO) {
            Optional<SpaceStore.VideoAnchor> anchor = spaces.videoAnchor(space.id(), topicId);
            if (anchor.isEmpty()) {
                log.warn("Aviso del foro omitido: espacio de vídeo sin forum_video o tema sin segundo (curso {}, espacio {}, tema {})",
                        course.id(), space.id(), topicId);
                return Optional.empty();
            }
            return Optional.of("/courses/" + course.id() + "?item=" + anchor.get().itemId() + "&t=" + anchor.get().second());
        }
        Optional<UUID> itemId = spaces.activityItemId(space.id());
        if (itemId.isEmpty()) {
            log.warn("Aviso del foro omitido: espacio de actividad sin forum_activity (curso {}, espacio {}, tema {})",
                    course.id(), space.id(), topicId);
            return Optional.empty();
        }
        return Optional.of(base + "activities/" + itemId.get() + "/" + topicId);
    }
}
