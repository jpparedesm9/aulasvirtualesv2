package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.SpaceRef;
import java.util.UUID;

/**
 * Cada ruta del motor existe dos veces: {@code /forum/R} (el muro del curso) y {@code /forum/spaces/{spaceId}/R} (un espacio de
 * actividad). Un solo método de controlador lleva ambos mapeos, con {@code @PathVariable(required = false) UUID spaceId}.
 */
final class ForumRoutes {

    /** Prefijo de las rutas por espacio. */
    static final String SPACE = "/spaces/{spaceId}";

    private ForumRoutes() { }

    /** El muro si la ruta no trae {@code spaceId}; si lo trae, ese espacio del curso (el servicio comprueba que es suyo: 404). */
    static SpaceRef ref(UUID courseId, UUID spaceId) {
        return spaceId == null ? SpaceRef.wall(courseId) : SpaceRef.of(courseId, spaceId);
    }
}
