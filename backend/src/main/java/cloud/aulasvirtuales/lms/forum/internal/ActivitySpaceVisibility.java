package cloud.aulasvirtuales.lms.forum.internal;

import org.springframework.stereotype.Component;

/**
 * Visibilidad de los espacios del foro (implementación de {@link SpaceVisibility} que usa {@link ForumAccess}). El muro siempre es
 * visible para quien ya pasó la regla R-c.
 *
 * <p>PROVISIONAL (Task 3): un espacio {@code ACTIVITY} también se considera visible siempre. Task 5 sustituye esa rama por la
 * comprobación real con la API pública del material (regla R6): primero {@code Materials.canView(courseId)} (no lanza; falso ⇒
 * no visible), luego {@code Materials.activityItem(courseId, itemId)} con el ítem de {@code forum_activity} del espacio; vacío o
 * {@code !visibleToCurrentUser()} ⇒ no visible (404). Nunca capturar la {@code DomainException} que pudiera lanzar.
 */
@Component
class ActivitySpaceVisibility implements SpaceVisibility {

    @Override
    public boolean visible(ForumAccess.Ctx ctx) {
        return switch (ctx.space().kind()) {
            case WALL -> true;
            case ACTIVITY -> true;   // Task 5: Materials.canView + Materials.activityItem(...).visibleToCurrentUser()
        };
    }
}
