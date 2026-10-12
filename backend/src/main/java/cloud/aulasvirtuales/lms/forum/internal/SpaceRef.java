package cloud.aulasvirtuales.lms.forum.internal;

import java.util.Objects;
import java.util.UUID;

/**
 * Qué espacio pide una operación del foro: el curso de la ruta y, opcionalmente, el espacio. {@code spaceId} nulo es el muro
 * del curso (las rutas actuales); con {@code spaceId}, {@link ForumAccess} comprueba que el espacio es de ese curso (si no, 404).
 */
public record SpaceRef(UUID courseId, UUID spaceId) {

    public SpaceRef {
        Objects.requireNonNull(courseId, "courseId");
    }

    /** El muro del curso. */
    public static SpaceRef wall(UUID courseId) { return new SpaceRef(courseId, null); }

    /** Un espacio concreto del curso; {@code spaceId} nulo se rechaza (el muro se pide solo con {@link #wall}). */
    public static SpaceRef of(UUID courseId, UUID spaceId) {
        return new SpaceRef(courseId, Objects.requireNonNull(spaceId, "spaceId"));
    }

    public boolean isWall() { return spaceId == null; }
}
