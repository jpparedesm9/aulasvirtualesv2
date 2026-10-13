package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.VideoItemView;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Visibilidad de los espacios del foro (implementación de {@link SpaceVisibility} que usa {@link ForumAccess}). El muro siempre es
 * visible para quien ya pasó la regla R-c. Un espacio {@code ACTIVITY} es visible si lo es su ítem del material (regla R6); uno {@code VIDEO}, si lo es su ítem de vídeo (misma comprobación con {@link Materials#videoItem}):
 * primero {@link Materials#canView} (no lanza; falso ⇒ no visible), luego la fila forum_activity del espacio (sin ella ⇒ no
 * visible) y {@link Materials#activityItem}; vacío o {@code !visibleToCurrentUser()} ⇒ no visible (404). No se captura la
 * {@code DomainException} que pudiera lanzar {@code activityItem}: con {@code canView} cierto no lanza (misma regla).
 */
@Component
class ActivitySpaceVisibility implements SpaceVisibility {

    private final Materials materials;
    private final SpaceStore spaces;

    ActivitySpaceVisibility(Materials materials, SpaceStore spaces) {
        this.materials = materials;
        this.spaces = spaces;
    }

    @Override
    public boolean visible(ForumAccess.Ctx ctx) {
        return switch (ctx.space().kind()) {
            case WALL -> true;
            case ACTIVITY -> activityVisible(ctx.course().id(), ctx.space().id());
            case VIDEO -> videoVisible(ctx.course().id(), ctx.space().id());
        };
    }

    /** Espacio VIDEO: visible si lo es su ítem de vídeo; sin fila forum_video (o ítem ya inexistente) ⇒ no visible. */
    private boolean videoVisible(UUID courseId, UUID spaceId) {
        if (!materials.canView(courseId)) return false;
        Optional<UUID> itemId = spaces.videoItemId(spaceId);
        if (itemId.isEmpty()) return false;
        return materials.videoItem(courseId, itemId.get()).map(VideoItemView::visibleToCurrentUser).orElse(false);
    }

    private boolean activityVisible(UUID courseId, UUID spaceId) {
        if (!materials.canView(courseId)) return false;
        Optional<UUID> itemId = spaces.activityItemId(spaceId);
        if (itemId.isEmpty()) return false;
        return materials.activityItem(courseId, itemId.get()).map(ActivityItemView::visibleToCurrentUser).orElse(false);
    }
}
