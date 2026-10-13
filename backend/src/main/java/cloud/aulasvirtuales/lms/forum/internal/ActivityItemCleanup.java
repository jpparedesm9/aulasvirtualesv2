package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.material.ItemDeleted;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Al borrar un ítem VIDEO se borra el espacio de sus comentarios (sin adjuntos). Al borrar un ítem FORUM del material (también al borrar su sección) se borra el espacio de su actividad: temas, mensajes,
 * adjuntos, reportes y la fila de forum_activity caen en cascada. Antes se borran los {@code asset} de sus adjuntos (fila en la
 * transacción del borrado, objeto de S3 tras el commit), como hace {@link ForumCourseCleanup} con el curso. El evento llega en la
 * misma transacción que el borrado del ítem (regla R9: no quedan espacios huérfanos).
 */
@Component
class ActivityItemCleanup {
    private final ActivityStore activities;
    private final AttachmentStore attachments;
    private final Assets assets;
    private final SpaceStore spaces;

    ActivityItemCleanup(ActivityStore activities, AttachmentStore attachments, Assets assets, SpaceStore spaces) {
        this.activities = activities;
        this.attachments = attachments;
        this.assets = assets;
        this.spaces = spaces;
    }

    @EventListener
    void onItemDeleted(ItemDeleted event) {
        if (event.kind() == ItemKind.VIDEO) {   // espacio de comentarios del vídeo: sin adjuntos; temas y mensajes caen en cascada
            spaces.deleteVideoSpacesOfItem(event.courseId(), event.itemId());
            return;
        }
        if (event.kind() != ItemKind.FORUM) return;
        for (UUID spaceId : activities.spacesOfDeletedItem(event.courseId(), event.itemId())) {
            for (UUID assetId : attachments.assetIdsOfSpace(spaceId)) assets.delete(assetId);
            activities.deleteSpace(spaceId);
        }
    }
}
