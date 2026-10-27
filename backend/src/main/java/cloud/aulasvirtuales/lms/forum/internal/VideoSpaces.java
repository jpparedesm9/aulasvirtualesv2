package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.VideoItemView;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Espacio de comentarios de un vídeo (kind {@code VIDEO}). Se crea al primer acceso, solo para un ítem VIDEO del curso con
 * proveedor S3 o VIDEO_SERVICE, estado READY (no PROCESSING) y visible para quien pregunta; cualquier otro caso es el mismo 404 que «no existe» y NO crea filas.
 * El orden importa: primero la regla R-c del curso (quien no puede ver el foro no averigua nada del ítem), luego el ítem y solo
 * entonces el espacio ({@link SpaceStore#ensureVideo}); al final se autoriza el espacio como cualquier otro ({@link ForumAccess}).
 */
@Service
public class VideoSpaces {

    /** Espacio del vídeo para quien pregunta: su id, la duración declarada (puede ser nula) y si puede escribir en él ahora. */
    public record VideoSpace(UUID spaceId, Integer durationSeconds, boolean writable) { }

    private final ForumAccess access;
    private final Materials materials;
    private final SpaceStore spaces;

    VideoSpaces(ForumAccess access, Materials materials, SpaceStore spaces) {
        this.access = access;
        this.materials = materials;
        this.spaces = spaces;
    }

    @Transactional(readOnly = true)
    public VideoSpace byItem(UUID courseId, UUID itemId) {
        CourseView course = access.requireCourseView(courseId);
        // sin course:view el control de material respondería 403: aquí es el mismo 404 que «no existe» (como ActivitySpaceVisibility)
        if (!materials.canView(course.id())) throw notFound();
        VideoItemView item = materials.videoItem(course.id(), itemId)
                .filter(v -> (v.provider() == MediaProvider.S3 || v.provider() == MediaProvider.VIDEO_SERVICE) && v.status() == VideoStatus.READY && v.visibleToCurrentUser())
                .orElseThrow(VideoSpaces::notFound);
        UUID spaceId = spaces.ensureVideo(course.id(), item.itemId()).orElseThrow(VideoSpaces::notFound);
        ForumAccess.Ctx ctx = access.requireView(course.id(), spaceId);
        return new VideoSpace(ctx.space().id(), item.durationSeconds(), ctx.space().writable());
    }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
