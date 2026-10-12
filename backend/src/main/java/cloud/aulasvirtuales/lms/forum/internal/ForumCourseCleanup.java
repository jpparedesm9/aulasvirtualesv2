package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.catalog.CourseDeleted;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Al borrar un curso la cascada de V18 se lleva espacio, temas, mensajes y filas de adjuntos, pero no los {@code asset}: aquí se
 * borran (fila en la transacción del borrado, objeto de S3 tras el commit). El catálogo publica el evento ANTES de borrar el
 * curso, así que los adjuntos aún se pueden leer.
 */
@Component
class ForumCourseCleanup {
    private final AttachmentStore attachments;
    private final Assets assets;

    ForumCourseCleanup(AttachmentStore attachments, Assets assets) {
        this.attachments = attachments;
        this.assets = assets;
    }

    @EventListener
    void onCourseDeleted(CourseDeleted event) {
        for (UUID assetId : attachments.assetIdsOfCourse(event.courseId())) assets.delete(assetId);
    }
}
